package com.example.vision.modesty;

import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * YouTube DASH video reader fetching only small keyframe chunk runs joined with the ftyp+moov
 * header in memory for ahead-of-playback MediaCodec analysis.
 */
final class DashSource implements FaceAnalyzer.Source {
    interface Ranges {
        byte[] get(long start, long end) throws IOException;
    }

    static final long PART_US = 10_000_000;

    private final Ranges ranges;
    private final long indexEnd;
    private DashIndex index;
    private byte[] header;
    private MediaExtractor extractor;
    private long originUs, endUs;

    DashSource(Ranges ranges, long indexEnd) {
        this.ranges = ranges;
        this.indexEnd = indexEnd;
    }

    @Override
    public MediaFormat open(long startUs) throws IOException {
        release();
        byte[] head = ranges.get(0, indexEnd);
        index = DashIndex.parse(head);
        header = Arrays.copyOf(head, index.headerBytes);
        load(startUs);
        return extractor.getTrackFormat(0);
    }

    @Override
    public void seekTo(long us) throws IOException {
        load(us);
    }

    private void load(long us) throws IOException {
        DashIndex.Run run = runAt(us);
        if (run.endUs - run.originUs > PART_US) {
            throw new IOException("Oversized DASH run");
        }
        closeExtractor();
        byte[] body = ranges.get(run.offset, run.offset + run.length - 1);
        byte[] init = header;
        extractor = new MediaExtractor();
        extractor.setDataSource(new MediaDataSource() {
            @Override
            public int readAt(long position, byte[] buffer, int offset, int size) {
                if (size == 0) {
                    return 0;
                }
                if (position < 0 || position >= getSize()) {
                    return -1;
                }
                byte[] part = position < init.length ? init : body;
                int start = (int) (position < init.length ? position : position - init.length);
                int count = Math.min(size, part.length - start);
                System.arraycopy(part, start, buffer, offset, count);
                return count;
            }

            @Override
            public long getSize() {
                return (long) init.length + body.length;
            }

            @Override
            public void close() { }
        });
        String[] mimes = new String[extractor.getTrackCount()];
        for (int i = 0; i < mimes.length; i++) {
            mimes[i] = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
        }
        if (FaceAnalyzer.videoTrack(mimes) != 0) {
            throw new IOException("Unexpected DASH video track");
        }
        extractor.selectTrack(0);
        if (extractor.getSampleTime() != 0) {
            throw new IOException("Unexpected DASH start time");
        }
        originUs = run.originUs;
        endUs = run.endUs;
        android.util.Log.i("Modesty", "part " + originUs / 1000 + "-" + endUs / 1000
                + " ms, " + body.length / 1024 + " KB");
    }

    private DashIndex.Run runAt(long us) {
        return index.run(us, us + 1);
    }

    @Override
    public boolean canReadThrough(long horizonUs) {
        return extractor.getSampleTime() >= 0
                || endUs == index.durationUs()
                || runAt(endUs).endUs <= horizonUs;
    }

    @Override
    public int read(ByteBuffer buffer) throws IOException {
        int size = extractor.readSampleData(buffer, 0);
        if (size < 0 && endUs < index.durationUs()) {
            load(endUs);
            size = extractor.readSampleData(buffer, 0);
        }
        if (size >= 0 && (timeUs() < originUs || timeUs() >= endUs)) {
            throw new IOException("DASH sample outside its run");
        }
        return size;
    }

    @Override
    public long timeUs() {
        return extractor.getSampleTime() + originUs;
    }

    @Override
    public void advance() {
        extractor.advance();
    }

    @Override
    public void release() {
        closeExtractor();
        header = null;
        index = null;
    }

    private void closeExtractor() {
        if (extractor != null) {
            extractor.release();
            extractor = null;
        }
    }
}
