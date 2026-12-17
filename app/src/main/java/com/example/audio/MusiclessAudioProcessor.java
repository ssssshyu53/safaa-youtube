package com.example.audio;

import android.content.Context;
import android.util.Log;
import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import com.example.vision.modesty.SafaaModelStores;
import com.example.vision.modesty.VerifiedModelStore;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Real-time, bounded, sample-aligned on-device vocal isolation processor (UVR MDX-Net 9703 + Spleeter). */
@UnstableApi
public final class MusiclessAudioProcessor extends BaseAudioProcessor {
    private static final String TAG = "Musicless";
    static final int FIRST_FRAMES = 64, FIRST_WINDOW = FIRST_FRAMES * MusiclessDsp.HOP;
    static final int FIRST_STRIDE = FIRST_WINDOW - MusiclessDsp.OVERLAP;
    static final int MAX_INPUT_FRAMES = Math.max(MusiclessDsp.WINDOW, MdxNetDsp.CHUNK_FRAMES);
    private static final AtomicInteger IDS = new AtomicInteger();

    private final int id = IDS.incrementAndGet();
    private long windowNumber;
    private final Context context;
    private final boolean export;
    private final AtomicInteger generation = new AtomicInteger();
    private AtomicInteger outstanding = new AtomicInteger();
    private final ArrayDeque<float[]> ready = new ArrayDeque<>();
    private float[] input = new float[MAX_INPUT_FRAMES * 2];
    private int filled, window = FIRST_WINDOW;
    private boolean activeUseMdx;
    private int activeOverlap = MusiclessDsp.OVERLAP;
    private long sourceFrame, receivedFrames, submittedFrames, emittedFrames;
    private double nextSample;
    private float previousLeft, previousRight;
    private float dcPrevInL, dcPrevInR, dcPrevOutL, dcPrevOutR;
    private volatile boolean failed;
    private volatile MusiclessSeparationException failure;
    private boolean draining;
    private Executor executor;
    private Worker worker;
    private boolean acquired;
    private volatile boolean waitingForDownload;
    volatile boolean passThrough;
    volatile long inputReadyNs, queueMs, waitModelMs, inferMs;

    void beginHold() {
        inputReadyNs = 0;
        queueMs = waitModelMs = inferMs = 0;
    }

    public MusiclessAudioProcessor(Context context) {
        this(context, false);
    }

    public MusiclessAudioProcessor(Context context, boolean export) {
        this.context = context.getApplicationContext();
        this.export = export;
    }

    MusiclessAudioProcessor(Worker worker, Executor executor) {
        this.context = null;
        this.export = false;
        this.worker = worker;
        this.executor = executor;
    }

    @Override
    protected AudioFormat onConfigure(AudioFormat format) throws UnhandledAudioFormatException {
        if (format.encoding != C.ENCODING_PCM_16BIT
                || format.channelCount < 1
                || format.channelCount > 2
                || format.sampleRate <= 0) {
            throw new UnhandledAudioFormatException(format);
        }
        return passThrough ? format : new AudioFormat(MusiclessDsp.RATE, 2, C.ENCODING_PCM_16BIT);
    }

