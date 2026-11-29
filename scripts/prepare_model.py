#!/usr/bin/env python3
"""
Cloud-Only MDX-Net Model Preparation & Quality Gate Pipeline (scripts/prepare_model.py)

Runs exclusively inside GitHub Actions / Cloud Sandbox:
1. Downloads Kim_Vocal_2.onnx from official UVR HuggingFace mirrors (with fallback).
2. Inspects actual input/output tensor names and dimensions via onnxruntime.
3. Attempts FP16 conversion (onnxconverter-common, keep_io_types=True) to cut model size ~50%.
4. Runs an automated Quality & Sanity Gate on a synthetic vocal+music mixture:
   - Verifies zero NaN / Inf values
   - Computes Cosine Similarity (> 0.98) & Max Abs Error vs FP32 reference
   - Automatically selects FP16 if passing, or safely falls back to FP32.
5. Exports:
   - app/src/main/assets/kim_vocal_2.onnx
   - app/src/main/assets/model_config.json
   - app/src/main/assets/test_stft_reference.json (Python vs Kotlin STFT/iSTFT parity check)
   - model_report.md (Summary for GitHub Actions & Release Notes)
"""

from __future__ import annotations

import hashlib
import json
import math
import os
import shutil
import sys
import tempfile
from pathlib import Path
from typing import Any

import numpy as np
import onnx
import onnxruntime as ort
import requests

REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets"
REPORT_PATH = REPO_ROOT / "model_report.md"

MODEL_SOURCES = [
    "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/Kim_Vocal_2.onnx",
    "https://huggingface.co/Derur/UVR-models/resolve/main/Kim_Vocal_2.onnx",
    "https://huggingface.co/seanghay/uvr_models/resolve/main/Kim_Vocal_2.onnx",
    "https://huggingface.co/Politrees/UVR_resources/resolve/main/MDXNet_models/Kim_Vocal_2.onnx",
]

DEFAULT_N_FFT = 6144
DEFAULT_HOP_LENGTH = 1024
DEFAULT_SAMPLE_RATE = 44100
DEFAULT_COMPENSATE = 1.035

# Quality Gate Thresholds
MIN_COSINE_SIMILARITY = 0.98
MAX_ABS_ERROR_THRESHOLD = 0.25


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def download_model(dest: Path) -> str:
    """Download Kim_Vocal_2.onnx from official mirrors with retries and validation."""
    last_error: Exception | None = None
    for url in MODEL_SOURCES:
        print(f"[prepare_model] Attempting download: {url}")
        try:
            with requests.get(url, stream=True, timeout=120, allow_redirects=True) as resp:
                resp.raise_for_status()
                total = int(resp.headers.get("content-length", 0))
                if total and total < 10_000_000:
                    raise ValueError(f"Suspiciously small file ({total} bytes) from {url}")
                tmp_path = dest.with_suffix(".download")
                downloaded = 0
                with tmp_path.open("wb") as out:
                    for chunk in resp.iter_content(chunk_size=1024 * 1024):
                        if chunk:
                            out.write(chunk)
                            downloaded += len(chunk)
                if downloaded < 10_000_000:
                    raise ValueError(f"Downloaded payload too small ({downloaded} bytes)")
                tmp_path.replace(dest)
                print(
                    f"[prepare_model] Downloaded {downloaded / (1024 * 1024):.2f} MB from {url}"
                )
                return url
        except Exception as exc:
            print(f"[prepare_model] Mirror failed ({url}): {exc}")
            last_error = exc
    raise RuntimeError(f"Failed to download Kim_Vocal_2.onnx from all mirrors: {last_error}")


def reflect_pad_1d(signal: np.ndarray, pad: int) -> np.ndarray:
    """Exact reflect padding matching PyTorch torch.stft(center=True) and Kotlin StftProcessor."""
    return np.pad(signal, (pad, pad), mode="reflect")


def hann_periodic(n_fft: int) -> np.ndarray:
    """Periodic Hann window matching torch.hann_window(n_fft, periodic=True)."""
    n = np.arange(n_fft, dtype=np.float64)
    return (0.5 * (1.0 - np.cos(2.0 * math.pi * n / n_fft))).astype(np.float32)


