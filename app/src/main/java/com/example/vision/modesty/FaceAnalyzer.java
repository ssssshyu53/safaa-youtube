package com.example.vision.modesty;

import android.content.Context;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Process;
import android.util.Log;
import com.example.data.VisualShieldStrictness;
import com.example.vision.NudeNetDetection;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Decodes a 360p copy of the video ahead of playback on a background MediaCodec thread, running
 * YuNet + YOLO11n-seg + GenderVoter + NsfwDetector to populate {@link FaceTimeline}.
 */
final class FaceAnalyzer {
    private static final String TAG = "Modesty";
    static final long MIN_SAMPLE_US = 100_000, MAX_SAMPLE_US = 500_000;
    static final long AHEAD_US = 60_000_000;
    static final long CATCH_UP_US = 1_000_000, JUMP_US = 2_000_000;
    static final float CUT = 38f;

    interface Source {
        MediaFormat open(long startUs) throws IOException;
        void seekTo(long us) throws IOException;
        int read(ByteBuffer buffer) throws IOException;
        default boolean canReadThrough(long horizonUs) {
            return true;
        }
        long timeUs();
        void advance();
        void release();
    }

    private final Context context;
    private final Source source;
    private final FaceTimeline timeline;
    private final int nsfwStrictness;
    private final VisualShieldStrictness strictness;
    private volatile boolean stopped, failed;
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
            task -> new Thread(task, "Safaa-FaceAnalyzer"));
    private Future<?> task;

    FaceAnalyzer(Context context, Source source, FaceTimeline timeline, int nsfwStrictness) {
        this(context, source, timeline, nsfwStrictness, VisualShieldStrictness.STRICT);
    }

    FaceAnalyzer(
            Context context,
            Source source,
            FaceTimeline timeline,
            int nsfwStrictness,
            VisualShieldStrictness strictness) {
        this.context = context.getApplicationContext();
        this.source = source;
        this.timeline = timeline;
        this.nsfwStrictness = nsfwStrictness;
        this.strictness = strictness == null ? VisualShieldStrictness.STRICT : strictness;
    }

    void start() {
        task = WORKER.submit(this::run);
    }

    void stop() {
        stopped = true;
        if (task != null) {
            task.cancel(true);
            WORKER.purge();
        }
    }

    boolean available() {
        return !stopped && !failed && task != null && !task.isDone();
    }

    private void run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        long startUs = 0;
        for (int attempt = 1; !stopped; attempt++) {
            try {
                analyze(startUs);
                return;
            } catch (InterruptedException e) {
                return;
            } catch (Exception | LinkageError e) {
                if (stopped) {
                    return;
                }
                failed = true;
                Log.e(TAG, "analyzer failed, attempt " + attempt, e);
                if (attempt == 3) {
                    return;
                }
                try {
                    Thread.sleep(500L * attempt);
                } catch (InterruptedException stoppedDuringRetry) {
                    return;
                }
                startUs = timeline.lastDrawnUs();
            }
        }
    }

    private void analyze(long startUs) throws Exception {
        MediaCodec codec = null;
        YuNet yunet = null;
        PersonDetector persons = null;
        GenderVoter voter = null;
        NsfwDetector nsfw = null;
        NudeNetFrameDetector nudeNet = null;
        try {
            SafaaModelStores.modesty(context).awaitReady();
            if (stopped) {
                return;
            }
            if (timeline.wantsFaces()) {
                yunet = new YuNet(context);
            }
            if (timeline.wantsVotes()) {
                voter = new GenderVoter(context);
            }
            if (timeline.wantsPeople()) {
                persons = new PersonDetector(context);
            }
            if (timeline.wantsNsfw()) {
                nsfw = new NsfwDetector(context);
            }
            if (timeline.wantsFaces() || timeline.wantsNsfw()) {
                try {
                    nudeNet = new NudeNetFrameDetector(context);
                } catch (Exception | LinkageError ignored) {
                    nudeNet = null;
                }
            }
            MediaFormat format = source.open(startUs);
            if (format == null) {
                return;
            }
            int rotation = format.containsKey(MediaFormat.KEY_ROTATION)
                    ? format.getInteger(MediaFormat.KEY_ROTATION)
                    : 0;
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();
            failed = false;

            timeline.restart(startUs);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long nextSampleUs = startUs, sampleUs = MIN_SAMPLE_US, detectUs = 0;
            float[] grid = null;
            long stillUs = -1, stillSince = 0;
            boolean inputDone = false, outputDone = false;
            while (!stopped) {
                long drawn = timeline.lastDrawnUs();
                long wanted = timeline.takeWanted();
                if (wanted < 0 && !outputDone && drawn > timeline.untilUs() + CATCH_UP_US) {
                    wanted = drawn + JUMP_US;
                }
                if (drawn != stillUs) {
                    stillUs = drawn;
                    stillSince = System.nanoTime();
                } else if (wanted < 0
                        && System.nanoTime() - stillSince > 1_000_000_000L
                        && !timeline.analyzed(drawn)) {
                    wanted = drawn;
                    stillSince = Long.MAX_VALUE / 2;
                }
                if (wanted >= 0) {
                    if (wanted == drawn) {
                        stillSince = Long.MAX_VALUE / 2;
                    }
                    long firstSampleUs = firstSampleAfterSeek(wanted, source instanceof DashSource);
                    timeline.restartAnalysis(wanted);
                    source.seekTo(firstSampleUs);
                    codec.flush();
                    grid = null;
                    nextSampleUs = firstSampleUs;
                    detectUs = 0;
                    inputDone = outputDone = false;
                    continue;
                }
                if (outputDone || timeline.untilUs() > timeline.lastDrawnUs() + AHEAD_US) {
                    Thread.sleep(100);
                    continue;
                }
                if (!inputDone && source.canReadThrough(drawn + AHEAD_US)) {
                    int in = codec.dequeueInputBuffer(10_000);
                    if (in >= 0) {
                        ByteBuffer buffer = codec.getInputBuffer(in);
                        int size = source.read(buffer);
                        if (size < 0) {
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(in, 0, size, source.timeUs(), 0);
                            source.advance();
                        }
                    }
                }
                int out = codec.dequeueOutputBuffer(info, 10_000);
                if (out < 0) {
                    continue;
                }
                long pts = info.presentationTimeUs;
                if (info.size > 0 && pts >= nextSampleUs) {
                    long t0 = System.nanoTime();
                    try (Image image = codec.getOutputImage(out)) {
                        Yuv frame = image != null ? new Yuv(image, rotation) : null;
                        float[] boxes = FaceTimeline.NONE;
                        List<PersonDetector.Person> people = Collections.emptyList();
                        boolean flagged = false;
                        if (frame != null) {
                            float[] g = lumaGrid(frame);
                            if (grid != null && change(grid, g) > CUT) {
                                timeline.cut();
                            }
                            grid = g;
                            if (yunet != null) {
                                boxes = yunet.detect(frame, YuNet.ENSEMBLE_SCORE);
                            }
                            if (persons != null) {
                                people = persons.detect(frame);
                            }
                            if (nsfw != null) {
                                flagged = nsfw.fires(frame, nsfwStrictness);
                            }
                            NudeNetFrameCues cues = null;
                            if (nudeNet != null && nudeNet.isAvailable()) {
                                List<NudeNetDetection> nnDets = nudeNet.detect(frame, 0.20f);
                                cues = NudeNetFrameDetector.Companion.evaluateFrameCues(boxes, nnDets, strictness);
                                if (timeline.wantsNsfw() && cues.getExplicitFlagged()) {
                                    flagged = true;
                                }
                            }
                            float[] forcedBoxes = cues != null ? cues.getExtraForcedCoverBoxes() : FaceTimeline.NONE;
                            int[] ids = timeline.add(pts, boxes, people, flagged, forcedBoxes);
                            float maleClear = NudeNetFrameDetector.Companion.maleClearFloorFor(strictness);
                            float femaleBlock = NudeNetFrameDetector.Companion.femaleBlockFloorFor(strictness);
                            for (int i = 0; voter != null && i < ids.length; i++) {
                                if (!timeline.wantsVote(ids[i])) {
                                    continue;
                                }
                                float pFemale = voter.predictFemaleProbability(frame, boxes, 4 * i);
                                float nnFem = cues != null && i < cues.getPerFaceFemaleFaceScore().length
                                        ? cues.getPerFaceFemaleFaceScore()[i] : 0f;
                                float nnMale = cues != null && i < cues.getPerFaceMaleFaceScore().length
                                        ? cues.getPerFaceMaleFaceScore()[i] : 0f;
                                boolean femBody = cues != null && i < cues.getPerFaceHasFemaleBody().length
                                        && cues.getPerFaceHasFemaleBody()[i];
                                int verdict = GenderVoter.decideEnsemble(
                                        pFemale, nnFem, nnMale, femBody, maleClear, femaleBlock);
                                timeline.vote(ids[i], verdict);
                            }
                        } else {
                            throw new IOException("Unreadable analysis frame");
                        }
                    }
                    long tookUs = (System.nanoTime() - t0) / 1000;
                    detectUs = detectUs == 0 ? tookUs : (7 * detectUs + tookUs) / 8;
                    sampleUs = Math.max(MIN_SAMPLE_US, Math.min(MAX_SAMPLE_US, 2 * detectUs));
                    nextSampleUs = pts + sampleUs;
                }
                codec.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    outputDone = true;
                }
            }
        } finally {
            timeline.restart(0);
            for (AutoCloseable model : new AutoCloseable[] {yunet, voter, persons, nsfw, nudeNet}) {
                try {
                    if (model != null) {
                        model.close();
                    }
                } catch (Exception ignored) { }
            }
            try {
                if (codec != null) {
                    try {
                        codec.stop();
                    } catch (RuntimeException ignored) { }
                    codec.release();
                }
            } finally {
                source.release();
            }
        }
    }

    static long firstSampleAfterSeek(long targetUs, boolean dash) {
        return dash ? Math.max(0, targetUs - MIN_SAMPLE_US) : targetUs;
    }

    static float[] lumaGrid(Yuv frame) {
        float[] g = new float[16 * 16];
        for (int gy = 0; gy < 16; gy++) {
            for (int gx = 0; gx < 16; gx++) {
                g[gy * 16 + gx] = frame.luma(
                        (2 * gx + 1) * frame.width / 32,
                        (2 * gy + 1) * frame.height / 32);
            }
        }
        return g;
    }

    static float change(float[] a, float[] b) {
        float sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += Math.abs(a[i] - b[i]);
        }
        return sum / a.length;
    }

    static int videoTrack(String[] mimes) throws IOException {
        int track = -1;
        for (int i = 0; i < mimes.length; i++) {
            if (mimes[i] == null || !mimes[i].startsWith("video/")) {
                continue;
            }
            if (track >= 0) {
                throw new IOException("Multiple video tracks; keeping the frame covered");
            }
            track = i;
        }
        if (track < 0) {
            throw new IOException("No video track");
        }
        return track;
    }
}