    @Override
    public void queueInput(ByteBuffer buffer) {
        checkFailure();
        if (passThrough) {
            replaceOutputBuffer(buffer.remaining()).put(buffer).flip();
            return;
        }
        if (export && MusiclessModelHolder.get().hasPlaybackWork()) {
            return;
        }
        if (waitingForDownload
                && emittedFrames == receivedFrames
                && context != null
                && activeStore().getStatus() == VerifiedModelStore.Status.READY) {
            waitingForDownload = failed = false;
            submittedFrames = receivedFrames;
            generation.incrementAndGet();
            filled = 0;
            activeUseMdx = shouldUseMdxEngine();
            activeOverlap = activeUseMdx ? MdxNetDsp.OVERLAP : MusiclessDsp.OVERLAP;
            window = activeUseMdx ? MdxNetDsp.CHUNK_FRAMES : FIRST_WINDOW;
            java.util.Arrays.fill(input, 0);
        }
        double step = inputAudioFormat.sampleRate / (double) MusiclessDsp.RATE;
        while (buffer.remaining() >= inputAudioFormat.bytesPerFrame) {
            if (!failed && outstanding.get() >= (export ? 2 : 3)) {
                return;
            }
            float left = buffer.getShort() / 32768f;
            float right = inputAudioFormat.channelCount == 2 ? buffer.getShort() / 32768f : left;
            while (nextSample <= sourceFrame) {
                if (!failed) {
                    double fraction = sourceFrame == 0 ? 1 : nextSample - (sourceFrame - 1);
                    input[filled * 2] = (float) (previousLeft + fraction * (left - previousLeft));
                    input[filled * 2 + 1] = (float) (previousRight + fraction * (right - previousRight));
                    if (++filled == window) {
                        submitWindow(window - activeOverlap);
                    }
                }
                receivedFrames++;
                nextSample += step;
            }
            previousLeft = left;
            previousRight = right;
            sourceFrame++;
        }
    }

    private void submitWindow(int outputFrames) {
        if (inputReadyNs == 0) {
            inputReadyNs = System.nanoTime();
        }
        int curOverlap = activeOverlap;
        int targetCapacity = activeUseMdx ? MdxNetDsp.CHUNK_FRAMES : MusiclessDsp.WINDOW;
        float[] block = window == input.length / 2
                ? input
                : java.util.Arrays.copyOf(input, window * 2);
        input = new float[MAX_INPUT_FRAMES * 2];
        int copyOverlap = Math.min(curOverlap, block.length / 2);
        if (copyOverlap > 0) {
            System.arraycopy(block, block.length - copyOverlap * 2, input, 0, copyOverlap * 2);
        }
        window = activeUseMdx ? MdxNetDsp.CHUNK_FRAMES : Math.min(window * 2, targetCapacity);
        filled = copyOverlap;
        submittedFrames += outputFrames;
        int token = generation.get();
        int frames = block.length / (2 * MusiclessDsp.HOP);
        AtomicInteger count = outstanding;
        count.incrementAndGet();
        Worker target = worker;
        long submittedNs = System.nanoTime();
        long number = ++windowNumber;
        long endFrame = submittedFrames;
        BooleanSupplier current = () -> generation.get() == token && !failed;
        Callable<float[]> process;
        try {
            process = target.prepare(block, current);
        } catch (Exception | OutOfMemoryError | LinkageError error) {
            count.decrementAndGet();
            fail(error);
            return;
        }
        Runnable task = () -> {
            boolean published = false;
            try {
                long queuedMs = (System.nanoTime() - submittedNs) / 1000000;
                float[] output = process.call();
                if (output == null || !current.getAsBoolean()) {
                    return;
                }
                float[] vocals = target.separate(output, token, outputFrames, curOverlap);
                queueMs = queuedMs;
                inferMs = target.pipelineMs;
                if (context != null) {
                    Log.i(TAG, "Window pipeline ms=" + target.pipelineMs + " processor=" + id
                            + " engine=" + (activeUseMdx ? "mdx" : "spleeter")
                            + " generation=" + token + " window=" + number
                            + " frames=" + frames
                            + " outputStartFrame=" + (endFrame - outputFrames) + " outputFrames=" + outputFrames
                            + " queueMs=" + queuedMs + " waitModelMs=" + target.modelMs + target.timings);
                }
                synchronized (ready) {
                    if (generation.get() == token && !failed) {
                        ready.add(vocals);
                        published = true;
                    }
                }
            } catch (Exception | OutOfMemoryError | LinkageError error) {
                synchronized (ready) {
                    if (generation.get() == token) {
                        fail(error);
                    }
                }
            } finally {
                if (!published) {
                    count.decrementAndGet();
                }
            }
        };
        if (context == null) {
            executor.execute(task);
        } else {
            MusiclessModelHolder.get().execute(task, export);
        }
    }