def stft_1d(signal: np.ndarray, n_fft: int, hop_length: int) -> tuple[np.ndarray, np.ndarray]:
    """Compute real & imag STFT [num_frames, n_fft//2 + 1] with reflect padding (center=True)."""
    pad = n_fft // 2
    padded = reflect_pad_1d(signal.astype(np.float32), pad)
    window = hann_periodic(n_fft)
    num_frames = 1 + (len(padded) - n_fft) // hop_length
    n_bins = n_fft // 2 + 1
    real = np.zeros((num_frames, n_bins), dtype=np.float32)
    imag = np.zeros((num_frames, n_bins), dtype=np.float32)
    for frame in range(num_frames):
        start = frame * hop_length
        segment = padded[start : start + n_fft] * window
        spec = np.fft.rfft(segment)
        real[frame] = spec.real.astype(np.float32)
        imag[frame] = spec.imag.astype(np.float32)
    return real, imag


def istft_1d(
    real: np.ndarray, imag: np.ndarray, n_fft: int, hop_length: int, output_length: int
) -> np.ndarray:
    """Inverse STFT with squared-Hann COLA normalization matching Kotlin StftProcessor."""
    pad = n_fft // 2
    num_frames = real.shape[0]
    padded_len = n_fft + (num_frames - 1) * hop_length
    window = hann_periodic(n_fft)
    window_sq = window * window

    accum = np.zeros(padded_len, dtype=np.float64)
    norm = np.zeros(padded_len, dtype=np.float64)

    for frame in range(num_frames):
        spec = real[frame].astype(np.float64) + 1j * imag[frame].astype(np.float64)
        time_frame = np.fft.irfft(spec, n=n_fft)
        start = frame * hop_length
        accum[start : start + n_fft] += time_frame * window
        norm[start : start + n_fft] += window_sq

    mask = norm > 1e-8
    accum[mask] /= norm[mask]
    return accum[pad : pad + output_length].astype(np.float32)


def generate_synthetic_mixture(chunk_samples: int, sample_rate: int) -> tuple[np.ndarray, np.ndarray]:
    """Generate a realistic stereo test mixture: modulated vocal formants + overlapping music/noise."""
    rng = np.random.default_rng(42)
    t = np.arange(chunk_samples, dtype=np.float32) / float(sample_rate)

    # Vocal-like harmonic formant signal (center-panned, syllabic amplitude envelope)
    syllable_env = 0.5 + 0.5 * np.sin(2.0 * math.pi * 3.2 * t)
    f0 = 190.0 + 35.0 * np.sin(2.0 * math.pi * 1.4 * t)
    phase = 2.0 * math.pi * np.cumsum(f0) / float(sample_rate)
    vocals = syllable_env * (
        0.45 * np.sin(phase)
        + 0.30 * np.sin(2.0 * phase)
        + 0.18 * np.sin(3.0 * phase)
        + 0.10 * np.sin(5.0 * phase)
    )

    # Background music: bass pulse + stereo synth chord + hi-hat broadband noise
    bass = 0.28 * np.sin(2.0 * math.pi * 65.0 * t) * (0.5 + 0.5 * np.sin(2.0 * math.pi * 2.0 * t))
    chord_l = 0.20 * np.sin(2.0 * math.pi * 440.0 * t) + 0.15 * np.sin(2.0 * math.pi * 554.37 * t)
    chord_r = 0.20 * np.sin(2.0 * math.pi * 659.25 * t) + 0.15 * np.sin(2.0 * math.pi * 880.0 * t)
    noise_l = 0.06 * rng.standard_normal(chunk_samples).astype(np.float32)
    noise_r = 0.06 * rng.standard_normal(chunk_samples).astype(np.float32)

    left = np.clip(vocals + bass + chord_l + noise_l, -0.98, 0.98).astype(np.float32)
    right = np.clip(vocals + bass + chord_r + noise_r, -0.98, 0.98).astype(np.float32)
    return left, right


def build_mdx_tensor(
    left: np.ndarray, right: np.ndarray, n_fft: int, hop_length: int, dim_f: int, dim_t: int
) -> np.ndarray:
    """Pack stereo STFT into MDX-Net input tensor [1, 4, dim_f, dim_t]."""
    l_r, l_i = stft_1d(left, n_fft, hop_length)
    r_r, r_i = stft_1d(right, n_fft, hop_length)

    # Transpose [frames, bins] -> [bins, frames] and slice [dim_f, dim_t]
    tensor = np.zeros((1, 4, dim_f, dim_t), dtype=np.float32)
    frames = min(dim_t, l_r.shape[0])
    bins = min(dim_f, l_r.shape[1])

    tensor[0, 0, :bins, :frames] = l_r[:frames, :bins].T
    tensor[0, 1, :bins, :frames] = l_i[:frames, :bins].T
    tensor[0, 2, :bins, :frames] = r_r[:frames, :bins].T
    tensor[0, 3, :bins, :frames] = r_i[:frames, :bins].T
    return tensor


