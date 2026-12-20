package com.example.vision.modesty;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Temporal timeline of analyzed video frames for {@link CensorRenderer}:
 * - Fail-closed: any unanalyzed frame returns {@link #ALL} (full frame cover).
 * - Multi-frame gender tracking: in {@link #WOMEN} or {@link #MEN} modes, a face track must
 *   accumulate {@link #VOTE_CAP} agreeing votes without contradiction before uncovering.
 * - Associates YOLO11n-seg person boxes/outlines with the face inside their head area.
 */
public final class FaceTimeline {
    public static final float[] ALL = new float[0];
    public static final float[] NONE = new float[0];
    public static final int EVERYONE = 1, WOMEN = 2, MEN = 3;
    public static final int FACE = 0, BODY = 1, OUTLINE = 2, FRAME = 3;
    public static final long NSFW_BEFORE_US = 500_000, NSFW_AFTER_US = 1_500_000;
    public static final long KEEP_US = 30_000_000;
    public static final long SPAN_US = 300_000;
    public static final float PAD = 0.25f, BODY_PAD = 0.05f;
    public static final long RESTART_AHEAD_US = 10_000_000;
    public static final long RESTART_BEHIND_US = 3_000_000;
    public static final float MATCH_IOU = 0.3f;
    public static final long TRACK_GAP_US = 2_000_000;
    public static final int VOTE_CAP = 5;

    private final int who, style, voteCap;
    private final String sourceId;
    private final boolean nsfw, still;
    private final TreeMap<Long, Sample> samples = new TreeMap<>();
    private final Map<Integer, Track> tracks = new HashMap<>();
    private int nextTrackId;
    private final List<Track> live = new ArrayList<>();
    private long fromUs = Long.MAX_VALUE, untilUs = Long.MIN_VALUE;
    private volatile long lastDrawnUs;
    private long wantedUs = -1;
    private long pendingSeekUs = -1, seekFrameUs = -1;

    public FaceTimeline() {
        this(EVERYONE);
    }

    public FaceTimeline(int who) {
        this(who, FACE, false);
    }

    public FaceTimeline(int who, int style, boolean nsfw) {
        this(who, style, nsfw, null);
    }

    public FaceTimeline(int who, int style, boolean nsfw, String sourceId) {
        this(who, style, nsfw, sourceId, false, VOTE_CAP);
    }

    public FaceTimeline(int who, int style, boolean nsfw, String sourceId, int customVoteCap) {
        this(who, style, nsfw, sourceId, false, Math.max(1, customVoteCap));
    }

    public static FaceTimeline forStill(int who, int style, boolean nsfw) {
        return new FaceTimeline(who, style, nsfw, null, true, 1);
    }

    private FaceTimeline(int who, int style, boolean nsfw, String sourceId, boolean still, int voteCap) {
        this.sourceId = sourceId;
        this.who = who;
        this.style = style;
        this.nsfw = nsfw;
        this.still = still;
        this.voteCap = Math.max(1, voteCap);
    }

    public synchronized void observeSeek(long targetUs) {
        pendingSeekUs = targetUs;
        seekFrameUs = -1;
        wantedUs = -1;
    }

    synchronized float[] coversSeekFrame(long timeUs, byte[] grid, int w, int h) {
        if (pendingSeekUs >= 0 && Math.abs(timeUs - pendingSeekUs) <= SPAN_US) {
            pendingSeekUs = -1;
            seekFrameUs = timeUs;
            if (!analyzed(timeUs)) {
                wantedUs = timeUs;
            }
        }
        return coversAt(timeUs, grid, w, h);
    }

    public boolean matches(Object token) {
        return sourceId != null
                && token instanceof ModestySource.Token
                && sourceId.equals(((ModestySource.Token) token).getId());
    }

    public boolean wantsFaces() {
        return who != 0;
    }

    public boolean wantsPeople() {
        return who != 0 && style != FACE;
    }

    public boolean wantsNsfw() {
        return nsfw;
    }

    public boolean wantsVotes() {
        return who == WOMEN || who == MEN;
    }

    public boolean usesMask() {
        return who != 0 && style == OUTLINE;
    }

    public synchronized void restart(long startUs) {
        restartAnalysis(startUs);
        wantedUs = -1;
    }

    synchronized void restartAnalysis(long startUs) {
        samples.clear();
        tracks.clear();
        live.clear();
        fromUs = startUs;
        untilUs = startUs - 1;
    }

    public synchronized void cut() {
        live.clear();
    }

    public synchronized int[] add(long timeUs, float[] boxes) {
        return add(timeUs, boxes, Collections.<PersonDetector.Person>emptyList(), false);
    }

    public synchronized int[] add(long timeUs, float[] boxes, List<PersonDetector.Person> people, boolean flagged) {
        return add(timeUs, boxes, people, flagged, NONE);
    }

    public synchronized int[] add(
            long timeUs,
            float[] boxes,
            List<PersonDetector.Person> people,
            boolean flagged,
            float[] forcedCoverBoxes) {
        if (!samples.isEmpty() && timeUs - untilUs > 2 * SPAN_US) {
            restart(timeUs);
        }
        long prunedThroughUs = Long.MIN_VALUE;
        while (!samples.isEmpty() && samples.firstKey() < lastDrawnUs - KEEP_US) {
            prunedThroughUs = samples.pollFirstEntry().getKey();
        }
        for (int i = live.size() - 1; i >= 0; i--) {
            if (timeUs - live.get(i).lastUs > TRACK_GAP_US) {
                live.remove(i);
            }
        }
        if (prunedThroughUs != Long.MIN_VALUE) {
            Set<Integer> retained = new HashSet<>();
            for (Sample sample : samples.values()) {
                for (int id : sample.tracks) {
                    retained.add(id);
                }
            }
            for (Track track : live) {
                retained.add(track.id);
            }
            tracks.keySet().retainAll(retained);
        }
        int n = boxes.length / 4;
        int[] ids = new int[n];
        List<Track> taken = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Track best = null;
            float bestIou = MATCH_IOU;
            for (Track t : live) {
                float iou = iou(boxes, 4 * i, t.box);
                if (iou >= bestIou && !taken.contains(t)) {
                    best = t;
                    bestIou = iou;
                }
            }
            if (best == null) {
                best = new Track(nextTrackId++);
                tracks.put(best.id, best);
                live.add(best);
            }
            taken.add(best);
            best.box = new float[] {boxes[4 * i], boxes[4 * i + 1], boxes[4 * i + 2], boxes[4 * i + 3]};
            best.lastUs = timeUs;
            best.faceIndex = i;
            ids[i] = best.id;
        }
        if (samples.isEmpty()) {
            fromUs = timeUs;
        }
        float[] forced = forcedCoverBoxes == null ? NONE : forcedCoverBoxes;
        int[] personOwners = owners(people, boxes);
        // Preserve spared male body continuity across brief head turns when no forced female cue overlaps
        if (who == WOMEN) {
            for (int p = 0; p < people.size(); p++) {
                if (personOwners[p] != -1) {
                    continue;
                }
                float[] pb = people.get(p).box;
                if (overlapsAnyBox(pb, forced)) {
                    continue;
                }
                for (Track t : live) {
                    if (!spared(t) || timeUs - t.lastUs > 1_200_000L) {
                        continue;
                    }
                    float mid = (pb[0] + pb[2]) / 2f;
                    float half = 0.35f * (pb[2] - pb[0]);
                    float cx = (t.box[0] + t.box[2]) / 2f;
                    float cy = (t.box[1] + t.box[3]) / 2f;
                    if (Math.abs(cx - mid) <= half && cy >= pb[1] && cy <= pb[1] + 0.50f * (pb[3] - pb[1])) {
                        personOwners[p] = -100 - t.id;
                        break;
                    }
                }
            }
        }
        samples.put(timeUs, new Sample(boxes, ids, people, personOwners, flagged, forced));
        if (prunedThroughUs != Long.MIN_VALUE) {
            long lookbackUs = nsfw ? NSFW_AFTER_US : SPAN_US;
            fromUs = Math.max(samples.firstKey(), prunedThroughUs + lookbackUs + 1);
        }
        if (timeUs > untilUs) {
            untilUs = timeUs;
        }
        return ids;
    }

    public static int[] owners(List<PersonDetector.Person> people, float[] faces) {
        int n = faces.length / 4;
        boolean[][] in = new boolean[people.size()][n];
        int[] bodiesOf = new int[n];
        for (int p = 0; p < people.size(); p++) {
            float[] b = people.get(p).box;
            float mid = (b[0] + b[2]) / 2, half = 0.3f * (b[2] - b[0]);
            for (int i = 0; i < n; i++) {
                float cx = (faces[4 * i] + faces[4 * i + 2]) / 2;
                float cy = (faces[4 * i + 1] + faces[4 * i + 3]) / 2;
                in[p][i] = Math.abs(cx - mid) <= half && cy >= b[1] && cy <= b[1] + 0.45f * (b[3] - b[1]);
                if (in[p][i]) {
                    bodiesOf[i]++;
                }
            }
        }
        int[] owners = new int[people.size()];
        for (int p = 0; p < owners.length; p++) {
            owners[p] = -1;
            for (int i = 0; i < n; i++) {
                if (!in[p][i]) {
                    continue;
                }
                if (owners[p] != -1 || bodiesOf[i] > 1) {
                    owners[p] = -2;
                    break;
                }
                owners[p] = i;
            }
            if (owners[p] == -2) {
                owners[p] = -1;
            }
        }
        return owners;
    }

    private boolean covered(Sample sample, int face) {
        if (who == 0) {
            return false;
        }
        if (face <= -100) {
            int trackId = -100 - face;
            Track t = tracks.get(trackId);
            return !spared(t);
        }
        return face < 0 || !sample.agreed[face] || !spared(tracks.get(sample.tracks[face]));
    }

    private static boolean overlapsAnyBox(float[] target, float[] flatBoxes) {
        if (flatBoxes == null || flatBoxes.length < 4) {
            return false;
        }
        for (int i = 0; i + 3 < flatBoxes.length; i += 4) {
            if (target[0] <= flatBoxes[i + 2] && flatBoxes[i] <= target[2]
                    && target[1] <= flatBoxes[i + 3] && flatBoxes[i + 1] <= target[3]) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean wantsVote(int track) {
        Track t = tracks.get(track);
        return wantsVotes() && t != null && !t.contested;
    }

    /** +1 male, -1 female, 0 unreadable. Unreadable stays covered without vetoing track. */
    public synchronized void vote(int track, int vote) {
        if (vote == 0 || !wantsVote(track)) {
            return;
        }
        Track t = tracks.get(track);
        if (t == null) {
            return;
        }
        if (vote != sparedVote()) {
            t.contested = true;
            return;
        }
        Sample sample = samples.get(t.lastUs);
        if (sample != null && !sample.agreed[t.faceIndex]) {
            sample.agreed[t.faceIndex] = true;
            if (t.agreed < voteCap) {
                t.agreed++;
            }
        }
    }

    private int sparedVote() {
        return who == WOMEN ? 1 : -1;
    }

    private boolean spared(Track t) {
        return t != null && !t.contested && t.agreed >= (still ? 1 : voteCap);
    }

    public synchronized float[] boxesAt(long timeUs) {
        return boxesAt(timeUs, true);
    }

    private float[] boxesAt(long timeUs, boolean drawing) {
        if (drawing) {
            lastDrawnUs = timeUs;
        }
        if (!windowCovers(timeUs)) {
            if (drawing && ((fromUs != Long.MAX_VALUE && timeUs < fromUs - RESTART_BEHIND_US)
                    || (untilUs == Long.MIN_VALUE
                            ? timeUs > RESTART_AHEAD_US
                            : timeUs > untilUs + RESTART_AHEAD_US))) {
                wantedUs = timeUs;
            }
            return ALL;
        }
        if (nsfw) {
            for (Sample s : samples.subMap(timeUs - NSFW_AFTER_US, true, timeUs + NSFW_BEFORE_US, true).values()) {
                if (s.flagged) {
                    return ALL;
                }
            }
        }
        List<float[]> out = new ArrayList<>();
        for (Sample s : samples.subMap(timeUs - SPAN_US, true, timeUs + SPAN_US, true).values()) {
            if (who != 0 && s.forcedCoverBoxes.length >= 4) {
                if (style == FRAME) {
                    return ALL;
                }
                for (int i = 0; i + 3 < s.forcedCoverBoxes.length; i += 4) {
                    merge(out, pad(s.forcedCoverBoxes, i, PAD));
                }
            }
            float[] b = s.boxes;
            for (int i = 0; i + 3 < b.length; i += 4) {
                if (!covered(s, i / 4)) {
                    continue;
                }
                if (style == FRAME) {
                    return ALL;
                }
                merge(out, pad(b, i, PAD));
            }
            if (style != BODY && style != FRAME) {
                continue;
            }
            for (int p = 0; p < s.people.size(); p++) {
                if (!covered(s, s.owners[p])) {
                    continue;
                }
                if (style == FRAME) {
                    return ALL;
                }
                merge(out, pad(s.people.get(p).box, 0, BODY_PAD));
            }
        }
        if (out.isEmpty()) {
            return NONE;
        }
        float[] result = new float[4 * out.size()];
        for (int i = 0; i < out.size(); i++) {
            System.arraycopy(out.get(i), 0, result, 4 * i, 4);
        }
        return result;
    }

    public synchronized float[] coversAt(long timeUs, byte[] grid, int w, int h) {
        return coversAt(timeUs, grid, w, h, true);
    }

    public synchronized float[] coversAt(long timeUs, byte[] grid, int w, int h, boolean drawing) {
        float[] boxes = boxesAt(timeUs, drawing);
        if (boxes != ALL && usesMask() && grid != null) {
            maskAt(timeUs, grid, w, h);
        }
        return boxes;
    }

    public synchronized boolean maskAt(long timeUs, byte[] grid, int w, int h) {
        java.util.Arrays.fill(grid, (byte) 0);
        boolean any = false;
        for (Sample s : samples.subMap(timeUs - SPAN_US, true, timeUs + SPAN_US, true).values()) {
            for (int p = 0; p < s.people.size(); p++) {
                if (!covered(s, s.owners[p])) {
                    continue;
                }
                PersonDetector.Person person = s.people.get(p);
                float[] b = person.box;
                int gx1 = Math.max(0, (int) (b[0] * w)), gx2 = Math.min(w - 1, (int) (b[2] * w));
                int gy1 = Math.max(0, (int) (b[1] * h)), gy2 = Math.min(h - 1, (int) (b[3] * h));
                boolean drawn = false;
                for (int gy = gy1; gy <= gy2; gy++) {
                    int my = Math.min(person.maskH - 1,
                            Math.max(0, (int) (((gy + 0.5f) / h - b[1]) / (b[3] - b[1]) * person.maskH)));
                    for (int gx = gx1; gx <= gx2; gx++) {
                        int mx = Math.min(person.maskW - 1,
                                Math.max(0, (int) (((gx + 0.5f) / w - b[0]) / (b[2] - b[0]) * person.maskW)));
                        if (!person.mask[my * person.maskW + mx]) {
                            continue;
                        }
                        drawn = true;
                        for (int dy = Math.max(0, gy - 1); dy <= Math.min(h - 1, gy + 1); dy++) {
                            for (int dx = Math.max(0, gx - 1); dx <= Math.min(w - 1, gx + 1); dx++) {
                                grid[dy * w + dx] = 1;
                            }
                        }
                    }
                }
                if (!drawn) {
                    for (int gy = gy1; gy <= gy2; gy++) {
                        java.util.Arrays.fill(grid, gy * w + gx1, gy * w + gx2 + 1, (byte) 1);
                    }
                }
                any |= gx1 <= gx2 && gy1 <= gy2;
            }
        }
        return any;
    }

    private static float[] pad(float[] b, int i, float pad) {
        float w = b[i + 2] - b[i], h = b[i + 3] - b[i + 1];
        return new float[] {
                Math.max(0f, b[i] - w * pad),
                Math.max(0f, b[i + 1] - h * pad),
                Math.min(1f, b[i + 2] + w * pad),
                Math.min(1f, b[i + 3] + h * pad)};
    }

    private static void merge(List<float[]> boxes, float[] box) {
        for (int i = 0; i < boxes.size(); i++) {
            float[] o = boxes.get(i);
            if (box[0] <= o[2] && o[0] <= box[2] && box[1] <= o[3] && o[1] <= box[3]) {
                boxes.remove(i);
                merge(boxes, new float[] {
                        Math.min(box[0], o[0]),
                        Math.min(box[1], o[1]),
                        Math.max(box[2], o[2]),
                        Math.max(box[3], o[3])});
                return;
            }
        }
        boxes.add(box);
    }

    private static float iou(float[] a, int at, float[] b) {
        float ix = Math.max(0, Math.min(a[at + 2], b[2]) - Math.max(a[at], b[0]));
        float iy = Math.max(0, Math.min(a[at + 3], b[3]) - Math.max(a[at + 1], b[1]));
        float inter = ix * iy;
        float union = (a[at + 2] - a[at]) * (a[at + 3] - a[at + 1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter;
        return union > 0 ? inter / union : 0;
    }

    long lastDrawnUs() {
        return lastDrawnUs;
    }

    synchronized long takeWanted() {
        long t = wantedUs;
        wantedUs = -1;
        return t;
    }

    synchronized long untilUs() {
        return untilUs;
    }

    public synchronized boolean readyForPlayback(long positionUs, boolean seek) {
        return windowCovers(seek && seekFrameUs >= 0 ? seekFrameUs : positionUs);
    }

    private boolean windowCovers(long timeUs) {
        return !samples.isEmpty() && timeUs >= fromUs && timeUs <= untilUs - (nsfw && !still ? NSFW_BEFORE_US : 0);
    }

    public synchronized boolean analyzed(long timeUs) {
        return timeUs >= fromUs && timeUs <= untilUs;
    }

    private static final class Sample {
        final float[] boxes;
        final int[] tracks;
        final List<PersonDetector.Person> people;
        final int[] owners;
        final boolean[] agreed;
        final boolean flagged;
        final float[] forcedCoverBoxes;

        Sample(float[] boxes, int[] tracks, List<PersonDetector.Person> people, int[] owners, boolean flagged, float[] forcedCoverBoxes) {
            this.boxes = boxes;
            this.tracks = tracks;
            this.people = people;
            this.owners = owners;
            this.agreed = new boolean[tracks.length];
            this.flagged = flagged;
            this.forcedCoverBoxes = forcedCoverBoxes == null ? NONE : forcedCoverBoxes;
        }
    }

    private static final class Track {
        final int id;
        float[] box;
        long lastUs;
        int agreed, faceIndex;
        boolean contested;

        Track(int id) {
            this.id = id;
        }
    }
}
