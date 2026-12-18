package org.schabi.newpipe.player.modesty;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Process;
import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;

/**
 * Decodes the playing video a second time (the phone file, or a low-resolution copy of the
 * stream), ahead of playback, and records the faces in sampled frames on a {@link FaceTimeline}, with gender votes when it asks for them. Restarts where the
 * renderer needs a time it isn't heading to.
 */
final class FaceAnalyzer {
    private static final String TAG = "Modesty";
    /**
     * Sampling interval bounds; it is twice the detection time in between. At the upper bound a
     * frame is at most 250 ms from a sample, still inside {@link FaceTimeline#SPAN_US}.
     */
    static final long MIN_SAMPLE_US = 100_000, MAX_SAMPLE_US = 500_000;
    /** How far ahead of the drawn frame analysis may run before it waits. */
    static final long AHEAD_US = 60_000_000;
    /** Playback this far past the analysis: skip to this far ahead of playback instead. */
    static final long CATCH_UP_US = 1_000_000, JUMP_US = 2_000_000;
    /** Mean brightness change (0..255) on a 16x16 grid between samples that counts as a shot cut. */
    static final float CUT = 38f;

    /** Where the analyzer reads the video's encoded samples: a phone file, or a stream's chunks. */
    interface Source {
        /** Opens at the keyframe at or before {@code startUs}; returns the video track's format. */
        MediaFormat open(long startUs) throws IOException;

        void seekTo(long us) throws IOException;

        /** The next sample into {@code buffer}: its size, or -1 at the end. */
        int read(ByteBuffer buffer) throws IOException;

        default boolean canReadThrough(long horizonUs) { return true; }

        long timeUs();

        void advance();

        void release();
    }

