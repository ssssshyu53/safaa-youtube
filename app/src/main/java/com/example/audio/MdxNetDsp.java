package com.example.audio;

import java.util.Arrays;

/**
 * Pure-Java exact DSP engine for UVR MDX-Net ({@code UVR_MDXNET_1_9703.onnx}):
 * <ul>
 *   <li>44.1 kHz stereo PCM</li>
 *   <li>{@code n_fft = 6144}, {@code hop_length = 1024}, {@code dim_f = 2048}, {@code dim_t = 256}</li>
 *   <li>Mixed-radix {@code 6144 = 3 * 2048} Cooley-Tukey complex FFT/IFFT packing stereo channels
 *       {@code Z = L + iR} so each frame requires only a single 6144-FFT.</li>
 * </ul>
 */
public final class MdxNetDsp {
    public static final int RATE = 44100;
    public static final int FFT = 6144;
    public static final int RADIX2_N = 2048;
    public static final int HOP = 1024;
    public static final int DIM_F = 2048;
    public static final int DIM_T = 256;
    public static final int TRIM = FFT / 2; // 3072
    public static final int CHUNK_FRAMES = (DIM_T - 1) * HOP; // 261120 samples (~5.92s)
    public static final int OVERLAP = 8 * HOP; // 8192 samples overlap between windows
    public static final int CROSSFADE = 4096; // Smooth Hann crossfade inside overlap
    public static final int STRIDE = CHUNK_FRAMES - OVERLAP;
    public static final float COMPENSATE = 1.03f;

    private static final double SQRT3_HALF = Math.sqrt(3.0) * 0.5;
    private static final double[] HANN = new double[FFT];
    private static final double[] TWIDDLE_2048_FWD = buildRadix2Twiddles(RADIX2_N, false);
    private static final double[] TWIDDLE_2048_INV = buildRadix2Twiddles(RADIX2_N, true);
    private static final int[] BIT_REV_2048 = buildBitReversed(RADIX2_N);
    private static final double[] TWIDDLE_3X_COS_N1 = new double[RADIX2_N];
    private static final double[] TWIDDLE_3X_SIN_N1 = new double[RADIX2_N];
    private static final double[] TWIDDLE_3X_COS_N2 = new double[RADIX2_N];
    private static final double[] TWIDDLE_3X_SIN_N2 = new double[RADIX2_N];