    private VerifiedModelStore activeStore() {
        return (activeUseMdx ? SafaaModelStores.mdxNet(context) : SafaaModelStores.musicless(context));
    }

    private boolean shouldUseMdxEngine() {
        if (context == null) return false;
        if (!MusiclessModelHolder.preferMdxNet) return false;
        if (export) return true;
        if (SafaaModelStores.mdxNet(context).isReady()) return true;
        return !SafaaModelStores.musicless(context).isReady();
    }

    private void fail(Throwable error) {
        synchronized (ready) {
            failed = true;
            waitingForDownload = !export
                    && context != null
                    && activeStore().getStatus() != VerifiedModelStore.Status.READY;
            if (!waitingForDownload) {
                failure = new MusiclessSeparationException(error);
            }
            outstanding.addAndGet(-ready.size());
            ready.clear();
        }
        if (context != null) {
            Log.e(TAG, waitingForDownload
                    ? "Waiting for voice models; output remains silent"
                    : "Couldn't remove the music; stopping playback", error);
        }
    }

    @Override
    protected void onQueueEndOfStream() {
        draining = true;
    }

    @Override
    public ByteBuffer getOutput() {
        checkFailure();
        ByteBuffer output = super.getOutput();
        if (output.hasRemaining()) {
            return output;
        }
        if (draining && !failed && !passThrough && receivedFrames > submittedFrames
                && outstanding.get() < (export ? 2 : 3)
                && (!export || !MusiclessModelHolder.get().hasPlaybackWork())) {
            submitWindow((int) (receivedFrames - submittedFrames));
        }
        synchronized (ready) {
            float[] vocals = failed ? null : ready.poll();
            int frames = failed ? (int) Math.min(4096, receivedFrames - emittedFrames)
                    : vocals == null ? 0 : vocals.length / 2;
            if (frames == 0) {
                return output;
            }
            ByteBuffer pcm = replaceOutputBuffer(frames * 4);
            for (int i = 0; i < frames * 2; i += 2) {
                if (failed) {
                    pcm.putShort((short) 0);
                    pcm.putShort((short) 0);
                } else {
                    float inL = vocals[i];
                    float inR = vocals[i + 1];
                    float outL = inL - dcPrevInL + 0.995f * dcPrevOutL;
                    float outR = inR - dcPrevInR + 0.995f * dcPrevOutR;
                    dcPrevInL = inL;
                    dcPrevOutL = outL;
                    dcPrevInR = inR;
                    dcPrevOutR = outR;
                    pcm.putShort((short) (Math.max(-1f, Math.min(1f, outL)) * 32767f));
                    pcm.putShort((short) (Math.max(-1f, Math.min(1f, outR)) * 32767f));
                }
            }
            if (!failed) {
                outstanding.decrementAndGet();
            }
            emittedFrames += frames;
            pcm.flip();
        }
        return super.getOutput();
    }

    boolean hasPendingData() {
        return receivedFrames > emittedFrames;
    }

    long readyFrames() {
        synchronized (ready) {
            long frames = 0;
            for (float[] vocals : ready) {
                frames += vocals.length / 2;
            }
            return frames;
        }
    }

    void checkFailure() {
        MusiclessSeparationException error = failure;
        if (error != null) {
            throw error;
        }
    }

    @Override
    public boolean isEnded() {
        return super.isEnded() && emittedFrames == receivedFrames;
    }