    private final Context context;
    private final Source source;
    private final FaceTimeline timeline;
    private volatile boolean stopped, failed;
    private static final java.util.concurrent.ThreadPoolExecutor WORKER =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(), task -> new Thread(task, "FaceAnalyzer"));
    private java.util.concurrent.Future<?> task;

    FaceAnalyzer(Context context, Source source, FaceTimeline timeline) {
        this.context = context;
        this.source = source;
        this.timeline = timeline;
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
        return !stopped && !failed && task != null && !task.isDone()
                && (!(source instanceof LocalSource) || !((LocalSource) source).version.getInvalid());
    }

    private void run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        long startUs = 0;
        for (int attempt = 1; !stopped; attempt++) {
            try {
                analyze(startUs);
                return;
            } catch (InterruptedException e) {
                return; // stopped
            } catch (Exception | LinkageError e) {
                if (stopped) return;
                failed = true;
                Log.e(TAG, "analyzer failed, attempt " + attempt, e);
                if (attempt == 3) return;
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
        final LocalSource local = source instanceof LocalSource ? (LocalSource) source : null;
        try {
            while (local != null && !local.version.playerReady() && !stopped) Thread.sleep(100);
            if (stopped || (local != null && local.version.getInvalid())) return;
            ModestyFilter.models(context).awaitReady();
            if (stopped) return;
            if (timeline.wantsFaces()) yunet = new YuNet(context);
            if (timeline.wantsVotes()) voter = new GenderVoter(context);
            if (timeline.wantsPeople()) persons = new PersonDetector(context);
            if (timeline.wantsNsfw()) nsfw = new NsfwDetector(context);
            MediaFormat format = source.open(startUs);
            if (format == null) return; // Local identity was unavailable or changed.
            int rotation = format.containsKey(MediaFormat.KEY_ROTATION) ? format.getInteger(MediaFormat.KEY_ROTATION) : 0;
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();
            failed = false;
            Log.i(TAG, "analyzer start " + format.getInteger(MediaFormat.KEY_WIDTH) + "x"
                    + format.getInteger(MediaFormat.KEY_HEIGHT) + " rotation=" + rotation + " codec=" + codec.getName());

            timeline.restart(startUs);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long nextSampleUs = startUs, sampleUs = MIN_SAMPLE_US, detectUs = 0;
            long statFrames = 0, statDetectNs = 0, statVotes = 0, statPeople = 0, statFlagged = 0, statSince = System.nanoTime();
            float[] grid = null;
            long[] stageNs = new long[3]; // faces, people, scenes
            long stillUs = -1, stillSince = 0;
            boolean inputDone = false, outputDone = false;
            while (!stopped) {
                if (local != null && !local.verify(false)) return;
                long drawn = timeline.lastDrawnUs();
                long wanted = timeline.takeWanted();
                if (wanted < 0 && !outputDone && drawn > timeline.untilUs() + CATCH_UP_US) {
                    wanted = drawn + JUMP_US; // behind: what's past was shown covered anyway
                }
                if (drawn != stillUs) {
                    stillUs = drawn;
                    stillSince = System.nanoTime();
                } else if (wanted < 0 && System.nanoTime() - stillSince > 1_000_000_000L && !timeline.analyzed(drawn)) {
                    wanted = drawn; // paused on a frame playback would have reached, e.g. in a catch-up gap
                    stillSince = Long.MAX_VALUE / 2; // once per frame
                }
                SeekTrace trace = timeline.seekTrace;
                if (wanted >= 0) {
                    if (trace != null) trace.log("restart", wanted);
                    if (wanted == drawn) stillSince = Long.MAX_VALUE / 2; // already targeting this paused frame
                    long firstSampleUs = firstSampleAfterSeek(wanted, source instanceof DashSource);
                    timeline.restartAnalysis(wanted);
                    source.seekTo(firstSampleUs);
                    if (trace != null) trace.log("source", source.timeUs());
                    codec.flush();
                    grid = null;
                    nextSampleUs = firstSampleUs;
                    detectUs = 0;
                    inputDone = outputDone = false;
                    Log.i(TAG, "analyzer restart at " + wanted / 1000 + " ms (drawn " + drawn / 1000 + " ms)");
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
                if (out < 0) continue;
                long pts = info.presentationTimeUs;
                if (trace != null && info.size > 0) trace.decoded(pts);
                if (info.size > 0 && pts >= nextSampleUs) {
                    long t0 = System.nanoTime();
                    try (Image image = codec.getOutputImage(out)) {
                        Yuv frame = image != null ? new Yuv(image, rotation) : null;
                        float[] boxes = FaceTimeline.NONE;
                        List<PersonDetector.Person> people = Collections.emptyList();
                        boolean flagged = false;
                        if (frame != null) {
                            float[] g = lumaGrid(frame);
                            if (grid != null && change(grid, g) > CUT) timeline.cut();
                            grid = g;
                            long s0 = System.nanoTime();
                            if (yunet != null) boxes = yunet.detect(frame);
                            long s1 = System.nanoTime();
                            if (persons != null) people = persons.detect(frame);
                            long s2 = System.nanoTime();
                            if (nsfw != null) flagged = nsfw.fires(frame);
                            stageNs[0] += s1 - s0;
                            stageNs[1] += s2 - s1;
                            stageNs[2] += System.nanoTime() - s2;
                        } else {
                            throw new IOException("Unreadable analysis frame"); // never mark it analyzed
                        }
                        if (local != null && !local.verify(true)) return;
                        int[] ids = timeline.add(pts, boxes, people, flagged);
                        for (int i = 0; voter != null && i < ids.length; i++) {
                            if (!timeline.wantsVote(ids[i])) continue;
                            timeline.vote(ids[i], voter.vote(frame, boxes, 4 * i));
                            statVotes++;
                        }
                        statPeople += people.size();
                        if (flagged) statFlagged++;
                    }
                    if (trace != null) {
                        trace.inferred(pts);
                        if (timeline.analyzed(trace.targetUs)) trace.ready(trace.targetUs);
                    }
                    long tookUs = (System.nanoTime() - t0) / 1000;
                    detectUs = detectUs == 0 ? tookUs : (7 * detectUs + tookUs) / 8;
                    sampleUs = Math.max(MIN_SAMPLE_US, Math.min(MAX_SAMPLE_US, 2 * detectUs));
                    nextSampleUs = pts + sampleUs;
                    statDetectNs += System.nanoTime() - t0;
                    statFrames++;
                }
                codec.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    outputDone = true;
                }
                if (System.nanoTime() - statSince > 5_000_000_000L && statFrames > 0) {
                    Log.i(TAG, "analyzer samples=" + statFrames + " detectMs=" + statDetectNs / statFrames / 1_000_000
                            + " sampleMs=" + sampleUs / 1000 + " facesMs=" + stageNs[0] / statFrames / 1_000_000 + " peopleMs=" + stageNs[1] / statFrames / 1_000_000
                            + " scenesMs=" + stageNs[2] / statFrames / 1_000_000 + " votes=" + statVotes + " people=" + statPeople + " flagged=" + statFlagged
                            + " untilMs=" + timeline.untilUs() / 1000 + " drawnMs=" + timeline.lastDrawnUs() / 1000);
                    statFrames = statDetectNs = statVotes = statPeople = statFlagged = 0;
                    java.util.Arrays.fill(stageNs, 0);
                    statSince = System.nanoTime();
                }
            }
        } finally {
            timeline.restart(0);
            for (AutoCloseable model : new AutoCloseable[] {yunet, voter, persons, nsfw}) {
                try {
                    if (model != null) model.close();
                } catch (Exception ignored) { }
            }
            try {
                if (codec != null) {
                    try { codec.stop(); } catch (RuntimeException ignored) { }
                    codec.release();
                }
            } finally {
                source.release();
            }
        }
    }

    /** DASH's analysis rendition can have a different frame cadence than playback. */
    static long firstSampleAfterSeek(long targetUs, boolean dash) {
        return dash ? Math.max(0, targetUs - MIN_SAMPLE_US) : targetUs;
    }

    /** Brightness at a 16x16 grid of points, for cut detection. */
    static float[] lumaGrid(Yuv frame) {
        float[] g = new float[16 * 16];
        for (int gy = 0; gy < 16; gy++) {
            for (int gx = 0; gx < 16; gx++) {
                g[gy * 16 + gx] = frame.luma((2 * gx + 1) * frame.width / 32, (2 * gy + 1) * frame.height / 32);
            }
        }
        return g;
    }

    static float change(float[] a, float[] b) {
        float sum = 0;
        for (int i = 0; i < a.length; i++) sum += Math.abs(a[i] - b[i]);
        return sum / a.length;
    }

    /** Ambiguous pictures cannot be vouched for without matching Media3's selected track. */
    static int videoTrack(String[] mimes) throws IOException {
        int track = -1;
        for (int i = 0; i < mimes.length; i++) {
            if (mimes[i] == null || !mimes[i].startsWith("video/")) continue;
            if (track >= 0) throw new IOException("Multiple video tracks; keeping the frame covered");
            track = i;
        }
        if (track < 0) throw new IOException("No video track");
        return track;
    }

    /** A phone file. */
    static final class LocalSource implements Source {
        private final Context context;
        private final Uri uri;
        private final LocalVideoVersion version;
        private MediaExtractor extractor;
        private AssetFileDescriptor descriptor;
        private LocalVideoVersion.Identity identity;
        private long checkedNs;

        LocalSource(Context context, Uri uri, LocalVideoVersion version) {
            this.context = context;
            this.uri = uri;
            this.version = version;
        }

        @Override
        public MediaFormat open(long startUs) throws IOException {
            release();
            try {
                descriptor = LocalVideoVersion.open(context, uri);
            } catch (IOException | RuntimeException e) {
                version.verify(null);
                return null;
            }
            identity = descriptor == null ? null : LocalVideoVersion.identity(context, uri, descriptor);
            if (!version.verify(identity) || !verify(true)) return null;
            extractor = new MediaExtractor();
            if (descriptor.getDeclaredLength() < 0) {
                extractor.setDataSource(descriptor.getFileDescriptor());
            } else {
                extractor.setDataSource(descriptor.getFileDescriptor(), descriptor.getStartOffset(),
                        descriptor.getDeclaredLength());
            }
            String[] mimes = new String[extractor.getTrackCount()];
            for (int i = 0; i < mimes.length; i++) mimes[i] = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            int track = videoTrack(mimes);
            extractor.selectTrack(track);
            seekTo(startUs);
            return extractor.getTrackFormat(track);
        }

        boolean verify(boolean force) {
            if (version.getInvalid()) return false;
            final long now = System.nanoTime();
            if (!force && now - checkedNs < 250_000_000L) return true;
            checkedNs = now;
            return version.verify(LocalVideoVersion.stillAtUri(context, uri, descriptor, identity) ? identity : null);
        }

        @Override
        public void seekTo(long us) {
            extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        }

        @Override
        public int read(ByteBuffer buffer) {
            return extractor.readSampleData(buffer, 0);
        }

        @Override
        public long timeUs() {
            return extractor.getSampleTime();
        }

        @Override
        public void advance() {
            extractor.advance();
        }

        @Override
        public void release() {
            try {
                if (extractor != null) {
                    extractor.release();
                    extractor = null;
                }
            } finally {
                if (descriptor != null) {
                    try { descriptor.close(); } catch (IOException ignored) { }
                    descriptor = null;
                }
            }
        }
    }
}
