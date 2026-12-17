#!/usr/bin/env python3
from __future__ import annotations

import argparse
import json
import os
import platform
import shutil
import subprocess
import sys
from pathlib import Path

import cv2
import matplotlib
import numpy as np
from PIL import Image, ImageDraw, ImageFont

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib import font_manager

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DATASET_DIR = REPO_ROOT / "scripts" / "demo" / ".cache" / "dataset"
DEFAULT_FIGURES_DIR = REPO_ROOT / "docs" / "delivery" / "figures"


def configure_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def font_supports_cjk(font_path: Path) -> bool:
    try:
        font = ImageFont.truetype(str(font_path), 28)
    except Exception:
        return False
    bitmaps: list[bytes] = []
    for ch in ("京", "沪", "停"):
        canvas = Image.new("L", (40, 40), 0)
        draw = ImageDraw.Draw(canvas)
        draw.text((4, 4), ch, fill=255, font=font)
        arr = np.asarray(canvas, dtype=np.uint8)
        if int((arr > 32).sum()) < 12:
            return False
        bitmaps.append(arr.tobytes())
    return len(set(bitmaps)) == len(bitmaps)


def find_cjk_font() -> Path:
    env_font = os.environ.get("ZHENGSHEN_CJK_FONT", "").strip()
    if env_font:
        p = Path(env_font)
        if p.is_file() and font_supports_cjk(p):
            return p
        raise RuntimeError(f"ZHENGSHEN_CJK_FONT is missing or lacks CJK glyphs: {env_font}")

    candidates: list[Path] = []
    system = platform.system().lower()
    if system == "windows":
        win_fonts = Path(os.environ.get("WINDIR", r"C:\Windows")) / "Fonts"
        candidates.extend(
            [
                win_fonts / "msyh.ttc",
                win_fonts / "msyhbd.ttc",
                win_fonts / "simhei.ttf",
                win_fonts / "simsun.ttc",
                win_fonts / "Deng.ttf",
            ]
        )
    elif system == "darwin":
        candidates.extend(
            [
                Path("/System/Library/Fonts/PingFang.ttc"),
                Path("/System/Library/Fonts/STHeiti Medium.ttc"),
                Path("/System/Library/Fonts/Hiragino Sans GB.ttc"),
            ]
        )
    else:
        candidates.extend(
            [
                Path("/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"),
                Path("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"),
                Path("/usr/share/fonts/noto-cjk/NotoSansCJK-Bold.ttc"),
                Path("/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc"),
                Path("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc"),
                Path("/usr/share/fonts/truetype/wqy/wqy-microhei.ttc"),
                Path("/usr/share/fonts/wqy-zenhei/wqy-zenhei.ttc"),
                Path("/usr/share/fonts/wqy-microhei/wqy-microhei.ttc"),
            ]
        )

    for candidate in candidates:
        if candidate.is_file() and font_supports_cjk(candidate):
            return candidate

    fc_match = shutil.which("fc-match")
    if fc_match:
        proc = subprocess.run(
            [fc_match, "-f", "%{file}\n", ":lang=zh"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            check=False,
        )
        if proc.returncode == 0:
            matched = Path(proc.stdout.strip().splitlines()[0]) if proc.stdout.strip() else None
            if matched and matched.is_file() and font_supports_cjk(matched):
                return matched

    raise RuntimeError("未找到包含完整中文字形的字体文件，请安装 Noto CJK 或 WenQuanYi 字体，或设置 ZHENGSHEN_CJK_FONT。")


def setup_matplotlib_cjk(font_path: Path) -> None:
    font_manager.fontManager.addfont(str(font_path))
    prop = font_manager.FontProperties(fname=str(font_path))
    plt.rcParams["font.family"] = [prop.get_name(), "DejaVu Sans"]
    plt.rcParams["axes.unicode_minus"] = False


def compute_laplacian_info(image_bgr: np.ndarray) -> tuple[np.ndarray, float, float]:
    gray = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2GRAY)
    lap = cv2.Laplacian(gray, cv2.CV_64F)
    lap_var = float(lap.var())
    blur_score = min(100.0, (lap_var / 150.0) * 100.0)
    lap_abs = np.abs(lap)
    return lap_abs, lap_var, blur_score


