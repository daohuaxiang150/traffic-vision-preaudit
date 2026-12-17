# -*- coding: utf-8 -*-
"""车牌识别 ONNX 推理（零 PyTorch 依赖，仅 onnxruntime + opencv + numpy）。

预处理与解码逻辑与训练侧 lpr_common.py 严格一致（固定口径）：
等比缩放居中 + 114 灰边填充至 48x160，BGR->RGB，/255 后 (x-0.5)/0.5。
"""
from __future__ import annotations

import json
from pathlib import Path

import cv2
import numpy as np
import onnxruntime as ort

INPUT_H, INPUT_W, PAD_VALUE = 48, 160, 114


def _preprocess(crop_bgr: np.ndarray) -> np.ndarray:
    h, w = crop_bgr.shape[:2]
    scale = min(INPUT_W / w, INPUT_H / h)
    nw, nh = max(1, round(w * scale)), max(1, round(h * scale))
    resized = cv2.resize(crop_bgr, (nw, nh), interpolation=cv2.INTER_LINEAR)
    canvas = np.full((INPUT_H, INPUT_W, 3), PAD_VALUE, dtype=np.uint8)
    y0, x0 = (INPUT_H - nh) // 2, (INPUT_W - nw) // 2
    canvas[y0:y0 + nh, x0:x0 + nw] = resized
    rgb = cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB)
    x = (rgb.astype(np.float32) / 255.0 - 0.5) / 0.5
    return np.transpose(x, (2, 0, 1))


class PlateRecognizer:
    def __init__(self, onnx_path: str | Path, config_path: str | Path, threads: int = 1):
        cfg = json.loads(Path(config_path).read_text(encoding="utf-8"))
        self.chars: list[str] = cfg["chars"]  # 索引 i 对应类别 i+1（0 为 CTC blank）
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = threads
        opts.inter_op_num_threads = 1
        self.session = ort.InferenceSession(str(onnx_path), sess_options=opts,
                                            providers=["CPUExecutionProvider"])
        self.input_name = self.session.get_inputs()[0].name

    def _decode(self, logits: np.ndarray) -> tuple[str, float]:
        shifted = logits - logits.max(axis=1, keepdims=True)
        exp = np.exp(shifted)
        probs = exp / exp.sum(axis=1, keepdims=True)
        best = probs.argmax(axis=1)
        best_p = probs.max(axis=1)
        chars, confs, prev = [], [], 0
        for t in range(logits.shape[0]):
            idx = int(best[t])
            if idx != 0 and idx != prev:
                chars.append(self.chars[idx - 1])
                confs.append(float(best_p[t]))
            prev = idx
        return "".join(chars), (float(np.mean(confs)) if confs else 0.0)

    def predict(self, crop_bgr: np.ndarray) -> tuple[str, float]:
        x = _preprocess(crop_bgr)[None, ...]
        logits = self.session.run(None, {self.input_name: x})[0]
        return self._decode(logits[0])

    def predict_batch(self, crops: list[np.ndarray]) -> list[tuple[str, float]]:
        if not crops:
            return []
        x = np.stack([_preprocess(c) for c in crops])
        logits = self.session.run(None, {self.input_name: x})[0]
        return [self._decode(logits[i]) for i in range(len(crops))]
