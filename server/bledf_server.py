#!/usr/bin/env python3
"""Standalone BLE DF collection server (stdlib only).

Serves the collector page and accepts session uploads.

Environment:
  BLE_DF_BIND          default 127.0.0.1
  BLE_DF_PORT          default 8080
  BLE_DF_DOCROOT       default <repo>/www
  BLE_DF_DATA_DIR      default <repo>/data
  BLE_DF_PUBLIC_PATH   default /ble-df-collector
  BLE_DF_ALLOWED_NET   optional CIDR; if set, only that network may POST
"""
from __future__ import annotations

import datetime
import http.server
import ipaddress
import json
import os
import re
import sys
import tempfile
import urllib.parse
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
BIND = os.environ.get("BLE_DF_BIND", "127.0.0.1")
PORT = int(os.environ.get("BLE_DF_PORT", "8080"))
DOCROOT = Path(os.environ.get("BLE_DF_DOCROOT", REPO_ROOT / "www")).resolve()
DATA_DIR = Path(os.environ.get("BLE_DF_DATA_DIR", REPO_ROOT / "data")).resolve()
PUBLIC_PATH = os.environ.get("BLE_DF_PUBLIC_PATH", "/ble-df-collector").rstrip("/") or ""
UPLOAD_PATH = PUBLIC_PATH + "/upload"
SESSION_ID_RE = re.compile(r"^[A-Za-z0-9._\-]{1,128}$")
MAX_BLE_UPLOAD = 512 * 1024 * 1024
ALLOWED_NET = None
if os.environ.get("BLE_DF_ALLOWED_NET"):
    ALLOWED_NET = ipaddress.ip_network(os.environ["BLE_DF_ALLOWED_NET"], strict=False)


def utc_now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def parse_multipart_form(body, content_type):
    m = re.search(r"boundary=([^;\s]+)", content_type, re.I)
    if not m:
        raise ValueError("missing boundary")
    boundary = m.group(1).strip().strip('"')
    delim = ("--" + boundary).encode("ascii")
    out = {}
    for raw in body.split(delim)[1:]:
        chunk = raw.lstrip(b"\r\n")
        if chunk in (b"--", b"--\r\n", b""):
            continue
        if chunk.endswith(b"\r\n"):
            chunk = chunk[:-2]
        if chunk.endswith(b"--"):
            chunk = chunk[:-2].rstrip(b"\r\n")
        head, _, data = chunk.partition(b"\r\n\r\n")
        disp = None
        for line in head.decode("latin-1", "replace").split("\r\n"):
            if line.lower().startswith("content-disposition:"):
                disp = line
                break
        if not disp:
            continue
        name_m = re.search(r'name="([^"]+)"', disp)
        if not name_m:
            continue
        out[name_m.group(1)] = data
    return out


def session_dir(session_id):
    if not SESSION_ID_RE.match(session_id):
        raise ValueError("bad session_id")
    if ".." in session_id or "/" in session_id or "\\" in session_id:
        raise ValueError("bad session_id")
    base = os.path.realpath(str(DATA_DIR))
    dest = os.path.realpath(os.path.join(str(DATA_DIR), session_id))
    if dest != base and not dest.startswith(base + os.sep):
        raise ValueError("path traversal")
    return dest


