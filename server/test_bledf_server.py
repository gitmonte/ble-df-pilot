#!/usr/bin/env python3
"""Upload-handler tests for the standalone collector server."""
from __future__ import annotations

import io
import json
import os
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

import bledf_server


def _multipart(fields: dict[str, tuple[str | None, bytes, str]]) -> tuple[bytes, str]:
    boundary = "----TestBoundary7a3c"
    buf = io.BytesIO()
    for name, (filename, data, ctype) in fields.items():
        buf.write(f"--{boundary}\r\n".encode())
        if filename:
            buf.write(f'Content-Disposition: form-data; name="{name}"; filename="{filename}"\r\n'.encode())
        else:
            buf.write(f'Content-Disposition: form-data; name="{name}"\r\n'.encode())
        buf.write(f"Content-Type: {ctype}\r\n\r\n".encode())
        buf.write(data)
        buf.write(b"\r\n")
    buf.write(f"--{boundary}--\r\n".encode())
    return buf.getvalue(), f"multipart/form-data; boundary={boundary}"


class ServerTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        (root / "www").mkdir()
        (root / "www" / "index.html").write_text("<h1>ok</h1>", encoding="utf-8")
        self.data = root / "data"
        self.data.mkdir()
        bledf_server.DOCROOT = (root / "www").resolve()
        bledf_server.DATA_DIR = self.data.resolve()
        bledf_server.PUBLIC_PATH = "/ble-df-collector"
        bledf_server.UPLOAD_PATH = "/ble-df-collector/upload"
        bledf_server.ALLOWED_NET = None
        self.httpd = bledf_server.http.server.ThreadingHTTPServer(("127.0.0.1", 0), bledf_server.Handler)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.port}"

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.tmp.cleanup()

    def test_page_is_served(self):
        with urllib.request.urlopen(self.base + "/ble-df-collector/") as res:
            self.assertEqual(res.status, 200)
            self.assertIn(b"ok", res.read())

    def test_upload_roundtrip(self):
        sid = "s-example-001"
        meta = json.dumps({"session_id": sid, "record_count": 1}).encode()
        rec = (json.dumps({"timestamp": 0, "type": "event", "payload": {"text": "start"}}) + "\n").encode()
        body, ctype = _multipart({
            "session_id": (None, sid.encode(), "text/plain"),
            "metadata": ("metadata.json", meta, "application/json"),
            "records": ("records.jsonl", rec, "application/x-ndjson"),
            "audio": (sid + ".wav", b"RIFF....WAVEfmt ", "audio/wav"),
        })
        req = urllib.request.Request(
            self.base + "/ble-df-collector/upload",
            data=body,
            method="POST",
            headers={"Content-Type": ctype},
        )
        with urllib.request.urlopen(req) as res:
            payload = json.loads(res.read().decode())
        self.assertTrue(payload["ok"])
        dest = self.data / sid
        self.assertTrue((dest / "metadata.json").is_file())
        self.assertTrue((dest / "records.jsonl").is_file())
        self.assertTrue((dest / f"{sid}.wav").is_file())

    def test_rejects_session_id_mismatch(self):
        meta = json.dumps({"session_id": "other"}).encode()
        body, ctype = _multipart({
            "session_id": (None, b"s-example-001", "text/plain"),
            "metadata": ("metadata.json", meta, "application/json"),
            "records": ("records.jsonl", b"{}\n", "application/x-ndjson"),
            "audio": ("s-example-001.wav", b"RIFF", "audio/wav"),
        })
        req = urllib.request.Request(
            self.base + "/ble-df-collector/upload",
            data=body,
            method="POST",
            headers={"Content-Type": ctype},
        )
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            urllib.request.urlopen(req)
        self.assertEqual(ctx.exception.code, 422)


if __name__ == "__main__":
    unittest.main()
