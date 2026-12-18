package org.schabi.newpipe.player.musicless;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = android.app.Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MusiclessAudioProcessorTest {
    @Test public void voicesOnlyBackpressureKeepsExactPcmAndNextSourceRestoresInference() throws Exception {
        Track track = new Track();
        track.blocked = true;
        MusiclessAudioProcessor processor = new MusiclessAudioProcessor(RuntimeEnvironment.getApplication());
        MusiclessAudioSink sink = new MusiclessAudioSink(track.sink, processor);
        androidx.media3.common.MediaItem marked = MusiclessSource.mark(
                androidx.media3.common.MediaItem.fromUri("file:///voices.m4a"), true);
        androidx.media3.common.Timeline timeline = new androidx.media3.exoplayer.source.SinglePeriodTimeline(
                3000000, true, false, false, null, marked);
        androidx.media3.common.Format format = androidx.media3.common.util.Util.getPcmFormat(C.ENCODING_PCM_16BIT, 2, 44100);
        sink.configure(new androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig.Builder(format)
                .setTimeline(timeline).setMediaPeriodId(new androidx.media3.exoplayer.source.MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))).build());
        ByteBuffer first = pcm(100, 0), second = pcm(100, 100);
        byte[] expected = new byte[800];
        first.duplicate().get(expected, 0, 400);
        second.duplicate().get(expected, 400, 400);
        assertTrue(sink.handleBuffer(first, 0, 1));
        assertFalse(sink.handleBuffer(second, 100 * 1000000L / 44100, 1));
        assertEquals(0, second.position());
        track.blocked = false;
        assertTrue(sink.handleBuffer(second, 100 * 1000000L / 44100, 1));
        sink.playToEndOfStream();
        assertArrayEquals(expected, track.pcm.toByteArray());
        assertTrue(processor.passThrough);
        sink.configure(new androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig.Builder(format)
                .setMediaPeriodId(new androidx.media3.exoplayer.source.MediaSource.MediaPeriodId("stream")).build());
        sink.handleBuffer(pcm(1, 0), 0, 1);
        assertFalse("Every unmarked source must restore separation", processor.passThrough);
        sink.reset();
    }

    @Test public void optInSinkRefusesPassthroughAndOffload() {
        androidx.media3.exoplayer.audio.AudioSink sink =
                new MusiclessAudioSink(new Track().sink,
                        new MusiclessAudioProcessor(RuntimeEnvironment.getApplication()));
        androidx.media3.common.Format aac = new androidx.media3.common.Format.Builder()
                .setSampleMimeType("audio/mp4a-latm").setSampleRate(48000).setChannelCount(2).build();
        assertFalse(sink.supportsFormat(aac));
        assertEquals(androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_UNSUPPORTED,
                sink.getFormatSupport(aac));
        assertSame(androidx.media3.exoplayer.audio.AudioOffloadSupport.DEFAULT_UNSUPPORTED,
                sink.getFormatOffloadSupport(aac));
        // MediaCodecAudioRenderer asks with the manifest channel count, which DASH/SABR leave unset.
        assertTrue(sink.supportsFormat(androidx.media3.common.util.Util.getPcmFormat(
                C.ENCODING_PCM_16BIT, androidx.media3.common.Format.NO_VALUE, 48000)));
        sink.reset();
    }

    @Test public void media3ConfigKeepsPeriodAndTimelineWhileResampling() throws Exception {
        androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig[] configured = {null};
        androidx.media3.exoplayer.audio.AudioSink track = (androidx.media3.exoplayer.audio.AudioSink)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.audio.AudioSink.class}, (proxy, method, args) -> {
                            if (method.getName().equals("configure")) configured[0] =
                                    (androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig) args[0];
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                        });
        MusiclessAudioSink sink = new MusiclessAudioSink(track,
                new MusiclessAudioProcessor(identity(), Runnable::run));
        androidx.media3.exoplayer.source.MediaSource.MediaPeriodId period =
                new androidx.media3.exoplayer.source.MediaSource.MediaPeriodId("period");
        sink.configure(new androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig.Builder(
                new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                        .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelCount(1)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoderDelay(480).setEncoderPadding(960).build())
                .setTimeline(androidx.media3.common.Timeline.EMPTY).setMediaPeriodId(period)
                .setPreferredBufferSizeOverride(1234).build());
        assertEquals(44100, configured[0].format.sampleRate);
        assertEquals(2, configured[0].format.channelCount);
        assertEquals(android.media.AudioFormat.CHANNEL_OUT_STEREO, configured[0].format.channelMask);
        assertEquals(441, configured[0].format.encoderDelay);
        assertEquals(882, configured[0].format.encoderPadding);
        assertEquals(1234, configured[0].preferredBufferSizeOverride);
        assertSame(period, configured[0].mediaPeriodId);
        assertSame(androidx.media3.common.Timeline.EMPTY, configured[0].timeline);
        androidx.media3.exoplayer.source.MediaSource.MediaPeriodId next =
                new androidx.media3.exoplayer.source.MediaSource.MediaPeriodId("next");
        sink.configure(new androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig.Builder(
                configured[0].format.buildUpon().setSampleRate(48000).setChannelCount(1)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoderDelay(480).setEncoderPadding(960).build())
                .setMediaPeriodId(next).build());
        sink.handleBuffer(ByteBuffer.allocateDirect(0), 0, 1);
        assertSame("Same PCM format must still forward the new period", next, configured[0].mediaPeriodId);
        sink.release();
    }

    @Test public void buffersPcmAndResamplesWithoutLeakingOriginalAudio() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MusiclessAudioProcessor processor = new MusiclessAudioProcessor(context);
        AudioFormat output = processor.configure(new AudioFormat(48000, 2, C.ENCODING_PCM_16BIT));
        assertEquals(44100, output.sampleRate);
        assertEquals(2, output.channelCount);
        processor.flush();
        ByteBuffer pcm = ByteBuffer.allocateDirect(4800 * 4).order(ByteOrder.nativeOrder());
        while (pcm.hasRemaining()) pcm.putShort((short) 10000);
        pcm.flip();
        processor.queueInput(pcm);
        assertFalse(pcm.hasRemaining());
        assertFalse(processor.getOutput().hasRemaining());
        processor.flush();
        assertFalse(processor.getOutput().hasRemaining());
        processor.reset();
    }

    @Test public void acquisitionFailureStaysSilentAndReadyRetryRearmsSeparation() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        MusiclessModels previous = MusiclessModels.get(context);
        // No download URL: a retry fails at once instead of fetching the real models (debug builds have a URL).
        MusiclessModels models = MusiclessModels.instance = new MusiclessModels(
                new java.io.File(context.getCacheDir(), "musicless-test"), "", MusiclessModels.NAMES, MusiclessModels.HASHES);
        MusiclessAudioProcessor processor = new MusiclessAudioProcessor(context);
        try {
            models.status = MusiclessModels.Status.FAILED;
            processor.configure(new AudioFormat(44100, 2, C.ENCODING_PCM_16BIT));
            processor.flush();
            processor.queueInput(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 0));
            MusiclessModelHolder.get().executor.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            int frames = 0;
            for (ByteBuffer silence; (silence = processor.getOutput()).hasRemaining();) {
                frames += silence.remaining() / 4;
                while (silence.hasRemaining()) assertEquals(0, silence.getShort());
            }
            assertEquals(MusiclessAudioProcessor.FIRST_WINDOW, frames);
            models.status = MusiclessModels.Status.READY;
            processor.queueInput(pcm(100, MusiclessAudioProcessor.FIRST_WINDOW));
            assertFalse("READY retry collects a fresh window, not permanent failure silence",
                    processor.getOutput().hasRemaining());
        } finally {
            processor.reset();
            MusiclessModels.instance = previous;
        }
    }

    @Test public void sinkPublishesHoldAndClearsItOnSeekAndRelease() throws Exception {
        java.util.ArrayList<Boolean> holds = new java.util.ArrayList<>();
        MusiclessHold.Listener listener = holds::add;
        MusiclessHold.addListener(listener);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        MusiclessAudioSink sink = new MusiclessAudioSink(new Track().sink,
                new MusiclessAudioProcessor(identity(), Runnable::run));
        sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
        sink.handleBuffer(pcm(100, 0), 0, 1);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(Boolean.TRUE, holds.get(holds.size() - 1));
        sink.flush();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(Boolean.FALSE, holds.get(holds.size() - 1));
        sink.handleBuffer(pcm(100, 0), 2000000, 1);
        sink.release();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(Boolean.FALSE, holds.get(holds.size() - 1));
        MusiclessHold.removeListener(listener);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }

    @Test public void holdIncludesOutputWaitingForItsFirstTrackWrite() throws Exception {
        java.util.ArrayList<Boolean> holds = new java.util.ArrayList<>();
        MusiclessHold.Listener listener = holds::add;
        MusiclessHold.addListener(listener);
        Track track = new Track();
        track.blocked = true;
        MusiclessAudioSink sink = new MusiclessAudioSink(track.sink,
                new MusiclessAudioProcessor(identity(), Runnable::run));
        sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
        try {
            sink.handleBuffer(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 0), 0, 1);
            sink.hasPendingData();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(Boolean.TRUE, holds.get(holds.size() - 1));
        } finally {
            sink.reset();
            MusiclessHold.removeListener(listener);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }

    @Test public void overlappingAnalysisMatchesSequentialFloatBits() throws Exception {
        ExecutorService dsp = Executors.newSingleThreadExecutor();
        ExecutorService inference = Executors.newSingleThreadExecutor();
        CountDownLatch predicting = new CountDownLatch(1), resume = new CountDownLatch(1);
        var sequential = fakeModel(null, null, null);
        var pipelined = fakeModel(dsp, predicting, resume);
        try {
            Random random = new Random(421);
            for (int frames : new int[] {512, 64, 128, 256, 512}) {
                int outputFrames = frames * MusiclessDsp.HOP - MusiclessDsp.OVERLAP;
                float[] block = new float[frames * MusiclessDsp.HOP * 2];
                for (int i = 0; i < block.length; i++) block[i] = random.nextFloat() * 2 - 1;
                var job = pipelined.prepare(block, () -> true);
                var output = inference.submit(() -> pipelined.separate(job.call(), 1, outputFrames));
                if (resume.getCount() != 0) {
                    assertTrue(predicting.await(10, TimeUnit.SECONDS));
                    // A second full spectrum must finish without overwriting the first one.
                    float[] nextBlock = block.clone();
                    for (int i = 0; i < nextBlock.length; i++) nextBlock[i] *= -.5f;
                    var next = pipelined.prepare(nextBlock, () -> true);
                    dsp.submit(() -> {}).get(10, TimeUnit.SECONDS);
                    assertFalse(output.isDone());
                    resume.countDown();
                    var second = inference.submit(() -> pipelined.separate(next.call(), 1, outputFrames));
                    assertSameBits(sequential, block, outputFrames, output.get(10, TimeUnit.SECONDS));
                    assertSameBits(sequential, nextBlock, outputFrames, second.get(10, TimeUnit.SECONDS));
                } else {
                    assertSameBits(sequential, block, outputFrames, output.get(10, TimeUnit.SECONDS));
                }
            }
        } finally {
            resume.countDown();
            dsp.shutdownNow();
            inference.shutdownNow();
        }
    }

    @Test public void seekDropsInFlightInferenceAndPreparedLookahead() throws Exception {
        ExecutorService dsp = Executors.newSingleThreadExecutor();
        ExecutorService inference = Executors.newSingleThreadExecutor();
        CountDownLatch predicting = new CountDownLatch(1), resume = new CountDownLatch(1);
        MusiclessAudioProcessor processor = configured(fakeModel(dsp, predicting, resume), inference);
        MusiclessAudioProcessor expected = configured(fakeModel(null, null, null), Runnable::run);
        try {
            processor.queueInput(pcm(MusiclessAudioProcessor.FIRST_WINDOW * 3, 0));
            assertTrue(predicting.await(10, TimeUnit.SECONDS));
            dsp.submit(() -> {}).get(10, TimeUnit.SECONDS);
            processor.flush();
            resume.countDown();
            inference.submit(() -> {}).get(10, TimeUnit.SECONDS);
            assertFalse(processor.getOutput().hasRemaining());
            assertEquals(0, processor.readyFrames());
            processor.queueInput(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 401));
            expected.queueInput(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 401));
            inference.submit(() -> {}).get(10, TimeUnit.SECONDS);
            ByteBuffer output = processor.getOutput();
            assertTrue(output.hasRemaining());
            assertEquals(expected.getOutput(), output);
        } finally {
            resume.countDown();
            processor.reset();
            expected.reset();
            assertTrue(inference.awaitTermination(10, TimeUnit.SECONDS));
            assertTrue(dsp.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private static MusiclessAudioProcessor.DspWorker fakeModel(ExecutorService dsp,
            CountDownLatch predicting, CountDownLatch resume) {
        return new MusiclessAudioProcessor.DspWorker(dsp) {
            @Override long predict(float[] magnitude, float[] mask, int frames) throws Exception {
                if (predicting != null) {
                    predicting.countDown();
                    if (!resume.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Model timed out");
                }
                for (int i = 0; i < mask.length; i++) mask[i] = 1 / (1 + magnitude[i]);
                return 0;
            }
        };
    }

    private static void assertSameBits(MusiclessAudioProcessor.DspWorker sequential,
            float[] block, int outputFrames, float[] actual) throws Exception {
        float[] expected = sequential.separate(sequential.prepare(block, () -> true).call(), 1, outputFrames);
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < actual.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]));
        }
    }

    private static MusiclessAudioProcessor.Worker identity() {
        return new MusiclessAudioProcessor.Worker() {
            @Override float[] infer(float[] block) { return block.clone(); }
        };
    }

    private static MusiclessAudioProcessor configured(MusiclessAudioProcessor.Worker worker,
            java.util.concurrent.Executor executor) throws Exception {
        MusiclessAudioProcessor processor = new MusiclessAudioProcessor(worker, executor);
        processor.configure(new AudioFormat(44100, 2, C.ENCODING_PCM_16BIT));
        processor.flush();
        return processor;
    }

    private static ByteBuffer pcm(int frames, int offset) {
        ByteBuffer pcm = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < frames; i++) {
            pcm.putShort((short) (9000 * Math.sin(2 * Math.PI * 440 * (offset + i) / 44100)));
            pcm.putShort((short) (6000 * Math.sin(2 * Math.PI * 880 * (offset + i) / 44100)));
        }
        pcm.flip();
        return pcm;
    }

    @Test public void holdsUntilWorkerCompletesAndFullQueueBackpressures() throws Exception {
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        MusiclessAudioProcessor processor = configured(identity(), jobs::add);
        processor.queueInput(pcm(MusiclessAudioProcessor.FIRST_WINDOW - 1, 0));
        assertTrue(jobs.isEmpty());
        assertFalse(processor.getOutput().hasRemaining());
        processor.queueInput(pcm(1, MusiclessAudioProcessor.FIRST_WINDOW - 1));
        assertEquals(1, jobs.size());
        assertFalse(processor.getOutput().hasRemaining());
        processor.queueInput(pcm(MusiclessDsp.STRIDE, MusiclessDsp.WINDOW));
        ByteBuffer blocked = pcm(10, 0);
        processor.queueInput(blocked);
        assertEquals(0, blocked.position());
        assertFalse(processor.getOutput().hasRemaining());
        jobs.remove().run();
        ByteBuffer vocals = processor.getOutput();
        assertEquals(MusiclessAudioProcessor.FIRST_STRIDE * 4, vocals.remaining());
        vocals.position(vocals.limit());
        processor.queueInput(blocked);
        assertFalse(blocked.hasRemaining());
        processor.reset();
        while (!jobs.isEmpty()) jobs.remove().run();
    }

    @Test public void repeatedFlushCannotAccumulateUnboundedStaleJobs() throws Exception {
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        MusiclessAudioProcessor processor = configured(identity(), jobs::add);
        processor.queueInput(pcm(MusiclessDsp.WINDOW + MusiclessDsp.STRIDE, 0));
        assertEquals(2, jobs.size());
        for (int seek = 0; seek < 10; seek++) {
            processor.flush();
            ByteBuffer input = pcm(1, 0);
            processor.queueInput(input);
            assertEquals(0, input.position());
            assertEquals(2, jobs.size());
        }
        while (!jobs.isEmpty()) jobs.remove().run();
        ByteBuffer input = pcm(1, 0);
        processor.queueInput(input);
        assertFalse(input.hasRemaining());
        processor.reset();
        while (!jobs.isEmpty()) jobs.remove().run();
    }

    @Test public void identityOutputHasExactlyOneFramePerInputWithoutShiftOrDuplicateEofOverlap() throws Exception {
        checkAlignment(identity(), 1);
    }

    @Test public void unityMaskOutputMatchesSameInputSampleWithinLowPassDspTolerance() throws Exception {
        checkAlignment(new MusiclessAudioProcessor.Worker() {
            @Override float[] infer(float[] block) {
                MusiclessDsp dsp = new MusiclessDsp(block.length / (2 * MusiclessDsp.HOP));
                float[][] analysis = dsp.analyze(block);
                java.util.Arrays.fill(analysis[1], 1);
                return dsp.synthesize(analysis[0], analysis[1]);
            }
        }, 250);
    }

    private static void checkAlignment(MusiclessAudioProcessor.Worker worker, int tolerance) throws Exception {
        MusiclessAudioProcessor processor = configured(worker, Runnable::run);
        int frames = MusiclessDsp.WINDOW + MusiclessDsp.STRIDE + 123;
        ByteBuffer source = pcm(frames, 0);
        // Avoid testing a brick-wall low-pass against the artificial discontinuity into EOF zeros.
        for (int i = 0; i < 4096; i++) {
            int at = (frames - 4096 + i) * 4;
            for (int c = 0; c < 2; c++) {
                source.putShort(at + c * 2, (short) (source.getShort(at + c * 2) * (4095 - i) / 4096));
            }
        }
        ByteBuffer expected = source.duplicate().order(ByteOrder.nativeOrder());
        int samples = 0;
        while (source.hasRemaining()) {
            processor.queueInput(source);
            samples += compare(processor.getOutput(), expected, tolerance);
        }
        processor.queueEndOfStream();
        while (!processor.isEnded()) samples += compare(processor.getOutput(), expected, tolerance);
        assertEquals(frames * 2, samples);
        assertFalse(expected.hasRemaining());
        processor.reset();
    }

    private static int compare(ByteBuffer output, ByteBuffer expected, int tolerance) {
        int samples = output.remaining() / 2;
        while (output.hasRemaining()) {
            assertTrue("No extra frames", expected.hasRemaining());
            assertEquals(expected.getShort(), output.getShort(), tolerance);
        }
        return samples;
    }

    @Test public void media3ClockHoldIsNotGuaranteedAfterRendererReadsEof() throws Exception {
        androidx.media3.exoplayer.MediaClock audioClock = new androidx.media3.exoplayer.MediaClock() {
            @Override public long getPositionUs() { return 0; }
            @Override public boolean hasSkippedSilenceSinceLastCall() { return false; }
            @Override public void setPlaybackParameters(androidx.media3.common.PlaybackParameters p) {}
            @Override public androidx.media3.common.PlaybackParameters getPlaybackParameters() {
                return androidx.media3.common.PlaybackParameters.DEFAULT;
            }
        };
        boolean[] eof = {false};
        androidx.media3.exoplayer.Renderer renderer = (androidx.media3.exoplayer.Renderer)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.Renderer.class}, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getMediaClock": return audioClock;
                                case "hasReadStreamToEnd": return eof[0];
                                case "getState": return androidx.media3.exoplayer.Renderer.STATE_STARTED;
                            }
                            if (method.getReturnType() == boolean.class) return false;
                            return null;
                        });
        // Test the actual pinned library, not a copy of its clock-selection condition.
        Class<?> type = Class.forName("androidx.media3.exoplayer.DefaultMediaClock");
        Class<?> listenerType = Class.forName("androidx.media3.exoplayer.DefaultMediaClock$PlaybackParametersListener");
        Object listener = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {listenerType}, (proxy, method, args) -> null);
        java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object clock = constructor.newInstance(listener, androidx.media3.common.util.Clock.DEFAULT);
        java.lang.reflect.Method enable = type.getDeclaredMethod("onRendererEnabled", androidx.media3.exoplayer.Renderer.class);
        java.lang.reflect.Method start = type.getDeclaredMethod("start");
        java.lang.reflect.Method sync = type.getDeclaredMethod("syncAndGetPositionUs", boolean.class);
        enable.setAccessible(true); start.setAccessible(true); sync.setAccessible(true);
        enable.invoke(clock, renderer);
        start.invoke(clock);
        assertEquals(0L, sync.invoke(clock, false));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(12));
        assertEquals("Unready audio holds before EOF", 0L, sync.invoke(clock, false));
        eof[0] = true;
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1));
        assertTrue("EOF falls back to an advancing standalone clock", (Long) sync.invoke(clock, false) > 0);
    }

    @Test public void resamplingDrainsExactlyTheConvertedFrameCount() throws Exception {
        MusiclessAudioProcessor processor = new MusiclessAudioProcessor(identity(), Runnable::run);
        processor.configure(new AudioFormat(48000, 1, C.ENCODING_PCM_16BIT));
        processor.flush();
        ByteBuffer input = ByteBuffer.allocateDirect(4800 * 2).order(ByteOrder.nativeOrder());
        processor.queueInput(input);
        assertFalse(processor.getOutput().hasRemaining());
        processor.queueEndOfStream();
        ByteBuffer output = processor.getOutput();
        assertEquals(4410 * 4, output.remaining());
        output.position(output.limit());
        assertTrue(processor.isEnded());
        processor.reset();
    }

    @Test(timeout = 10000) public void sinkBackpressureReturnsWithoutSpinningAndKeepsOutputTimestamps() throws Exception {
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        java.util.ArrayList<Long> times = new java.util.ArrayList<>();
        java.util.ArrayList<Integer> sizes = new java.util.ArrayList<>();
        int[] written = {0};
        boolean[] ended = {false};
        androidx.media3.exoplayer.audio.AudioSink track = (androidx.media3.exoplayer.audio.AudioSink)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.audio.AudioSink.class}, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "handleBuffer":
                                    ByteBuffer output = (ByteBuffer) args[0];
                                    written[0] += output.remaining() / 4;
                                    times.add((Long) args[1]);
                                    sizes.add(output.remaining());
                                    output.position(output.limit());
                                    return true;
                                case "isEnded": return ended[0];
                                case "playToEndOfStream": ended[0] = true; break;
                            }
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                        });
        MusiclessAudioSink sink = new MusiclessAudioSink(track,
                new MusiclessAudioProcessor(identity(), jobs::add));
        sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
        int frames = MusiclessDsp.WINDOW + MusiclessDsp.STRIDE + 17;
        ByteBuffer input = pcm(frames, 0);
        long startUs = 1234567;
        assertFalse(sink.handleBuffer(input, startUs, 1));
        assertEquals(0, written[0]);
        int heldPosition = input.position();
        assertFalse(sink.handleBuffer(input, startUs, 1));
        assertEquals(heldPosition, input.position());
        // Ramp windows are short, so several finished jobs free enough room for the whole input.
        while (!sink.handleBuffer(input, startUs, 1)) jobs.remove().run();
        assertEquals(startUs, (long) times.get(0));
        sink.playToEndOfStream();
        while (!jobs.isEmpty()) jobs.remove().run();
        sink.playToEndOfStream();
        assertEquals(frames, written[0]);
        // Bounded slices keep SilenceSkippingAudioProcessor linear; timestamps follow the written frames.
        long frameCount = 0;
        for (int i = 0; i < times.size(); i++) {
            assertTrue(sizes.get(i) <= MusiclessAudioSink.SLICE_BYTES);
            assertEquals(startUs + frameCount * 1000000L / MusiclessDsp.RATE, (long) times.get(i));
            frameCount += sizes.get(i) / 4;
        }
        assertTrue(sink.isEnded());
        sink.reset();
        while (!jobs.isEmpty()) jobs.remove().run();
    }

    @Test public void pendingDataPollWritesFinishedVocalsWithoutNewInput() throws Exception {
        int[] written = {0};
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        androidx.media3.exoplayer.audio.AudioSink track = (androidx.media3.exoplayer.audio.AudioSink)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.audio.AudioSink.class}, (proxy, method, args) -> {
                            if (method.getName().equals("handleBuffer")) {
                                ByteBuffer buffer = (ByteBuffer) args[0];
                                written[0] += buffer.remaining() / 4;
                                buffer.position(buffer.limit());
                                return true;
                            }
                            if (method.getName().equals("hasPendingData")) return written[0] > 0;
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                        });
        MusiclessAudioSink sink = new MusiclessAudioSink(track, new MusiclessAudioProcessor(identity(), jobs::add));
        sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
        try {
            sink.handleBuffer(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 0), 0, 1);
            assertEquals(0, written[0]);
            // The window finishes after the renderer ran out of decoded input (next network chunk pending).
            jobs.remove().run();
            assertTrue(sink.hasPendingData());
            assertTrue("Finished vocals must reach the track without another handleBuffer", written[0] > 0);
        } finally {
            sink.reset();
            while (!jobs.isEmpty()) jobs.remove().run();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }

    @Test(timeout = 10000) public void writeErrorDuringPendingDataPollIsThrownOnNextWrite() throws Exception {
        androidx.media3.exoplayer.audio.AudioSink.WriteException failure =
                new androidx.media3.exoplayer.audio.AudioSink.WriteException(-1, null, false);
        int[] failed = {0};
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        androidx.media3.exoplayer.audio.AudioSink track = (androidx.media3.exoplayer.audio.AudioSink)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.audio.AudioSink.class}, (proxy, method, args) -> {
                            // Fails once, like a track that recovers: only the deferred copy can report it.
                            if (method.getName().equals("handleBuffer") && failed[0]++ == 0) throw failure;
                            if (method.getName().equals("handleBuffer")) { ((ByteBuffer) args[0]).position(((ByteBuffer) args[0]).limit()); return true; }
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                        });
        MusiclessAudioSink sink = new MusiclessAudioSink(track, new MusiclessAudioProcessor(identity(), jobs::add));
        sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
        try {
            sink.handleBuffer(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 0), 0, 1);
            jobs.remove().run();
            sink.hasPendingData();
            try {
                sink.handleBuffer(ByteBuffer.allocateDirect(0).order(java.nio.ByteOrder.nativeOrder()), 0, 1);
                org.junit.Assert.fail("Write error from the poll must not be lost");
            } catch (androidx.media3.exoplayer.audio.AudioSink.WriteException error) {
                assertEquals(failure, error);
            }
        } finally {
            sink.reset();
            while (!jobs.isEmpty()) jobs.remove().run();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }

    @Test public void fullTrackReportingNoPendingDataIsNotAHold() throws Exception {
        boolean[] full = {false};
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        java.util.ArrayList<Boolean> holds = new java.util.ArrayList<>();
        MusiclessHold.Listener listener = holds::add;
        MusiclessHold.addListener(listener);
        // Emulator after an underrun: DefaultAudioSink plays in real time yet reports no pending data for ~10 s.
        androidx.media3.exoplayer.audio.AudioSink track = (androidx.media3.exoplayer.audio.AudioSink)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.audio.AudioSink.class}, (proxy, method, args) -> {
                            if (method.getName().equals("handleBuffer")) {
                                if (full[0]) return false;
                                ByteBuffer buffer = (ByteBuffer) args[0];
                                buffer.position(buffer.limit());
                                return true;
                            }
                            if (method.getName().equals("hasPendingData")) return !full[0];
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                        });
        MusiclessAudioSink sink = new MusiclessAudioSink(track, new MusiclessAudioProcessor(identity(), jobs::add));
        sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
        try {
            int first = MusiclessAudioProcessor.FIRST_WINDOW;
            sink.handleBuffer(pcm(first, 0), 0, 1);
            jobs.remove().run();
            sink.hasPendingData();
            full[0] = true;
            sink.handleBuffer(pcm(2 * first, first), first * 1000000L / 44100, 1);
            jobs.remove().run();
            sink.hasPendingData();
            Thread.sleep(150); // past the hold debounce
            sink.hasPendingData();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals("Only the start hold", 1, java.util.Collections.frequency(holds, Boolean.TRUE));
            assertEquals(Boolean.FALSE, holds.get(holds.size() - 1));
        } finally {
            sink.reset();
            while (!jobs.isEmpty()) jobs.remove().run();
            MusiclessHold.removeListener(listener);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }

    @Test public void blockedTrackStillAcceptsTwoWindowsAhead() throws Exception {
        Track track = new Track();
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        MusiclessAudioSink sink = sink(track, jobs);
        try {
            sink.handleBuffer(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 0), 0, 1);
            jobs.remove().run();
            track.blocked = true;
            ByteBuffer ahead = pcm(3 * MusiclessDsp.STRIDE, MusiclessAudioProcessor.FIRST_WINDOW);
            assertFalse(sink.handleBuffer(ahead, MusiclessAudioProcessor.FIRST_WINDOW * 1000000L / 44100, 1));
            int ramp = (2 * MusiclessAudioProcessor.FIRST_WINDOW - MusiclessDsp.OVERLAP)
                    + (4 * MusiclessAudioProcessor.FIRST_WINDOW - MusiclessDsp.OVERLAP); // 128 + 256 frames.
            assertEquals("Pending output must not gate input look-ahead", ramp * 4, ahead.position());
            assertEquals(2, jobs.size());
            int position = ahead.position();
            sink.handleBuffer(ahead, MusiclessAudioProcessor.FIRST_WINDOW * 1000000L / 44100, 1);
            assertEquals("Look-ahead remains bounded", position, ahead.position());
        } finally { sink.reset(); while (!jobs.isEmpty()) jobs.remove().run(); }
    }

    @Test public void fixedLatencyWorkerHasNoSteadyPlaybackUnderrunHolds() throws Exception {
        int[] tick = {0}, queuedFrames = {0}, workerAvailable = {0};
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        java.util.ArrayDeque<Integer> due = new java.util.ArrayDeque<>();
        java.util.ArrayList<Boolean> holds = new java.util.ArrayList<>();
        MusiclessHold.Listener listener = holds::add;
        MusiclessHold.addListener(listener);
        androidx.media3.exoplayer.audio.AudioSink track = (androidx.media3.exoplayer.audio.AudioSink)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.audio.AudioSink.class}, (proxy, method, args) -> {
                            if (method.getName().equals("hasPendingData")) return queuedFrames[0] > 0;
                            if (method.getName().equals("handleBuffer")) {
                                ByteBuffer buffer = (ByteBuffer) args[0];
                                int frames = Math.min(buffer.remaining() / 4, 4410 - queuedFrames[0]);
                                buffer.position(buffer.position() + frames * 4);
                                queuedFrames[0] += frames;
                                return !buffer.hasRemaining();
                            }
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                        });
        MusiclessAudioSink sink = new MusiclessAudioSink(track, new MusiclessAudioProcessor(identity(), job -> {
            jobs.add(job);
            workerAvailable[0] = Math.max(tick[0], workerAvailable[0]) + 50; // 500 ms per window.
            due.add(workerAvailable[0]);
        }));
        sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
        ByteBuffer input = ByteBuffer.allocateDirect(6 * MusiclessDsp.WINDOW * 4).order(ByteOrder.nativeOrder());
        try {
            for (; tick[0] < 5000; tick[0]++) {
                queuedFrames[0] = Math.max(0, queuedFrames[0] - 441); // 10 ms of playback.
                while (!due.isEmpty() && due.peek() <= tick[0]) { due.remove(); jobs.remove().run(); }
                sink.handleBuffer(input, 0, 1);
                sink.hasPendingData();
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            assertEquals("One start hold, no underrun holds during 50 s playback", 1,
                    java.util.Collections.frequency(holds, Boolean.TRUE));
            assertTrue("Played more than four full windows", input.position() > 4 * MusiclessDsp.WINDOW * 4);
        } finally {
            sink.reset();
            while (!jobs.isEmpty()) jobs.remove().run();
            MusiclessHold.removeListener(listener);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }

    private static final class Track {
        final java.io.ByteArrayOutputStream pcm = new java.io.ByteArrayOutputStream();
        final java.util.ArrayList<Long> times = new java.util.ArrayList<>();
        boolean ended, blocked;
        int discontinuities;
        androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig config;
        final java.util.ArrayList<Object> writtenPeriods = new java.util.ArrayList<>();
        androidx.media3.common.PlaybackParameters parameters = androidx.media3.common.PlaybackParameters.DEFAULT;
        final androidx.media3.exoplayer.audio.AudioSink sink = (androidx.media3.exoplayer.audio.AudioSink)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.audio.AudioSink.class}, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "configure": config = (androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig) args[0]; break;
                                case "handleBuffer":
                                    if (blocked) return false;
                                    writtenPeriods.add(config.mediaPeriodId);
                                    ByteBuffer buffer = (ByteBuffer) args[0];
                                    times.add((Long) args[1]);
                                    while (buffer.hasRemaining()) pcm.write(buffer.get());
                                    return true;
                                case "playToEndOfStream": ended = true; break;
                                case "isEnded": return ended;
                                case "handleDiscontinuity": discontinuities++; break;
                                case "setPlaybackParameters": parameters = (androidx.media3.common.PlaybackParameters) args[0]; break;
                                case "getPlaybackParameters": return parameters;
                                case "flush": pcm.reset(); times.clear(); ended = false; break;
                            }
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                        });
    }

    private static MusiclessAudioSink sink(Track track, java.util.ArrayDeque<Runnable> jobs) throws Exception {
        MusiclessAudioSink sink = new MusiclessAudioSink(track.sink,
                new MusiclessAudioProcessor(identity(), jobs::add));
        sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
        return sink;
    }

    @Test public void periodChangeDrainsOldVocalsBeforeConfiguringNextPeriod() throws Exception {
        Track track = new Track();
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        MusiclessAudioSink sink = sink(track, jobs);
        androidx.media3.exoplayer.source.MediaSource.MediaPeriodId next =
                new androidx.media3.exoplayer.source.MediaSource.MediaPeriodId("next");
        assertTrue(sink.handleBuffer(pcm(123, 0), 0, 1));
        sink.configure(new androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig.Builder(track.config.format)
                .setMediaPeriodId(next).build());
        ByteBuffer newPeriod = pcm(17, 123);
        assertFalse(sink.handleBuffer(newPeriod, 0, 1));
        assertNull(track.config.mediaPeriodId);
        assertEquals(0, newPeriod.position());
        jobs.remove().run();
        assertTrue(sink.handleBuffer(newPeriod, 0, 1));
        assertEquals(123 * 4, track.pcm.size());
        assertEquals(java.util.Collections.singletonList(null), track.writtenPeriods);
        assertSame(next, track.config.mediaPeriodId);
        sink.playToEndOfStream();
        while (!jobs.isEmpty()) jobs.remove().run();
        sink.playToEndOfStream();
        assertSame(next, track.writtenPeriods.get(track.writtenPeriods.size() - 1));
        assertEquals(140 * 4, track.pcm.size());
        sink.reset(); while (!jobs.isEmpty()) jobs.remove().run();
    }

    @Test public void pendingMusiclessKeepsRealMedia3AudioClockAtEofIncludingPartialWrite() throws Exception {
        Track track = new Track();
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        MusiclessAudioSink sink = sink(track, jobs);
        assertTrue(sink.handleBuffer(pcm(123, 0), 0, 1));
        assertTrue("Read-stream EOF can precede sink EOS", sink.hasPendingData());
        androidx.media3.exoplayer.MediaClock audioClock = new androidx.media3.exoplayer.MediaClock() {
            @Override public long getPositionUs() { return 0; }
            @Override public boolean hasSkippedSilenceSinceLastCall() { return false; }
            @Override public void setPlaybackParameters(androidx.media3.common.PlaybackParameters p) {}
            @Override public androidx.media3.common.PlaybackParameters getPlaybackParameters() {
                return androidx.media3.common.PlaybackParameters.DEFAULT;
            }
        };
        androidx.media3.exoplayer.Renderer renderer = (androidx.media3.exoplayer.Renderer)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {androidx.media3.exoplayer.Renderer.class}, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getMediaClock": return audioClock;
                                case "hasReadStreamToEnd": return true;
                                case "isReady": return sink.hasPendingData();
                                case "isEnded": return sink.isEnded();
                                case "getState": return androidx.media3.exoplayer.Renderer.STATE_STARTED;
                            }
                            if (method.getReturnType() == boolean.class) return false;
                            return null;
                        });
        Class<?> type = Class.forName("androidx.media3.exoplayer.DefaultMediaClock");
        Class<?> listenerType = Class.forName("androidx.media3.exoplayer.DefaultMediaClock$PlaybackParametersListener");
        Object listener = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {listenerType}, (proxy, method, args) -> null);
        java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object clock = constructor.newInstance(listener, androidx.media3.common.util.Clock.DEFAULT);
        java.lang.reflect.Method enable = type.getDeclaredMethod("onRendererEnabled", androidx.media3.exoplayer.Renderer.class);
        java.lang.reflect.Method start = type.getDeclaredMethod("start");
        java.lang.reflect.Method sync = type.getDeclaredMethod("syncAndGetPositionUs", boolean.class);
        enable.setAccessible(true); start.setAccessible(true); sync.setAccessible(true);
        enable.invoke(clock, renderer); start.invoke(clock);
        assertEquals(0L, sync.invoke(clock, false));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(12));
        assertEquals("Read-stream EOF must not switch to standalone even before sink EOS", 0L, sync.invoke(clock, false));
        sink.playToEndOfStream();
        assertTrue(sink.hasPendingData());
        jobs.remove().run(); track.blocked = true;
        sink.playToEndOfStream();
        assertTrue("Still pending after getOutput but before writing", sink.hasPendingData());
        assertFalse(sink.isEnded());
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(12));
        assertEquals(0L, sync.invoke(clock, false));
        track.blocked = false; sink.playToEndOfStream();
        assertEquals(123 * 4, track.pcm.size());
        assertFalse(sink.hasPendingData()); assertTrue(sink.isEnded());
        sink.reset(); while (!jobs.isEmpty()) jobs.remove().run();
    }

    @Test public void speedChangeMidWindowPreservesMediaRateVocalsForRealSonic() throws Exception {
        Track track = new Track();
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        MusiclessAudioSink sink = sink(track, jobs);
        int frames = MusiclessAudioProcessor.FIRST_WINDOW;
        assertTrue(sink.handleBuffer(pcm(frames / 2, 0), 0, 1));
        sink.setPlaybackParameters(new androidx.media3.common.PlaybackParameters(1.5f));
        assertEquals(1.5f, track.parameters.speed, 0);
        assertEquals(0, track.pcm.size());
        assertTrue(sink.handleBuffer(pcm(frames / 2, frames / 2), frames / 2 * 1000000L / 44100, 1));
        assertEquals(0, track.pcm.size());
        sink.playToEndOfStream();
        while (!jobs.isEmpty()) jobs.remove().run();
        sink.playToEndOfStream();
        assertEquals(frames * 4, track.pcm.size());
        ByteBuffer mediaRate = ByteBuffer.wrap(track.pcm.toByteArray()).order(ByteOrder.nativeOrder());
        compare(mediaRate.duplicate().order(ByteOrder.nativeOrder()), pcm(frames, 0), 1);
        androidx.media3.common.audio.SonicAudioProcessor sonic = new androidx.media3.common.audio.SonicAudioProcessor();
        sonic.setSpeed(track.parameters.speed);
        sonic.configure(new AudioFormat(44100, 2, C.ENCODING_PCM_16BIT));
        sonic.flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT);
        sonic.queueInput(mediaRate); sonic.queueEndOfStream();
        assertEquals(frames / 1.5, sonic.getOutput().remaining() / 4, 2);
        sink.reset(); while (!jobs.isEmpty()) jobs.remove().run();
    }

    @Test public void timestampAndExplicitDiscontinuitiesDrainOldWindowBeforeStartingNewHold() throws Exception {
        for (boolean explicit : new boolean[] {false, true}) {
            Track track = new Track();
            java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
            MusiclessAudioSink sink = sink(track, jobs);
            assertTrue(sink.handleBuffer(pcm(123, 0), 1000000, 1));
            if (explicit) sink.handleDiscontinuity();
            long nextUs = explicit ? 1000000 + 123 * 1000000L / 44100 : 5000000;
            ByteBuffer next = pcm(456, 123);
            assertFalse(sink.handleBuffer(next, nextUs, 1));
            assertEquals(0, next.position());
            jobs.remove().run();
            assertTrue(sink.handleBuffer(next, nextUs, 1));
            assertEquals(123 * 4, track.pcm.size());
            assertEquals(1, track.discontinuities);
            assertEquals(1000000L, (long) track.times.get(0));
            sink.playToEndOfStream(); while (!jobs.isEmpty()) jobs.remove().run(); sink.playToEndOfStream();
            assertEquals(nextUs, (long) track.times.get(1));
            compare(ByteBuffer.wrap(track.pcm.toByteArray()).order(ByteOrder.nativeOrder()), pcm(579, 0), 1);
            sink.flush();
            assertTrue(sink.handleBuffer(pcm(17, 0), 9000000, 1));
            assertEquals(0, track.pcm.size());
            sink.playToEndOfStream(); while (!jobs.isEmpty()) jobs.remove().run(); sink.playToEndOfStream();
            assertEquals(9000000L, (long) track.times.get(0));
            assertEquals(17 * 4, track.pcm.size());
            sink.reset(); while (!jobs.isEmpty()) jobs.remove().run();
        }
    }

    @Test public void sinkSurfacesPermanentFailureOnInputPollAndEndOfStreamWithoutWritingSilence() throws Exception {
        for (Throwable cause : new Throwable[] {new IllegalStateException("inference failed"),
                new OutOfMemoryError("model allocation"), new UnsatisfiedLinkError("model load")}) {
            for (int path = 0; path < 3; path++) {
                java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
                Track track = new Track();
                MusiclessAudioSink sink = new MusiclessAudioSink(track.sink,
                        new MusiclessAudioProcessor(new MusiclessAudioProcessor.Worker() {
                            @Override float[] infer(float[] block) {
                                if (cause instanceof Error) throw (Error) cause;
                                throw (RuntimeException) cause;
                            }
                        }, jobs::add));
                sink.configure(new androidx.media3.common.Format.Builder().setSampleMimeType("audio/raw")
                        .setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelCount(2).build(), 0, null);
                try {
                    sink.handleBuffer(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 0), 0, 1);
                    jobs.remove().run();
                    org.junit.function.ThrowingRunnable poll = path == 0
                            ? () -> sink.handleBuffer(pcm(100, MusiclessAudioProcessor.FIRST_WINDOW), 1000000, 1)
                            : path == 1 ? sink::hasPendingData : sink::playToEndOfStream;
                    MusiclessSeparationException failure = assertThrows(MusiclessSeparationException.class, poll);
                    assertSame(cause, failure.getCause());
                    assertEquals("Couldn't remove the music", failure.getMessage());
                    assertEquals(0, track.pcm.size());
                    assertThrows(MusiclessSeparationException.class, poll);
                    sink.flush();
                    sink.handleBuffer(pcm(100, 0), 0, 1);
                } finally {
                    sink.reset();
                    while (!jobs.isEmpty()) jobs.remove().run();
                }
            }
        }
    }

    @Test public void flushDiscardsInFlightWorkAndClearsPermanentFailure() throws Exception {
        java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();
        MusiclessAudioProcessor processor = configured(new MusiclessAudioProcessor.Worker() {
            @Override float[] infer(float[] block) { throw new IllegalStateException("test failure"); }
        }, jobs::add);
        processor.queueInput(pcm(MusiclessAudioProcessor.FIRST_WINDOW, 0));
        processor.flush();
        jobs.remove().run();
        assertFalse(processor.getOutput().hasRemaining());
        processor.queueInput(pcm(123, 0));
        processor.queueEndOfStream();
        assertFalse(processor.getOutput().hasRemaining());
        jobs.remove().run();
        MusiclessSeparationException failure = assertThrows(MusiclessSeparationException.class, processor::getOutput);
        assertEquals("test failure", failure.getCause().getMessage());
        assertThrows(MusiclessSeparationException.class, () -> processor.queueInput(pcm(1, 0)));
        assertFalse(processor.isEnded());
        processor.flush();
        assertFalse(processor.getOutput().hasRemaining());
        processor.reset();
        while (!jobs.isEmpty()) jobs.remove().run();
    }
}