class Handler(http.server.SimpleHTTPRequestHandler):
    server_version = "BleDfCollector/1.0"

    def __init__(self, *a, **kw):
        super().__init__(*a, directory=str(DOCROOT), **kw)

    def translate_path(self, path):
        parsed = urllib.parse.urlsplit(path)
        raw = urllib.parse.unquote(parsed.path)
        if PUBLIC_PATH and (raw == PUBLIC_PATH or raw.startswith(PUBLIC_PATH + "/")):
            rel = raw[len(PUBLIC_PATH):] or "/"
            return super().translate_path(rel)
        if raw in ("/", ""):
            return super().translate_path("/")
        # deny paths outside the public prefix
        return os.path.join(str(DOCROOT), ".")  # unused; do_GET handles 404

    def _client_ok(self):
        if ALLOWED_NET is None:
            return True
        host = self.client_address[0]
        try:
            return ipaddress.ip_address(host) in ALLOWED_NET
        except ValueError:
            return False

    def _json(self, code, obj):
        data = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _err(self, code, error, detail=""):
        body = {"ok": False, "error": error}
        if detail:
            body["detail"] = detail
        return self._json(code, body)

    def do_GET(self):
        path = urllib.parse.urlsplit(self.path).path
        if path in ("/", ""):
            self.send_response(302)
            self.send_header("Location", PUBLIC_PATH + "/")
            self.end_headers()
            return
        if PUBLIC_PATH and path != PUBLIC_PATH and not path.startswith(PUBLIC_PATH + "/"):
            return self.send_error(404)
        return super().do_GET()

    def do_HEAD(self):
        path = urllib.parse.urlsplit(self.path).path
        if PUBLIC_PATH and path != PUBLIC_PATH and not path.startswith(PUBLIC_PATH + "/"):
            return self.send_error(404)
        return super().do_HEAD()

    def do_POST(self):
        path = urllib.parse.urlsplit(self.path).path
        if path != UPLOAD_PATH:
            return self.send_error(404)
        return self._upload()

    def _upload(self):
        if not self._client_ok():
            return self._err(403, "forbidden")
        ct = (self.headers.get("Content-Type") or "").strip()
        if not ct.lower().startswith("multipart/form-data"):
            return self._err(415, "unsupported_media_type", "multipart/form-data required")
        cl = self.headers.get("Content-Length")
        if cl is None or not cl.isdigit():
            return self._err(411, "length_required")
        n = int(cl)
        if n > MAX_BLE_UPLOAD:
            self.close_connection = True
            return self._err(413, "too_large", "max %d bytes" % MAX_BLE_UPLOAD)
        raw = self.rfile.read(n)
        try:
            fields = parse_multipart_form(raw, ct)
        except Exception as e:
            return self._err(400, "bad_multipart", str(e)[:200])
        if "session_id" not in fields:
            return self._err(422, "missing_session_id")
        session_id = fields["session_id"].decode("utf-8", "replace").strip()
        try:
            dest = session_dir(session_id)
        except ValueError as e:
            return self._err(422, "bad_session_id", str(e)[:120])
        if "metadata" not in fields or "records" not in fields or "audio" not in fields:
            return self._err(422, "missing_files", "metadata, records, audio required")
        meta_bytes = fields["metadata"]
        rec_bytes = fields["records"]
        aud_bytes = fields["audio"]
        if len(meta_bytes) > 64 * 1024 or len(rec_bytes) > MAX_BLE_UPLOAD:
            return self._err(413, "too_large")
        try:
            meta_obj = json.loads(meta_bytes.decode("utf-8"))
        except (UnicodeDecodeError, ValueError):
            return self._err(422, "bad_metadata", "metadata must be JSON")
        if not isinstance(meta_obj, dict) or meta_obj.get("session_id") != session_id:
            return self._err(422, "bad_metadata", "session_id mismatch")
        os.makedirs(dest, mode=0o700, exist_ok=True)
        os.chmod(dest, 0o700)
        wav_name = session_id + ".wav"
        paths = {
            "metadata.json": meta_bytes,
            "records.jsonl": rec_bytes,
            wav_name: aud_bytes,
        }
        photos_saved = []
        photo_re = re.compile(r"^photo-[A-Za-z0-9._\-]{1,120}\.jpe?g$", re.I)
        for name, data in fields.items():
            if not name.startswith("photo__"):
                continue
            fname = name[7:]
            if not photo_re.match(fname):
                return self._err(422, "bad_filename")
            if len(data) > 15 * 1024 * 1024:
                return self._err(413, "too_large")
            paths[fname] = data
            photos_saved.append(fname)
        for name, data in paths.items():
            if ".." in name or "/" in name or "\\" in name:
                return self._err(422, "bad_filename")
            fd, tmp = tempfile.mkstemp(prefix=".upload.", dir=dest)
            try:
                os.fchmod(fd, 0o600)
                with os.fdopen(fd, "wb") as f:
                    f.write(data)
                    f.flush()
                    os.fsync(f.fileno())
                os.replace(tmp, os.path.join(dest, name))
                os.chmod(os.path.join(dest, name), 0o600)
            except BaseException:
                try:
                    os.unlink(tmp)
                except FileNotFoundError:
                    pass
                raise
        return self._json(200, {
            "ok": True,
            "session_id": session_id,
            "path": dest,
            "photos": photos_saved,
            "received_at": utc_now(),
        })

    def log_message(self, fmt, *args):
        sys.stderr.write("%s - %s\n" % (self.address_string(), fmt % args))


def main():
    os.makedirs(DATA_DIR, mode=0o700, exist_ok=True)
    os.chmod(DATA_DIR, 0o700)
    if not DOCROOT.is_dir():
        print("docroot does not exist: %s" % DOCROOT, file=sys.stderr)
        return 2
    Handler.protocol_version = "HTTP/1.0"
    srv = http.server.ThreadingHTTPServer((BIND, PORT), Handler)
    srv.daemon_threads = True
    print(
        "Serving %s on %s port %d (page %s/, upload POST %s, data %s)"
        % (DOCROOT, BIND, PORT, PUBLIC_PATH, UPLOAD_PATH, DATA_DIR),
        flush=True,
    )
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        srv.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
