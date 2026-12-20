package com.example.vision.modesty;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Parses the chunk index (sidx) at the head of a YouTube DASH MP4 stream so Modesty analysis
 * fetches only the keyframe chunks near the current playback position.
 */
public final class DashIndex {
    public final int headerBytes;
    private final long[] offsets;
    private final long[] startUs;

    public static final class Run {
        public final long offset;
        public final long length;
        public final long originUs;
        public final long endUs;

        Run(long offset, long length, long originUs, long endUs) {
            this.offset = offset;
            this.length = length;
            this.originUs = originUs;
            this.endUs = endUs;
        }
    }

    private DashIndex(int headerBytes, long[] offsets, long[] startUs) {
        this.headerBytes = headerBytes;
        this.offsets = offsets;
        this.startUs = startUs;
    }

    public static DashIndex parse(byte[] head) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(head);
        int at = 0;
        while (at + 8 <= head.length) {
            long size = b.getInt(at) & 0xffffffffL;
            int type = b.getInt(at + 4);
            int header = 8;
            if (size == 1) {
                if (head.length - at < 16) {
                    throw new IOException("box cut short");
                }
                size = b.getLong(at + 8);
                header = 16;
            }
            if (size < header || size > head.length - at) {
                throw new IOException("bad box at " + at);
            }
            if (type == 0x73696478) { // "sidx"
                if (at + size > head.length) {
                    throw new IOException("sidx cut short");
                }
                return parseSidx(b, at, (int) size, header);
            }
            at += size;
        }
        throw new IOException("no sidx");
    }

    private static DashIndex parseSidx(ByteBuffer b, int at, int size, int header) throws IOException {
        int p = at + header;
        if (size - header < 24) {
            throw new IOException("sidx cut short");
        }
        int version = b.get(p) & 0xff;
        if (version > 1 || (version == 1 && size - header < 32)) {
            throw new IOException("unsupported sidx");
        }
        long timescale = b.getInt(p + 8) & 0xffffffffL;
        long time, first;
        if (version == 0) {
            time = b.getInt(p + 12) & 0xffffffffL;
            first = b.getInt(p + 16) & 0xffffffffL;
            p += 20;
        } else {
            time = b.getLong(p + 12);
            first = b.getLong(p + 20);
            p += 28;
        }
        int count = b.getShort(p + 2) & 0xffff;
        p += 4;
        if (timescale == 0 || count == 0 || count > (at + size - p) / 12
                || time < 0 || first < 0 || first > Long.MAX_VALUE - at - size) {
            throw new IOException("empty sidx");
        }
        long[] offsets = new long[count + 1];
        long[] startUs = new long[count + 1];
        long offset = at + size + first;
        for (int i = 0; i < count; i++, p += 12) {
            int reference = b.getInt(p);
            long duration = b.getInt(p + 4) & 0xffffffffL;
            if (reference <= 0 || duration == 0 || offset > Long.MAX_VALUE - reference
                    || time > Long.MAX_VALUE / 1_000_000L - duration) {
                throw new IOException("nested sidx");
            }
            offsets[i] = offset;
            startUs[i] = time * 1_000_000L / timescale;
            offset += reference;
            time += duration;
        }
        offsets[count] = offset;
        startUs[count] = time * 1_000_000L / timescale;
        return new DashIndex(at, offsets, startUs);
    }

    public long durationUs() {
        return startUs[startUs.length - 1];
    }

    public Run run(long fromUs, long toUs) {
        int last = startUs.length - 2;
        int first = 0;
        while (first < last && startUs[first + 1] <= fromUs) {
            first++;
        }
        int end = first;
        while (end < last && startUs[end + 1] < toUs) {
            end++;
        }
        return new Run(offsets[first], offsets[end + 1] - offsets[first], startUs[first], startUs[end + 1]);
    }
}