def compute_fft_info(image_bgr: np.ndarray) -> tuple[np.ndarray, float, int]:
    gray = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2GRAY)
    h, w = gray.shape[:2]
    crop = gray[int(h * 0.1) : int(h * 0.9), int(w * 0.1) : int(w * 0.9)]
    resized = cv2.resize(crop, (256, 256), interpolation=cv2.INTER_AREA).astype(np.float32)
    resized = resized - float(np.mean(resized))
    window = np.outer(np.hanning(256), np.hanning(256)).astype(np.float32)
    mag = np.abs(np.fft.fftshift(np.fft.fft2(resized * window)))
    log_mag = np.log1p(mag)

    yy, xx = np.ogrid[:256, :256]
    dist = np.sqrt((yy - 128) ** 2 + (xx - 128) ** 2)
    valid = (dist >= 18.0) & (dist <= 115.0) & (np.abs(yy - 128) > 3) & (np.abs(xx - 128) > 3)
    band_vals = mag[valid]
    median_val = float(np.median(band_vals))
    peak_ratio = float(np.max(band_vals)) / max(median_val, 1e-6)
    strong_peaks = int(np.sum(band_vals > median_val * 20.0))
    return log_mag, peak_ratio, strong_peaks


def save_laplacian_figure(clear_bgr: np.ndarray, blur_bgr: np.ndarray, out_path: Path) -> dict[str, float]:
    clear_lap, clear_var, clear_score = compute_laplacian_info(clear_bgr)
    blur_lap, blur_var, blur_score = compute_laplacian_info(blur_bgr)
    clear_p99 = float(np.percentile(clear_lap, 99.0)) if clear_lap.size > 0 else 1.0
    blur_p99 = float(np.percentile(blur_lap, 99.0)) if blur_lap.size > 0 else 1.0
    lap_vmin = 0.0
    lap_vmax = max(clear_p99, blur_p99, 1e-6)

    fig = plt.figure(figsize=(14, 7.5), dpi=300)
    gs = fig.add_gridspec(2, 3, width_ratios=[1.2, 1.2, 0.9], wspace=0.22, hspace=0.30)

    ax1 = fig.add_subplot(gs[0, 0])
    ax1.imshow(cv2.cvtColor(clear_bgr, cv2.COLOR_BGR2RGB))
    ax1.set_title(f"(a) 合规清晰样本 CASE-01\nLaplacian 方差 = {clear_var:.1f}（清晰度 {clear_score:.1f}）", fontsize=10)
    ax1.axis("off")

    ax2 = fig.add_subplot(gs[0, 1])
    ax2.imshow(clear_lap, cmap="inferno", vmin=lap_vmin, vmax=lap_vmax)
    ax2.set_title("(b) CASE-01 Laplacian 梯度响应图\n高频边缘丰富，判定：清晰达标", fontsize=10)
    ax2.axis("off")

    ax3 = fig.add_subplot(gs[1, 0])
    ax3.imshow(cv2.cvtColor(blur_bgr, cv2.COLOR_BGR2RGB))
    ax3.set_title(f"(c) 模糊过曝样本 CASE-04\nLaplacian 方差 = {blur_var:.1f}（清晰度 {blur_score:.1f}）", fontsize=10)
    ax3.axis("off")

    ax4 = fig.add_subplot(gs[1, 1])
    ax4.imshow(blur_lap, cmap="inferno", vmin=lap_vmin, vmax=lap_vmax)
    ax4.set_title("(d) CASE-04 Laplacian 梯度响应图\n边缘高频显著衰减，触发 VISION_IMAGE_BLUR", fontsize=10)
    ax4.axis("off")

    ax5 = fig.add_subplot(gs[:, 2])
    labels = ["CASE-01\n清晰样本", "CASE-04\n模糊样本"]
    values = [clear_var, blur_var]
    colors = ["#10b981", "#ef4444"]
    bars = ax5.bar(labels, values, color=colors, width=0.52, edgecolor="#1e293b", linewidth=0.8)
    ax5.axhline(90.0, color="#f59e0b", linestyle="--", linewidth=1.8, label="瑕疵阈值 (Var = 90.0)")
    ax5.axhline(150.0, color="#2563eb", linestyle=":", linewidth=1.6, label="满分基线 (Var = 150.0)")
    for bar, val in zip(bars, values):
        ax5.text(
            bar.get_x() + bar.get_width() / 2.0,
            val + max(values) * 0.02,
            f"{val:.1f}",
            ha="center",
            va="bottom",
            fontsize=10,
            fontweight="bold",
        )
    ax5.set_ylabel("Laplacian 梯度方差", fontsize=10)
    ax5.set_title("(e) 清晰度定量指标对比", fontsize=10)
    ax5.set_ylim(0, max(values) * 1.18)
    ax5.grid(axis="y", linestyle="--", alpha=0.35)
    ax5.legend(loc="upper right", fontsize=8.5)

    fig.suptitle("图：违法停车证据清晰与模糊样本 Laplacian 方差特征对比分析", fontsize=13, fontweight="bold", y=0.98)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=300, bbox_inches="tight", facecolor="white")
    plt.close(fig)
    return {
        "clearLaplacianVar": round(clear_var, 2),
        "blurLaplacianVar": round(blur_var, 2),
    }


