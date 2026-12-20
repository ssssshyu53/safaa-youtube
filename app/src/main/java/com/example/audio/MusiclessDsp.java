package com.example.audio;

/** Musicless STFT/ISTFT DSP with packed dual-channel real FFT; worker-owned scratch buffers. */
public final class MusiclessDsp {
    public static final int RATE = 44100, FFT = 4096, HOP = 1024, FRAMES = 512, BINS = 1024;
    public static final int WINDOW = FRAMES * HOP, OVERLAP = 2 * HOP, STRIDE = WINDOW - OVERLAP;
    private static final double[] FORWARD = twiddles(false), INVERSE = twiddles(true);
    private static final int[] REVERSED = new int[FFT];

    static {
        for (int i = 0; i < FFT; i++) {
            REVERSED[i] = Integer.reverse(i) >>> (32 - Integer.numberOfTrailingZeros(FFT));
        }
    }

    private final double[] hann = new double[FFT];
    private final double[] re = new double[FFT], im = new double[FFT];
    private final int frames, window;
    private float[] result;
    private float[][] analysis;
    private double[] output, weight;

    public MusiclessDsp() {
        this(FRAMES);
    }

    public MusiclessDsp(int frames) {
        this.frames = frames;
        window = frames * HOP;
        for (int i = 0; i < FFT; i++) {
            hann[i] = .5 - .5 * Math.cos(2 * Math.PI * i / FFT);
        }
    }

    private void allocateSynthesis() {
        double[] weights = new double[window];
        output = new double[window * 2];
        result = new float[window * 2];
        for (int f = 0; f <= frames; f++) {
            for (int i = 0; i < FFT; i++) {
                int at = f * HOP - FFT / 2 + i;
                if (at >= 0 && at < window) {
                    weights[at] += hann[i] * hann[i];
                }
            }
        }
        weight = weights;
    }

    public float[][] analyze(float[] audio) {
        if (analysis == null) {
            analysis = new float[][] {new float[4 * (frames + 1) * BINS], new float[2 * frames * BINS]};
        }
        float[] spec = analysis[0], magnitude = analysis[1];
        double sum = 0;
        for (float sample : audio) {
            sum += sample * sample;
        }
        double gain = Math.max(1 / Math.pow(10, 1.5), Math.min(Math.pow(10, 1.5),
                Math.pow(10, -1.2) / (Math.sqrt(sum / audio.length) + 1e-9)));
        int rightSpec = (frames + 1) * BINS * 2, rightMag = frames * BINS;
        for (int f = 0; f <= frames; f++) {
            for (int i = 0; i < FFT; i++) {
                int at = f * HOP - FFT / 2 + i;
                at = at < 0 ? -at : at >= window ? 2 * (window - 1) - at : at;
                re[i] = audio[at * 2] * hann[i];
                im[i] = audio[at * 2 + 1] * hann[i];
            }
            fft(false);
            for (int k = 0; k < BINS; k++) {
                // Z = L + iR; conjugating Z[-k] gives L - iR for real channels.
                int mirror = (FFT - k) & (FFT - 1);
                double lr = (re[k] + re[mirror]) * .5, li = (im[k] - im[mirror]) * .5;
                double rr = (im[k] + im[mirror]) * .5, ri = (re[mirror] - re[k]) * .5;
                int bin = f * BINS + k, at = bin * 2;
                spec[at] = (float) lr;
                spec[at + 1] = (float) li;
                spec[at + rightSpec] = (float) rr;
                spec[at + rightSpec + 1] = (float) ri;
                if (f < frames) {
                    magnitude[bin] = (float) (Math.sqrt(lr * lr + li * li) * gain);
                    magnitude[bin + rightMag] = (float) (Math.sqrt(rr * rr + ri * ri) * gain);
                }
            }
        }
        return analysis;
    }

    public float[] synthesize(float[] spec, float[] mask) {
        if (weight == null) {
            allocateSynthesis();
        }
        java.util.Arrays.fill(output, 0);
        int rightSpec = (frames + 1) * BINS * 2, rightMask = frames * BINS;
        for (int f = 0; f <= frames; f++) {
            java.util.Arrays.fill(re, BINS, FFT - BINS + 1, 0);
            java.util.Arrays.fill(im, BINS, FFT - BINS + 1, 0);
            int specStart = f * BINS * 2, maskStart = Math.min(f, frames - 1) * BINS;
            re[0] = spec[specStart] * mask[maskStart];
            im[0] = spec[specStart + rightSpec] * mask[maskStart + rightMask];
            for (int k = 1; k < BINS; k++) {
                int at = specStart + k * 2;
                float ml = mask[maskStart + k], mr = mask[maskStart + k + rightMask];
                double lr = spec[at] * ml, li = spec[at + 1] * ml;
                double rr = spec[at + rightSpec] * mr, ri = spec[at + rightSpec + 1] * mr;
                re[k] = lr - ri;
                im[k] = li + rr;
                re[FFT - k] = lr + ri;
                im[FFT - k] = rr - li;
            }
            fft(true);
            for (int i = 0; i < FFT; i++) {
                int at = f * HOP - FFT / 2 + i;
                if (at < 0 || at >= window) {
                    continue;
                }
                output[at * 2] += re[i] / FFT * hann[i];
                output[at * 2 + 1] += im[i] / FFT * hann[i];
            }
        }
        for (int i = 0; i < window; i++) {
            for (int c = 0; c < 2; c++) {
                result[i * 2 + c] = (float) (output[i * 2 + c] / (weight[i] > 1e-11 ? weight[i] : 1));
            }
        }
        return result;
    }

    private static double[] twiddles(boolean inverse) {
        double[] table = new double[2 * FFT];
        for (int size = 2; size <= FFT; size <<= 1) {
            double angle = (inverse ? 2 : -2) * Math.PI / size;
            double wr = Math.cos(angle), wi = Math.sin(angle);
            double cr = 1, ci = 0;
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

    private void fft(boolean inverse) {
        for (int i = 1; i < FFT; i++) {
            int j = REVERSED[i];
            if (i < j) {
                double t = re[i];
                re[i] = re[j];
                re[j] = t;
                t = im[i];
                im[i] = im[j];
                im[j] = t;
            }
        }
        double[] table = inverse ? INVERSE : FORWARD;
        for (int size = 2; size <= FFT; size <<= 1) {
            for (int start = 0; start < FFT; start += size) {
                for (int j = 0; j < size / 2; j++) {
                    double cr = table[size + 2 * j], ci = table[size + 2 * j + 1];
                    int a = start + j, b = a + size / 2;
                    double tr = re[b] * cr - im[b] * ci, ti = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                }
            }
        }
    }
}
