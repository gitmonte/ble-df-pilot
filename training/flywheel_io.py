"""Shared helpers for flywheel retraining (no session-specific data)."""
from __future__ import annotations

from collections import Counter
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch

from zerohero_lib.config import (
    DIRECTION_CLASSES,
    DISTANCE_CLASSES,
    PROJECT_ROOT,
    TIME_STEPS_FULL,
)
from zerohero_lib.model import TinyZeroHeroCNN, count_parameters
from zerohero_lib.train_core import _accuracy, _confusion
from zerohero_lib.windows import WindowSample

__all__ = ["WWW", "LIVE_ONNX", "LIVE_META", "WindowSample", "hide_home", "slim", "load_live_cnn", "eval_torch", "majority_dir", "mirror_sample", "export_onnx_full"]

WWW = PROJECT_ROOT / "www"
LIVE_ONNX = WWW / "model.onnx"
LIVE_META = WWW / "model_meta.json"


def hide_home(path: Path | str) -> str:
    """Return a path with the current home directory replaced by ~."""
    return str(path).replace(str(Path.home()), "~")


def slim(res: dict) -> dict:
    return {
        "n": res.get("n"),
        "accuracy_dist": None if res.get("accuracy_dist") is None else round(float(res["accuracy_dist"]), 3),
        "accuracy_dir": None if res.get("accuracy_dir") is None else round(float(res["accuracy_dir"]), 3),
        "confusion_dir": res.get("confusion_dir"),
        "pred_counts": res.get("pred_counts"),
        "truth_counts": res.get("truth_counts"),
        "n_classes_predicted": res.get("n_classes_predicted"),
        "majority": res.get("majority"),
    }


def load_live_cnn(path: Path) -> TinyZeroHeroCNN:
    model = TinyZeroHeroCNN(time_steps=int(TIME_STEPS_FULL), temporal_pool=True)
    onx = onnx.load(str(path))
    sd = model.state_dict()
    loaded = []
    for t in onx.graph.initializer:
        if t.name not in sd:
            continue
        arr = torch.from_numpy(onnx.numpy_helper.to_array(t).copy())
        if tuple(sd[t.name].shape) != tuple(arr.shape):
            raise RuntimeError(f"shape mismatch {t.name}")
        sd[t.name] = arr
        loaded.append(t.name)
    missing = [k for k in sd if k not in loaded]
    if missing:
        raise RuntimeError(f"missing weights {missing}")
    model.load_state_dict(sd)
    return model


def eval_torch(model, samples) -> dict:
    if not samples:
        return {
            "n": 0,
            "accuracy_dist": 0.0,
            "accuracy_dir": 0.0,
            "pred_counts": {},
            "truth_counts": {},
            "n_classes_predicted": 0,
            "majority": 0.0,
        }
    model.eval()
    xs = torch.from_numpy(np.stack([s.x for s in samples]).astype(np.float32))
    dist_map = {c: i for i, c in enumerate(DISTANCE_CLASSES)}
    dir_map = {c: i for i, c in enumerate(DIRECTION_CLASSES)}
    with torch.no_grad():
        ld, lr = model(xs)
        yp_d = ld.argmax(1).tolist()
        yp_r = lr.argmax(1).tolist()
    yt_d = [dist_map[s.distance_band] for s in samples]
    yt_r = [dir_map[s.direction] for s in samples]
    pred_counts = dict(Counter(DIRECTION_CLASSES[i] for i in yp_r))
    truth_counts = dict(Counter(s.direction for s in samples))
    maj = max(truth_counts.values()) / len(samples) if samples else 0.0
    return {
        "n": len(samples),
        "accuracy_dist": _accuracy(yt_d, yp_d),
        "accuracy_dir": _accuracy(yt_r, yp_r),
        "confusion_dir": _confusion(DIRECTION_CLASSES, yt_r, yp_r),
        "pred_counts": pred_counts,
        "truth_counts": truth_counts,
        "n_classes_predicted": len([k for k, v in pred_counts.items() if v]),
        "majority": round(maj, 3),
        "param_count": count_parameters(model),
    }


def majority_dir(samples) -> float:
    if not samples:
        return 0.0
    return Counter(s.direction for s in samples).most_common(1)[0][1] / len(samples)


def mirror_sample(s: WindowSample) -> WindowSample:
    x = s.x.copy()
    x[2] *= -1.0
    x[3] *= -1.0
    x[7] *= -1.0
    x[8] *= -1.0
    new_dir = s.direction
    if s.direction == "left":
        new_dir = "right"
    elif s.direction == "right":
        new_dir = "left"
    return WindowSample(
        session_id=s.session_id,
        site=s.site,
        end_timestamp_ms=s.end_timestamp_ms,
        x=x,
        distance_band=s.distance_band,
        direction=new_dir,
        mean_rssi=s.mean_rssi,
    )


def export_onnx_full(model: TinyZeroHeroCNN, path: Path) -> dict:
    path.parent.mkdir(parents=True, exist_ok=True)
    model.eval()
    dummy = torch.randn(1, 9, int(TIME_STEPS_FULL))
    with torch.no_grad():
        torch.onnx.export(
            model,
            dummy,
            str(path),
            input_names=["sensor_window"],
            output_names=["logits_distance", "logits_direction"],
            dynamic_axes={"sensor_window": {0: "batch"}},
            opset_version=18,
            dynamo=False,
        )
        pt_d, pt_r = model(dummy)
    onnx.checker.check_model(onnx.load(str(path)))
    sess = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
    ort_out = sess.run(None, {"sensor_window": dummy.numpy()})
    max_diff = max(
        float(np.max(np.abs(pt_d.detach().numpy() - ort_out[0]))),
        float(np.max(np.abs(pt_r.detach().numpy() - ort_out[1]))),
    )
    return {
        "path": hide_home(path),
        "input_shape": [1, 9, int(TIME_STEPS_FULL)],
        "max_abs_diff_pt_vs_ort": round(max_diff, 8),
    }