    @Override
    protected void onFlush(StreamMetadata metadata) {
        synchronized (ready) {
            generation.incrementAndGet();
            outstanding.addAndGet(-ready.size());
            ready.clear();
        }
        filled = 0;
        activeUseMdx = shouldUseMdxEngine();
        activeOverlap = activeUseMdx ? MdxNetDsp.OVERLAP : MusiclessDsp.OVERLAP;
        window = activeUseMdx ? MdxNetDsp.CHUNK_FRAMES : FIRST_WINDOW;
        sourceFrame = receivedFrames = submittedFrames = emittedFrames = 0;
        nextSample = 0;
        previousLeft = previousRight = 0;
        dcPrevInL = dcPrevInR = dcPrevOutL = dcPrevOutR = 0;
        failed = waitingForDownload = false;
        failure = null;
        draining = false;
        java.util.Arrays.fill(input, 0);
        if (passThrough) {
            return;
        }
        if (executor == null || (worker instanceof MdxWorker) != activeUseMdx) {
            if (worker != null) {
                worker.close();
            }
            worker = activeUseMdx ? new MdxWorker() : new OrtWorker();
            executor = MusiclessModelHolder.get().executor;
        }
        if (context != null && !acquired) {
            MusiclessModelHolder.get().acquire();
            acquired = true;
            Log.i(TAG, "Processor acquire processor=" + id + " users=" + MusiclessModelHolder.get().userCount());
        }
    }

    @Override
    protected void onReset() {
        synchronized (ready) {
            generation.incrementAndGet();
            outstanding.addAndGet(-ready.size());
            ready.clear();
            outstanding = new AtomicInteger();
        }
        if (executor != null) {
            Worker old = worker;
            if (old != null) {
                executor.execute(old::close);
            }
            if (context == null && executor instanceof ExecutorService) {
                ((ExecutorService) executor).shutdown();
            }
            executor = null;
            worker = null;
        }
        if (acquired) {
            MusiclessModelHolder.get().release();
            acquired = false;
            Log.i(TAG, "Processor release processor=" + id + " users=" + MusiclessModelHolder.get().userCount());
        }
    }

    abstract static class Worker {
        String timings = "";
        long modelMs, pipelineMs;
        private float[] tail;
        private int lastGeneration = -1;

        float[] infer(float[] block) throws Exception {
            throw new UnsupportedOperationException();
        }

        Callable<float[]> prepare(float[] block, BooleanSupplier current) {
            return () -> current.getAsBoolean() ? infer(block) : null;
        }

        final float[] separate(float[] output, int token, int outputFrames, int overlap) {
            if (lastGeneration != token) {
                tail = null;
                lastGeneration = token;
            }
            if (tail != null && tail.length >= overlap * 2 && output.length >= overlap * 2) {
                if (overlap == MdxNetDsp.OVERLAP) {
                    int edgeTrim = (overlap - MdxNetDsp.CROSSFADE) / 2;
                    for (int i = 0; i < overlap; i++) {
                        float fade = i < edgeTrim
                                ? 0f
                                : i >= edgeTrim + MdxNetDsp.CROSSFADE
                                ? 1f
                                : (float) (0.5 - 0.5 * Math.cos(Math.PI * (i - edgeTrim + 0.5) / MdxNetDsp.CROSSFADE));
                        float keepTail = 1f - fade;
                        for (int c = 0; c < 2; c++) {
                            int at = i * 2 + c;
                            output[at] = tail[at] * keepTail + output[at] * fade;
                        }
                    }
                } else {
                    for (int i = 0; i < overlap; i++) {
                        float rise = (i + .5f) / overlap;
                        for (int c = 0; c < 2; c++) {
                            int at = i * 2 + c;
                            output[at] = tail[at] + output[at] * rise;
                        }
                    }
                }
            }
            if (overlap > 0 && output.length >= overlap * 2) {
                tail = java.util.Arrays.copyOfRange(output, output.length - overlap * 2, output.length);
                if (overlap != MdxNetDsp.OVERLAP) {
                    for (int i = 0; i < overlap; i++) {
                        float fall = 1 - (i + .5f) / overlap;
                        for (int c = 0; c < 2; c++) {
                            tail[i * 2 + c] *= fall;
                        }
                    }
                }
            } else {
                tail = null;
            }
            return java.util.Arrays.copyOf(output, Math.min(output.length, outputFrames * 2));
        }

