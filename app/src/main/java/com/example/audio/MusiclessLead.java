package com.example.audio;

/** Playback-thread hysteresis for finished PCM, not compressed source data. */
public final class MusiclessLead {
    private static final long LOW_US = 100_000;
    private static final long START_US = 1_000_000;
    private static final long RESUME_US = 2_500_000;
    public boolean holding;
    private boolean started;

    public boolean update(long availableUs, boolean canStart, boolean finishing, float speed) {
        final boolean next;
        if (finishing) {
            next = false;
        } else if (holding || !started) {
            next = !canStart || availableUs < (started ? RESUME_US : START_US);
        } else {
            next = availableUs < LOW_US * speed;
        }
        boolean changed = next != holding;
        holding = next;
        started |= !holding;
        return changed;
    }

    public void reset() {
        holding = false;
        started = false;
    }
}
