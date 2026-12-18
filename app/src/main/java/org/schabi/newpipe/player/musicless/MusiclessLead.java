package org.schabi.newpipe.player.musicless;

/** Playback-thread hysteresis for finished PCM, not compressed source data. */
final class MusiclessLead {
    private static final long LOW_US = 100_000;
    private static final long START_US = 1_000_000;
    private static final long RESUME_US = 2_500_000;
    boolean holding;
    private boolean started;

    boolean update(long availableUs, boolean canStart, boolean finishing, float speed) {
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

    void reset() {
        holding = false;
        started = false;
    }
}