        void close() { }
    }

    abstract static class DspWorker extends Worker {
        private final ExecutorService analyzer;
        private final MusiclessDsp[] fullAnalysis = new MusiclessDsp[2];
        private int nextSlot;
        private MusiclessDsp fullSynthesis;
        private float[] mask;
        private long vocalsNs, accompanimentNs, maskNs;

        DspWorker(ExecutorService analyzer) {
            this.analyzer = analyzer;
        }

        private static final class Analysis {
            final float[][] data;
            final long ns;

            Analysis(float[][] data, long ns) {
                this.data = data;
                this.ns = ns;
            }
        }

        @Override
        Callable<float[]> prepare(float[] block, BooleanSupplier current) {
            int slot = nextSlot;
            int frames = block.length / (2 * MusiclessDsp.HOP);
            FutureTask<Analysis> analysis = new FutureTask<>(() -> {
                if (!current.getAsBoolean()) {
                    return null;
                }
                long start = System.nanoTime();
                MusiclessDsp dsp = frames == MusiclessDsp.FRAMES ? fullAnalysis[slot] : null;
                if (dsp == null) {
                    dsp = new MusiclessDsp(frames);
                    if (frames == MusiclessDsp.FRAMES) {
                        fullAnalysis[slot] = dsp;
                    }
                }
                float[][] data = dsp.analyze(block);
                return new Analysis(data, System.nanoTime() - start);
            });
            Callable<float[]> process = () -> {
                long start = System.nanoTime();
                long cpuStart = android.os.Debug.threadCpuTimeNanos();
                if (analyzer == null) {
                    analysis.run();
                }
                Analysis result = analysis.get();
                if (result == null || !current.getAsBoolean()) {
                    return null;
                }
                long analyzeWait = System.nanoTime() - start;
                if (mask == null || mask.length != result.data[1].length) {
                    mask = new float[result.data[1].length];
                }
                vocalsNs = accompanimentNs = maskNs = 0;
                long modelNs = predict(result.data[1], mask, frames);
                if (!current.getAsBoolean()) {
                    return null;
                }
                long synthesizeStart = System.nanoTime();
                MusiclessDsp dsp = frames == MusiclessDsp.FRAMES ? fullSynthesis : null;
                if (dsp == null) {
                    dsp = new MusiclessDsp(frames);
                    if (frames == MusiclessDsp.FRAMES) {
                        fullSynthesis = dsp;
                    }
                }
                float[] output = dsp.synthesize(result.data[0], mask);
                long end = System.nanoTime();
                long elapsed = end - start - modelNs;
                pipelineMs = elapsed / 1000000;
                timings = " analyzeMs=" + result.ns / 1000000 + " analyzeWaitMs=" + analyzeWait / 1000000
                        + " vocalsMs=" + vocalsNs / 1000000 + " accompanimentMs=" + accompanimentNs / 1000000
                        + " maskMs=" + maskNs / 1000000 + " synthesizeMs=" + (end - synthesizeStart) / 1000000
                        + " otherMs=" + (elapsed - analyzeWait - vocalsNs - accompanimentNs
                                - maskNs - (end - synthesizeStart)) / 1000000
                        + " cpuMs=" + (android.os.Debug.threadCpuTimeNanos() - cpuStart) / 1000000;
                return output;
            };
            if (analyzer != null) {
                analyzer.execute(analysis);
                nextSlot ^= 1;
            }
            return process;
        }

        abstract long predict(float[] magnitude, float[] mask, int frames) throws Exception;

        final void modelTimings(long vocals, long accompaniment, long mask) {
            vocalsNs = vocals;
            accompanimentNs = accompaniment;
            maskNs = mask;
        }

        @Override
        void close() {
            if (analyzer != null) {
                analyzer.shutdown();
            }
        }
    }

