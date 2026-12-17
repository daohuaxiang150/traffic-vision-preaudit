"""方法 F 串联推理（部署版）：检测裁剪图 -> 角点矫正 -> 方法 E 识别器。

输入是主口径的 YOLOX 框外扩 0.10 轴对齐裁剪图（BGR）。
几何兜底：预测角点过 gate_ok（凸 + 面积比 0.10~1.20）才 warp；
不过则自动退化为裁剪图直喂识别器，永不抛错。
仅依赖 onnxruntime + opencv + numpy（+ 同目录 plate_rec_infer / rect_common）。
"""
from __future__ import annotations

import logging
import sys
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from rect_common import gate_ok, warp_to_plate  # noqa: E402

logger = logging.getLogger(__name__)

INPUT = 128


def _ensure_bgr(crop: np.ndarray | None) -> np.ndarray | None:
    if crop is None or not isinstance(crop, np.ndarray) or crop.size == 0:
        return None
    if crop.ndim == 2:
        if crop.shape[0] <= 0 or crop.shape[1] <= 0:
            return None
        return cv2.cvtColor(crop, cv2.COLOR_GRAY2BGR)
    if crop.ndim != 3 or crop.shape[0] <= 0 or crop.shape[1] <= 0:
        return None
    channels = crop.shape[2]
    if channels == 3:
        return crop
    if channels == 4:
        return cv2.cvtColor(crop, cv2.COLOR_BGRA2BGR)
    if channels == 1:
        return cv2.cvtColor(crop, cv2.COLOR_GRAY2BGR)
    return None


class PlateChainRecognizer:
    def __init__(self, rectify_onnx: str, rec_onnx: str, intra_op_threads: int = 1):
        import onnxruntime as ort

        sess_options = ort.SessionOptions()
        sess_options.intra_op_num_threads = max(1, min(4, int(intra_op_threads)))
        sess_options.inter_op_num_threads = 1
        self.rect_sess = ort.InferenceSession(
            rectify_onnx,
            sess_options=sess_options,
            providers=["CPUExecutionProvider"],
        )
        self.rect_name = self.rect_sess.get_inputs()[0].name
        from plate_rec_infer import PlateRecognizer

        rec_cfg = str(Path(rec_onnx).with_name("plate_rec_config.json"))
        self.rec = PlateRecognizer(rec_onnx, rec_cfg)

    def predict_corners(self, crop_bgr: np.ndarray) -> np.ndarray:
        bgr = _ensure_bgr(crop_bgr)
        if bgr is None:
            raise ValueError("Invalid crop image for corner prediction")
        resized = cv2.resize(bgr, (INPUT, INPUT))
        rgb = cv2.cvtColor(resized, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
        x = np.ascontiguousarray(((rgb - 0.5) / 0.5).transpose(2, 0, 1)[None], dtype=np.float32)
        return self.rect_sess.run(None, {self.rect_name: x})[0][0].reshape(4, 2)

    def predict(self, crop_bgr: np.ndarray) -> tuple[str, float, bool]:
        """返回 (车牌文本, 置信度, 是否走了矫正)。"""
        bgr = _ensure_bgr(crop_bgr)
        if bgr is None:
            return "", 0.0, False
        try:
            pred = self.predict_corners(bgr)
            if gate_ok(pred, bgr.shape[1], bgr.shape[0]):
                pts_px = pred * np.array([bgr.shape[1], bgr.shape[0]], dtype=np.float32)
                warped = warp_to_plate(bgr, pts_px.astype(np.float32))
                text, conf = self.rec.predict(warped)
                return str(text), float(conf), True
        except Exception as ex:
            logger.warning("Plate rectify failed, falling back to direct crop: %s", ex)
        try:
            text, conf = self.rec.predict(bgr)
            return str(text), float(conf), False
        except Exception as ex:
            logger.warning("Plate recognizer fallback failed: %s", ex)
            return "", 0.0, False