def save_fft_moire_figure(normal_bgr: np.ndarray, reshoot_bgr: np.ndarray, out_path: Path) -> dict[str, float | int]:
    norm_spec, norm_ratio, norm_peaks = compute_fft_info(normal_bgr)
    reshoot_spec, reshoot_ratio, reshoot_peaks = compute_fft_info(reshoot_bgr)
    fft_vmin = float(min(np.min(norm_spec), np.min(reshoot_spec)))
    fft_vmax = float(max(np.max(norm_spec), np.max(reshoot_spec)))

    fig = plt.figure(figsize=(14, 7.5), dpi=300)
    gs = fig.add_gridspec(2, 3, width_ratios=[1.2, 1.2, 0.9], wspace=0.22, hspace=0.30)

    ax1 = fig.add_subplot(gs[0, 0])
    ax1.imshow(cv2.cvtColor(normal_bgr, cv2.COLOR_BGR2RGB))
    ax1.set_title("(a) 程序化合成规范样本 CASE-01\n无屏幕黑边、无周期性摩尔纹", fontsize=10)
    ax1.axis("off")

    ax2 = fig.add_subplot(gs[0, 1])
    ax2.imshow(norm_spec, cmap="viridis", vmin=fft_vmin, vmax=fft_vmax)
    for r in (18, 115):
        circle = plt.Circle((128, 128), r, color="#f8fafc", fill=False, linestyle="--", linewidth=0.9, alpha=0.75)
        ax2.add_patch(circle)
    ax2.set_title(f"(b) CASE-01 2D FFT 频谱图\n带通峰中比 = {norm_ratio:.1f}，强峰数 = {norm_peaks}", fontsize=10)
    ax2.axis("off")

    ax3 = fig.add_subplot(gs[1, 0])
    ax3.imshow(cv2.cvtColor(reshoot_bgr, cv2.COLOR_BGR2RGB))
    ax3.set_title("(c) 疑似屏幕翻拍样本 CASE-05\n四周深色边框 + 周期性斜向摩尔纹", fontsize=10)
    ax3.axis("off")

    ax4 = fig.add_subplot(gs[1, 1])
    ax4.imshow(reshoot_spec, cmap="viridis", vmin=fft_vmin, vmax=fft_vmax)
    for r in (18, 115):
        circle = plt.Circle((128, 128), r, color="#f8fafc", fill=False, linestyle="--", linewidth=0.9, alpha=0.75)
        ax4.add_patch(circle)
    ax4.set_title(f"(d) CASE-05 2D FFT 频谱图\n非轴对称高频尖峰（峰中比 = {reshoot_ratio:.1f}，强峰数 = {reshoot_peaks}）", fontsize=10)
    ax4.axis("off")

    ax5 = fig.add_subplot(gs[:, 2])
    labels = ["CASE-01\n正常图像", "CASE-05\n翻拍样本"]
    values = [norm_ratio, reshoot_ratio]
    colors = ["#2563eb", "#ea580c"]
    bars = ax5.bar(labels, values, color=colors, width=0.52, edgecolor="#1e293b", linewidth=0.8)
    ax5.axhline(35.0, color="#dc2626", linestyle="--", linewidth=1.8, label="摩尔纹门槛 (Ratio ≥ 35.0)")
    for bar, val in zip(bars, values):
        ax5.text(
            bar.get_x() + bar.get_width() / 2.0,
            val + max(values) * 0.02,
            f"{val:.1f}",
            ha="center",
            va="bottom",
            fontsize=10,
            fontweight="bold",
        )
    ax5.set_ylabel("带通非轴峰值 / 中位数比值", fontsize=10)
    ax5.set_title("(e) 2D FFT 摩尔纹峰中比对比", fontsize=10)
    ax5.set_ylim(0, max(max(values) * 1.18, 50.0))
    ax5.grid(axis="y", linestyle="--", alpha=0.35)
    ax5.legend(loc="upper left", fontsize=8.5)

    fig.suptitle("图：正常取证图与疑似屏幕翻拍图 2D FFT 频谱摩尔纹特征对比", fontsize=13, fontweight="bold", y=0.98)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=300, bbox_inches="tight", facecolor="white")
    plt.close(fig)
    return {
        "normalPeakRatio": round(norm_ratio, 2),
        "normalStrongPeaks": norm_peaks,
        "reshootPeakRatio": round(reshoot_ratio, 2),
        "reshootStrongPeaks": reshoot_peaks,
    }