def inspect_onnx(model_path: Path) -> dict[str, Any]:
    """Validate ONNX graph integrity via onnx.checker and inspect real I/O tensor dimensions."""
    print(f"[prepare_model] Validating ONNX graph with onnx.checker: {model_path.name}")
    onnx.checker.check_model(str(model_path))

    sess = ort.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
    inp = sess.get_inputs()[0]
    out = sess.get_outputs()[0]
    in_shape = list(inp.shape)
    out_shape = list(out.shape)
    print(f"[prepare_model] Input: name={inp.name}, shape={in_shape}, type={inp.type}")
    print(f"[prepare_model] Output: name={out.name}, shape={out_shape}, type={out.type}")

    dim_c = int(in_shape[1]) if len(in_shape) >= 4 and isinstance(in_shape[1], int) else 4
    dim_f = int(in_shape[2]) if len(in_shape) >= 4 and isinstance(in_shape[2], int) else 3072
    dim_t = int(in_shape[3]) if len(in_shape) >= 4 and isinstance(in_shape[3], int) else 256

    if dim_c != 4:
        raise RuntimeError(f"Expected 4-channel stereo complex STFT input (dim_c=4), got dim_c={dim_c}")

    # Derive n_fft consistent with Kim_Vocal_2 (n_fft=6144 has n_fft/2=3072 bins)
    n_fft = DEFAULT_N_FFT
    if dim_f > (n_fft // 2 + 1):
        n_fft = dim_f * 2

    return {
        "input_name": inp.name,
        "output_name": out.name,
        "input_shape": [str(x) for x in in_shape],
        "output_shape": [str(x) for x in out_shape],
        "dim_c": dim_c,
        "dim_f": dim_f,
        "dim_t": dim_t,
        "n_fft": n_fft,
        "hop_length": DEFAULT_HOP_LENGTH,
        "sample_rate": DEFAULT_SAMPLE_RATE,
        "compensate": DEFAULT_COMPENSATE,
    }


def convert_to_fp16(fp32_path: Path, fp16_path: Path) -> bool:
    """Convert ONNX model to FP16 keeping I/O float32 for seamless mobile inference."""
    try:
        from onnxconverter_common import float16

        print("[prepare_model] Converting model to FP16 (keep_io_types=True)...")
        model = onnx.load(str(fp32_path))
        model_fp16 = float16.convert_float_to_float16(
            model,
            keep_io_types=True,
            disable_shape_infer=False,
        )
        onnx.save(model_fp16, str(fp16_path))
        size_mb = fp16_path.stat().st_size / (1024 * 1024)
        print(f"[prepare_model] FP16 model generated: {size_mb:.2f} MB")
        return True
    except Exception as exc:
        print(f"[prepare_model] FP16 conversion failed: {exc}")
        return False


def run_quality_gate(
    fp32_path: Path, fp16_path: Path | None, meta: dict[str, Any]
) -> dict[str, Any]:
    """Run FP32 vs FP16 Quality & Sanity Gate on a realistic synthetic vocal+music signal."""
    dim_f = meta["dim_f"]
    dim_t = meta["dim_t"]
    n_fft = meta["n_fft"]
    hop_length = meta["hop_length"]
    sample_rate = meta["sample_rate"]
    chunk_samples = (dim_t - 1) * hop_length

    left, right = generate_synthetic_mixture(chunk_samples, sample_rate)
    input_tensor = build_mdx_tensor(left, right, n_fft, hop_length, dim_f, dim_t)

    print("[prepare_model] Running FP32 inference...")
    sess_fp32 = ort.InferenceSession(str(fp32_path), providers=["CPUExecutionProvider"])
    out_fp32 = sess_fp32.run([meta["output_name"]], {meta["input_name"]: input_tensor})[0]

    fp32_has_bad = bool(np.isnan(out_fp32).any() or np.isinf(out_fp32).any())
    if fp32_has_bad:
        raise RuntimeError("FP32 reference model produced NaN or Inf values!")

    fp32_rms = float(np.sqrt(np.mean(out_fp32.astype(np.float64) ** 2)))
    if fp32_rms <= 1e-6:
        raise RuntimeError(f"FP32 reference model produced near-zero output (rms={fp32_rms})")
    print(f"[prepare_model] FP32 output OK | shape={out_fp32.shape}, rms={fp32_rms:.6f}")

    gate_result: dict[str, Any] = {
        "selected_precision": "FP32",
        "fp32_rms": round(fp32_rms, 6),
        "fp16_attempted": fp16_path is not None and fp16_path.exists(),
        "has_nan_or_inf": False,
        "cosine_similarity": 1.0,
        "max_abs_error": 0.0,
        "mean_abs_error": 0.0,
        "status": "passed_fp32_fallback",
    }

    if fp16_path is not None and fp16_path.exists():
        try:
            print("[prepare_model] Validating FP16 ONNX graph and running Quality Gate...")
            onnx.checker.check_model(str(fp16_path))
            sess_fp16 = ort.InferenceSession(str(fp16_path), providers=["CPUExecutionProvider"])
            out_fp16 = sess_fp16.run([meta["output_name"]], {meta["input_name"]: input_tensor})[0]

            has_bad = bool(np.isnan(out_fp16).any() or np.isinf(out_fp16).any())
            fp16_rms = float(np.sqrt(np.mean(out_fp16.astype(np.float64) ** 2))) if not has_bad else 0.0
            gate_result["has_nan_or_inf"] = has_bad

            if has_bad or fp16_rms <= 1e-6:
                print(
                    f"[prepare_model] FP16 FAILED Quality Gate (nan/inf={has_bad}, rms={fp16_rms:.6f})! Falling back to FP32."
                )
                gate_result["status"] = "fp16_failed_nan_or_zero_fallback_fp32"
                return gate_result

            a = out_fp32.reshape(-1).astype(np.float64)
            b = out_fp16.reshape(-1).astype(np.float64)
            denom = float(np.linalg.norm(a) * np.linalg.norm(b))
            cos_sim = float(np.dot(a, b) / denom) if denom > 1e-12 else 0.0
            diff = np.abs(a - b)
            max_err = float(np.max(diff))
            mean_err = float(np.mean(diff))

            gate_result["cosine_similarity"] = round(cos_sim, 6)
            gate_result["max_abs_error"] = round(max_err, 6)
            gate_result["mean_abs_error"] = round(mean_err, 6)

            print(
                f"[prepare_model] Quality Gate Metrics: "
                f"cosine_similarity={cos_sim:.6f}, max_abs_error={max_err:.6f}, mean_abs_error={mean_err:.6f}, fp16_rms={fp16_rms:.6f}"
            )

            if cos_sim >= MIN_COSINE_SIMILARITY and max_err <= MAX_ABS_ERROR_THRESHOLD:
                gate_result["selected_precision"] = "FP16"
                gate_result["status"] = "passed_fp16"
                print("[prepare_model] FP16 PASSED Quality Gate! Adopting FP16 model.")
            else:
                gate_result["status"] = "fp16_below_threshold_fallback_fp32"
                print(
                    "[prepare_model] FP16 below quality threshold "
                    f"(cos={cos_sim:.4f}, max_err={max_err:.4f}). Falling back to FP32."
                )
        except Exception as exc:
            print(f"[prepare_model] FP16 inference error ({exc}). Falling back to FP32.")
            gate_result["status"] = f"fp16_runtime_error_fallback_fp32: {exc}"

    return gate_result


def generate_stft_reference(n_fft: int, hop_length: int) -> dict[str, Any]:
    """Generate a deterministic compact reference JSON to verify Python <-> Kotlin STFT/iSTFT parity."""
    # Use 3 full frames (2 * hop_length) so file stays compact (~20KB) while exercising reflect padding & COLA
    ref_len = hop_length * 2
    t = np.arange(ref_len, dtype=np.float32) / float(DEFAULT_SAMPLE_RATE)
    signal = (
        0.5 * np.sin(2.0 * math.pi * 440.0 * t)
        + 0.3 * np.cos(2.0 * math.pi * 1320.0 * t)
        + 0.15 * np.sin(2.0 * math.pi * 2750.0 * t)
    ).astype(np.float32)

    real, imag = stft_1d(signal, n_fft, hop_length)
    reconstructed = istft_1d(real, imag, n_fft, hop_length, ref_len)
    roundtrip_err = float(np.max(np.abs(signal - reconstructed)))

    sample_bins = [0, 1, 16, 64, 256, 512, 1024, 2048, min(3071, real.shape[1] - 1)]
    frame_checks = []
    for frame_idx in range(real.shape[0]):
        frame_checks.append(
            {
                "frame": frame_idx,
                "bins": [
                    {
                        "bin": b,
                        "real": round(float(real[frame_idx, b]), 6),
                        "imag": round(float(imag[frame_idx, b]), 6),
                    }
                    for b in sample_bins
                ],
            }
        )

    return {
        "n_fft": n_fft,
        "hop_length": hop_length,
        "sample_rate": DEFAULT_SAMPLE_RATE,
        "signal_length": ref_len,
        "num_frames": int(real.shape[0]),
        "num_bins": int(real.shape[1]),
        "python_roundtrip_max_error": round(roundtrip_err, 8),
        "signal_head": [round(float(x), 6) for x in signal[:64]],
        "frame_bin_checks": frame_checks,
    }


def write_report(config: dict[str, Any], source_url: str, fp32_mb: float, fp16_mb: float | None) -> None:
    gate = config["quality_gate"]
    selected_mb = config["model_size_bytes"] / (1024 * 1024)
    lines = [
        "# MDX-Net (`Kim_Vocal_2.onnx`) Model Preparation Report",
        "",
        f"- **Source URL:** `{source_url}`",
        f"- **Selected Precision:** `{config['precision']}`",
        f"- **Final Model Size:** `{selected_mb:.2f} MB` (FP32: `{fp32_mb:.2f} MB`"
        + (f", FP16: `{fp16_mb:.2f} MB`)" if fp16_mb is not None else ")"),
        f"- **Model SHA-256:** `{config['sha256']}`",
        f"- **Tensor I/O:** `{config['input_name']}` → `{config['output_name']}`",
        f"- **Dimensions:** `dim_f={config['dim_f']}`, `dim_t={config['dim_t']}`, "
        f"`n_fft={config['n_fft']}`, `hop_length={config['hop_length']}`, "
        f"`sample_rate={config['sample_rate']}`, `compensate={config['compensate']}`",
        "",
        "## Quality & Sanity Gate Results",
        f"- **Gate Status:** `{gate['status']}`",
        f"- **Cosine Similarity (FP32 vs FP16):** `{gate['cosine_similarity']}` (threshold > `{MIN_COSINE_SIMILARITY}`)",
        f"- **Max Abs Error:** `{gate['max_abs_error']}`",
        f"- **Mean Abs Error:** `{gate['mean_abs_error']}`",
        f"- **NaN / Inf Detected:** `{gate['has_nan_or_inf']}`",
        "",
    ]
    REPORT_PATH.write_text("\n".join(lines), encoding="utf-8")
    print("\n".join(lines))


def main() -> int:
    ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="kim_vocal_2_") as tmp_dir_str:
        tmp_dir = Path(tmp_dir_str)
        fp32_path = tmp_dir / "Kim_Vocal_2_fp32.onnx"
        fp16_path = tmp_dir / "Kim_Vocal_2_fp16.onnx"

        source_url = download_model(fp32_path)
        fp32_mb = fp32_path.stat().st_size / (1024 * 1024)

        meta = inspect_onnx(fp32_path)
        fp16_ok = convert_to_fp16(fp32_path, fp16_path)
        fp16_mb = (fp16_path.stat().st_size / (1024 * 1024)) if fp16_ok and fp16_path.exists() else None

        gate_result = run_quality_gate(fp32_path, fp16_path if fp16_ok else None, meta)

        chosen_path = fp16_path if gate_result["selected_precision"] == "FP16" else fp32_path
        final_onnx_path = ASSETS_DIR / "kim_vocal_2.onnx"
        shutil.copy2(chosen_path, final_onnx_path)

        final_size = final_onnx_path.stat().st_size
        final_sha = sha256_file(final_onnx_path)

        config = {
            "model_name": "Kim_Vocal_2",
            "asset_file": "kim_vocal_2.onnx",
            "precision": gate_result["selected_precision"],
            "model_size_bytes": final_size,
            "sha256": final_sha,
            "input_name": meta["input_name"],
            "output_name": meta["output_name"],
            "dim_c": meta["dim_c"],
            "dim_f": meta["dim_f"],
            "dim_t": meta["dim_t"],
            "n_fft": meta["n_fft"],
            "hop_length": meta["hop_length"],
            "sample_rate": meta["sample_rate"],
            "compensate": meta["compensate"],
            "channels": 2,
            "primary_stem": "Vocals",
            "quality_gate": gate_result,
        }

        config_path = ASSETS_DIR / "model_config.json"
        config_path.write_text(json.dumps(config, indent=2), encoding="utf-8")

        stft_ref = generate_stft_reference(meta["n_fft"], meta["hop_length"])
        ref_path = ASSETS_DIR / "test_stft_reference.json"
        ref_path.write_text(json.dumps(stft_ref, indent=2), encoding="utf-8")

        write_report(config, source_url, fp32_mb, fp16_mb)
        print(f"[prepare_model] Saved assets cleanly to {ASSETS_DIR}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