    private final class OrtWorker extends DspWorker {
        OrtWorker() {
            super(Runtime.getRuntime().availableProcessors() <= 1
                    ? null
                    : Executors.newSingleThreadExecutor(r -> new Thread(r, "Musicless-DSP")));
        }

        @Override
        long predict(float[] magnitude, float[] mask, int frames) throws Exception {
            MusiclessModelHolder holder = MusiclessModelHolder.get();
            long wait = System.nanoTime();
            holder.load(SafaaModelStores.musicless(context));
            long loadNs = System.nanoTime() - wait;
            waitModelMs = modelMs = loadNs / 1000000;
            OrtSession vocals = holder.vocals, accompaniment = holder.accompaniment;
            long vocalsNs, accompanimentNs, maskNs;
            try (OnnxTensor tensor = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(),
                    FloatBuffer.wrap(magnitude), new long[] {2, 1, frames, MusiclessDsp.BINS})) {
                long runStart = System.nanoTime();
                try (OrtSession.Result result = vocals.run(
                        Collections.singletonMap(vocals.getInputNames().iterator().next(), tensor))) {
                    vocalsNs = System.nanoTime() - runStart;
                    ((OnnxTensor) result.get(0)).getFloatBuffer().get(mask);
                }
                runStart = System.nanoTime();
                try (OrtSession.Result result = accompaniment.run(
                        Collections.singletonMap(accompaniment.getInputNames().iterator().next(), tensor))) {
                    accompanimentNs = System.nanoTime() - runStart;
                    long maskStart = System.nanoTime();
                    FloatBuffer music = ((OnnxTensor) result.get(0)).getFloatBuffer();
                    float exponent = MusiclessModelHolder.suppressionExponent;
                    for (int i = 0; i < mask.length; i++) {
                        mask[i] = computeSeparationMask(mask[i], music.get(), exponent);
                    }
                    maskNs = System.nanoTime() - maskStart;
                }
            }
            modelTimings(vocalsNs, accompanimentNs, maskNs);
            return loadNs;
        }
    }

    /**
     * High-accuracy UVR MDX-Net 9703 local separation worker (28.3 MB ONNX, 9.7 dB SDR):
     * pipelines mixed-radix 6144 STFT on a parallel worker thread, runs ONNX inference, applies
     * phase-preserving Wiener masking + silence gate (zero neural bias hum), then synthesizes
     * via inverse 6144 STFT.
     */
    private final class MdxWorker extends Worker {
        private final ExecutorService stftExecutor = Runtime.getRuntime().availableProcessors() <= 1
                ? null
                : Executors.newSingleThreadExecutor(r -> new Thread(r, "Mdx-STFT"));
        private final MdxNetDsp[] dsps = new MdxNetDsp[] {new MdxNetDsp(), new MdxNetDsp()};
        private final float[] outTensor = new float[4 * MdxNetDsp.DIM_F * MdxNetDsp.DIM_T];
        private int nextSlot;

        @Override
        Callable<float[]> prepare(float[] block, BooleanSupplier current) {
            final int slot = nextSlot;
            final MdxNetDsp dsp = dsps[slot];
            FutureTask<float[]> stftFuture = new FutureTask<>(() -> {
                if (!current.getAsBoolean()) {
                    return null;
                }
                return dsp.stftToTensor(block);
            });
            if (stftExecutor != null) {
                stftExecutor.execute(stftFuture);
                nextSlot ^= 1;
            }
            return () -> {
                long start = System.nanoTime();
                if (stftExecutor == null) {
                    stftFuture.run();
                }
                float[] inTensor = stftFuture.get();
                if (inTensor == null || !current.getAsBoolean()) {
                    return null;
                }
                long stftNs = System.nanoTime() - start;

                MdxNetModelHolder holder = MdxNetModelHolder.get();
                long wait = System.nanoTime();
                holder.load(SafaaModelStores.mdxNet(context));
                long loadNs = System.nanoTime() - wait;
                modelMs = loadNs / 1_000_000L;

                OrtSession session = holder.session;
                long ortStart = System.nanoTime();
                try (OnnxTensor tensor = OnnxTensor.createTensor(
                        OrtEnvironment.getEnvironment(),
                        FloatBuffer.wrap(inTensor),
                        new long[] {1, 4, MdxNetDsp.DIM_F, MdxNetDsp.DIM_T});
                     OrtSession.Result result = session.run(Collections.singletonMap(holder.inputName, tensor))) {
                    ((OnnxTensor) result.get(0)).getFloatBuffer().get(outTensor);
                }
                long ortNs = System.nanoTime() - ortStart;
                if (!current.getAsBoolean()) {
                    return null;
                }

                long istftStart = System.nanoTime();
                applyMdxWienerMask(inTensor, outTensor, MusiclessModelHolder.suppressionExponent);
                float[] vocals = dsp.tensorToStereo(outTensor, MdxNetDsp.COMPENSATE);
                long istftNs = System.nanoTime() - istftStart;
                pipelineMs = (System.nanoTime() - start - loadNs) / 1_000_000L;
                timings = " stftMs=" + (stftNs / 1_000_000L)
                        + " mdxOrtMs=" + (ortNs / 1_000_000L)
                        + " istftMs=" + (istftNs / 1_000_000L);
                return vocals;
            };
        }

        @Override
        void close() {
            if (stftExecutor != null) {
                stftExecutor.shutdown();
            }
        }
    }

    /**
     * Phase-preserving spectral Wiener masking for MDX-Net output tensors {@code [1, 4, DIM_F, DIM_T]}.
     * Gates bins with input magnitude below {@code 0.05f} to exact {@code 0f} to eliminate neural
     * idle hum/buzz without non-linear time-domain distortion.
     */
    public static void applyMdxWienerMask(float[] inTensor, float[] outTensor, float exponent) {
        final int planeSize = MdxNetDsp.DIM_F * MdxNetDsp.DIM_T;
        for (int ch = 0; ch < 2; ch++) {
            int base = ch * 2 * planeSize;
            for (int i = 0; i < planeSize; i++) {
                float xr = inTensor[base + i];
                float xi = inTensor[base + planeSize + i];
                float xMag = (float) Math.hypot(xr, xi);
                if (xMag < 0.05f) {
                    outTensor[base + i] = 0f;
                    outTensor[base + planeSize + i] = 0f;
                    continue;
                }
                float vr = outTensor[base + i];
                float vi = outTensor[base + planeSize + i];
                float mr = xr - vr;
                float mi = xi - vi;
                float vMag = (float) Math.hypot(vr, vi);
                float mMag = (float) Math.hypot(mr, mi);
                float mask = computeSeparationMask(vMag, mMag, exponent);
                outTensor[base + i] = xr * mask;
                outTensor[base + planeSize + i] = xi * mask;
            }
        }
    }

    /**
     * Computes a smooth, continuous Wiener vocal isolation mask with tunable exponent so
     * Strong/Maximum settings remove background music cleanly with zero discontinuous frame buzz.
     */
    public static float computeSeparationMask(float vocalMag, float musicMag, float exponent) {
        float v = Math.max(0f, vocalMag);
        float a = Math.max(0f, musicMag);
        if (exponent <= 2.05f) {
            return (v + 5e-11f) / (v + 2f * a + 1e-10f);
        }
        float sum = v + a;
        if (sum <= 1e-10f) {
            return 1.0f;
        }
        double vn = v / sum;
        double an = a / sum;
        if (exponent >= 3.0f) {
            double vp = vn * vn * vn;
            double ap = an * an * an;
            return (float) (vp / (vp + 4.5 * ap + 1e-12));
        }
        double vp = vn * vn * Math.sqrt(vn);
        double ap = an * an * Math.sqrt(an);
        return (float) (vp / (vp + 2.8 * ap + 1e-12));
    }
}