def main() -> int:
    configure_utf8_stdio()
    parser = argparse.ArgumentParser(description="生成 300 DPI 论文视觉质检特征对比图")
    parser.add_argument("--dataset-dir", default=str(DEFAULT_DATASET_DIR))
    parser.add_argument("--output-dir", default=str(DEFAULT_FIGURES_DIR))
    args = parser.parse_args()

    dataset_dir = Path(args.dataset_dir).resolve()
    output_dir = Path(args.output_dir).resolve()

    manifest_path = dataset_dir / "manifest.json"
    if not manifest_path.is_file():
        raise FileNotFoundError(
            f"未找到合成数据集清单 {manifest_path}，请先执行 scripts/demo/generate_demo_dataset.py"
        )

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    font_path = find_cjk_font()
    setup_matplotlib_cjk(font_path)

    c1_path = Path(manifest["cases"]["CASE-01-COMPLIANT"]["files"][0])
    c4_path = Path(manifest["cases"]["CASE-04-BLUR-AND-OVEREXPOSED"]["files"][0])
    c5_path = Path(manifest["cases"]["CASE-05-GPS-DRIFT-AND-RESHOOT"]["files"][0])

    clear_bgr = cv2.imread(str(c1_path))
    blur_bgr = cv2.imread(str(c4_path))
    reshoot_bgr = cv2.imread(str(c5_path))
    if clear_bgr is None or blur_bgr is None or reshoot_bgr is None:
        raise RuntimeError("读取合成数据集图像失败，请先运行 generate_demo_dataset.py")

    fig1 = output_dir / "laplacian_blur_comparison.png"
    fig2 = output_dir / "fft_moire_reshoot_comparison.png"

    lap_stats = save_laplacian_figure(clear_bgr, blur_bgr, fig1)
    fft_stats = save_fft_moire_figure(clear_bgr, reshoot_bgr, fig2)

    print(f"[FIGURES] Generated 300 DPI thesis figures at: {output_dir}")
    print(f"  - {fig1.name}: {lap_stats}")
    print(f"  - {fig2.name}: {fft_stats}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