    static {
        for (int i = 0; i < FFT; i++) {
            HANN[i] = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / FFT);
        }
        for (int k2 = 0; k2 < RADIX2_N; k2++) {
            double a1 = 2.0 * Math.PI * k2 / FFT;
            double a2 = 4.0 * Math.PI * k2 / FFT;
            TWIDDLE_3X_COS_N1[k2] = Math.cos(a1);
            TWIDDLE_3X_SIN_N1[k2] = Math.sin(a1);
            TWIDDLE_3X_COS_N2[k2] = Math.cos(a2);
            TWIDDLE_3X_SIN_N2[k2] = Math.sin(a2);
        }
    }

    private final double[] re = new double[FFT];
    private final double[] im = new double[FFT];
    private final double[] subRe = new double[RADIX2_N * 3];
    private final double[] subIm = new double[RADIX2_N * 3];
    private final double[] synOut = new double[CHUNK_FRAMES * 2];
    private final double[] synWeight = precomputeSynthWeights();
    private final float[] tensorBuf = new float[4 * DIM_F * DIM_T];
    private final float[] audioOut = new float[CHUNK_FRAMES * 2];

    /**
     * Converts a chunk of {@code CHUNK_FRAMES} interleaved stereo float samples into the ONNX
     * input tensor {@code [1, 4, 2048, 256]}:
     * plane 0 = Left real, plane 1 = Left imag, plane 2 = Right real, plane 3 = Right imag.
     */
    public float[] stftToTensor(float[] stereoInterleaved) {
        int availableFrames = Math.min(CHUNK_FRAMES, stereoInterleaved.length / 2);
        int p0 = 0;
        int p1 = DIM_F * DIM_T;
        int p2 = 2 * DIM_F * DIM_T;
        int p3 = 3 * DIM_F * DIM_T;

        for (int t = 0; t < DIM_T; t++) {
            int center = t * HOP;
            for (int i = 0; i < FFT; i++) {
                int idx = reflectIndex(center - TRIM + i, availableFrames);
                double w = HANN[i];
                re[i] = stereoInterleaved[idx * 2] * w;
                im[i] = stereoInterleaved[idx * 2 + 1] * w;
            }
            fft6144Internal(re, im, subRe, subIm, false);

            for (int f = 0; f < DIM_F; f++) {
                int mirror = (FFT - f) % FFT;
                double lr = (re[f] + re[mirror]) * 0.5;
                double li = (im[f] - im[mirror]) * 0.5;
                double rr = (im[f] + im[mirror]) * 0.5;
                double ri = (re[mirror] - re[f]) * 0.5;
                int offset = f * DIM_T + t;
                tensorBuf[p0 + offset] = (float) lr;
                tensorBuf[p1 + offset] = (float) li;
                tensorBuf[p2 + offset] = (float) rr;
                tensorBuf[p3 + offset] = (float) ri;
            }
        }
        return tensorBuf;
    }

    /**
     * Reconstructs interleaved stereo float samples from the MDX-Net ONNX output tensor
     * {@code [1, 4, 2048, 256]} using overlap-add inverse STFT with squared-Hann normalization.
     */
    public float[] tensorToStereo(float[] specTensor, float compensate) {
        Arrays.fill(synOut, 0.0);
        int p0 = 0;
        int p1 = DIM_F * DIM_T;
        int p2 = 2 * DIM_F * DIM_T;
        int p3 = 3 * DIM_F * DIM_T;

        for (int t = 0; t < DIM_T; t++) {
            Arrays.fill(re, 0.0);
            Arrays.fill(im, 0.0);

            int baseOffset = t;
            // f = 0 (DC bin, real for both channels)
            double lDc = specTensor[p0 + baseOffset];
            double rDc = specTensor[p2 + baseOffset];
            re[0] = lDc;
            im[0] = rDc;

            for (int f = 1; f < DIM_F; f++) {
                int offset = f * DIM_T + t;
                double lr = specTensor[p0 + offset];
                double li = specTensor[p1 + offset];
                double rr = specTensor[p2 + offset];
                double ri = specTensor[p3 + offset];
                re[f] = lr - ri;
                im[f] = li + rr;
                re[FFT - f] = lr + ri;
                im[FFT - f] = rr - li;
            }

            fft6144Internal(re, im, subRe, subIm, true);

            int center = t * HOP;
            for (int i = 0; i < FFT; i++) {
                int at = center - TRIM + i;
                if (at >= 0 && at < CHUNK_FRAMES) {
                    double w = HANN[i];
                    synOut[at * 2] += re[i] * w;
                    synOut[at * 2 + 1] += im[i] * w;
                }
            }
        }

        double gain = compensate;
        for (int i = 0; i < CHUNK_FRAMES; i++) {
            double norm = synWeight[i] > 1e-10 ? (gain / synWeight[i]) : gain;
            audioOut[i * 2] = (float) (synOut[i * 2] * norm);
            audioOut[i * 2 + 1] = (float) (synOut[i * 2 + 1] * norm);
        }
        return audioOut;
    }

    /** Standalone exact mixed-radix 6144-point complex FFT (inverse scales by 1/6144). */
    public static void fft6144(double[] re, double[] im, boolean inverse) {
        if (re.length < FFT || im.length < FFT) {
            throw new IllegalArgumentException("Arrays must have length >= 6144");
        }
        double[] subR = new double[RADIX2_N * 3];
        double[] subI = new double[RADIX2_N * 3];
        fft6144Internal(re, im, subR, subI, inverse);
    }

    private static void fft6144Internal(
            double[] re,
            double[] im,
            double[] subRe,
            double[] subIm,
            boolean inverse) {
        final double sign = inverse ? 1.0 : -1.0;

        // 1. Decompose 6144 into three 2048-point subsequences: x[3*n2 + n1]
        for (int n1 = 0; n1 < 3; n1++) {
            int base = n1 * RADIX2_N;
            for (int n2 = 0; n2 < RADIX2_N; n2++) {
                int src = 3 * n2 + n1;
                subRe[base + n2] = re[src];
                subIm[base + n2] = im[src];
            }
            fft2048(subRe, subIm, base, inverse);
        }

        // 2. Apply W_6144^(sign * n1 * k2) twiddles and 3-point butterflies for k = k2 + 2048*k1
        for (int k2 = 0; k2 < RADIX2_N; k2++) {
            double aRe = subRe[k2];
            double aIm = subIm[k2];

            double bRawRe = subRe[RADIX2_N + k2];
            double bRawIm = subIm[RADIX2_N + k2];
            double c1 = TWIDDLE_3X_COS_N1[k2];
            double s1 = sign * TWIDDLE_3X_SIN_N1[k2];
            double bRe = bRawRe * c1 - bRawIm * s1;
            double bIm = bRawRe * s1 + bRawIm * c1;

            double cRawRe = subRe[2 * RADIX2_N + k2];
            double cRawIm = subIm[2 * RADIX2_N + k2];
            double c2 = TWIDDLE_3X_COS_N2[k2];
            double s2 = sign * TWIDDLE_3X_SIN_N2[k2];
            double cRe = cRawRe * c2 - cRawIm * s2;
            double cIm = cRawRe * s2 + cRawIm * c2;

            double sumRe = bRe + cRe;
            double sumIm = bIm + cIm;
            double diffRe = bRe - cRe;
            double diffIm = bIm - cIm;

            re[k2] = aRe + sumRe;
            im[k2] = aIm + sumIm;

            double halfRe = aRe - 0.5 * sumRe;
            double halfIm = aIm - 0.5 * sumIm;
            double rotRe = sign * SQRT3_HALF * diffIm;
            double rotIm = sign * SQRT3_HALF * diffRe;

            re[k2 + RADIX2_N] = halfRe - rotRe;
            im[k2 + RADIX2_N] = halfIm + rotIm;
            re[k2 + 2 * RADIX2_N] = halfRe + rotRe;
            im[k2 + 2 * RADIX2_N] = halfIm - rotIm;
        }

        if (inverse) {
            double invN = 1.0 / FFT;
            for (int i = 0; i < FFT; i++) {
                re[i] *= invN;
                im[i] *= invN;
            }
        }
    }

    private static void fft2048(double[] re, double[] im, int offset, boolean inverse) {
        for (int i = 0; i < RADIX2_N; i++) {
            int j = BIT_REV_2048[i];
            if (i < j) {
                double tr = re[offset + i];
                double ti = im[offset + i];
                re[offset + i] = re[offset + j];
                im[offset + i] = im[offset + j];
                re[offset + j] = tr;
                im[offset + j] = ti;
            }
        }
        double[] table = inverse ? TWIDDLE_2048_INV : TWIDDLE_2048_FWD;
        for (int size = 2; size <= RADIX2_N; size <<= 1) {
            int half = size >>> 1;
            int tableOffset = size;
            for (int start = 0; start < RADIX2_N; start += size) {
                for (int i = 0; i < half; i++) {
                    double wr = table[tableOffset + i * 2];
                    double wi = table[tableOffset + i * 2 + 1];
                    int even = offset + start + i;
                    int odd = even + half;
                    double or = re[odd];
                    double oi = im[odd];
                    double tr = wr * or - wi * oi;
                    double ti = wr * oi + wi * or;
                    re[odd] = re[even] - tr;
                    im[odd] = im[even] - ti;
                    re[even] += tr;
                    im[even] += ti;
                }
            }
        }
    }

    private static int reflectIndex(int idx, int length) {
        if (length <= 1) return 0;
        int cur = idx;
        while (cur < 0 || cur >= length) {
            if (cur < 0) cur = -cur;
            if (cur >= length) cur = 2 * (length - 1) - cur;
        }
        return cur;
    }

    private static double[] precomputeSynthWeights() {
        double[] w = new double[CHUNK_FRAMES];
        for (int t = 0; t < DIM_T; t++) {
            int center = t * HOP;
            for (int i = 0; i < FFT; i++) {
                int at = center - TRIM + i;
                if (at >= 0 && at < CHUNK_FRAMES) {
                    w[at] += HANN[i] * HANN[i];
                }
            }
        }
        return w;
    }

    private static int[] buildBitReversed(int n) {
        int[] rev = new int[n];
        int shift = 32 - Integer.numberOfTrailingZeros(n);
        for (int i = 0; i < n; i++) {
            rev[i] = Integer.reverse(i) >>> shift;
        }
        return rev;
    }

    private static double[] buildRadix2Twiddles(int n, boolean inverse) {
        double[] table = new double[2 * n];
        for (int size = 2; size <= n; size <<= 1) {
            double angle = (inverse ? 2.0 : -2.0) * Math.PI / size;
            double wr = Math.cos(angle);
            double wi = Math.sin(angle);
            double cr = 1.0;
            double ci = 0.0;
            for (int i = size; i < 2 * size; i += 2) {
                table[i] = cr;
                table[i + 1] = ci;
                double next = cr * wr - ci * wi;
                ci = cr * wi + ci * wr;
                cr = next;
            }
        }
        return table;
    }
}
