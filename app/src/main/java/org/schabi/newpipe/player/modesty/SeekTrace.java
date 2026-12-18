package org.schabi.newpipe.player.modesty;

import android.util.Log;

/** Opt-in seek stage timestamps: adb shell setprop log.tag.Modesty DEBUG. */
final class SeekTrace {
    private static final String TAG = "Modesty";
    final long targetUs;
    private final long id = System.nanoTime();
    private boolean decoded, inferred, ready;
    private volatile boolean drawn;

    SeekTrace(long targetUs) {
        this.targetUs = targetUs;
        log("observed", targetUs);
    }

    void log(String stage, long pts) {
        if (!drawn) Log.d(TAG, "seek id=" + id + " " + stage + " pts=" + pts);
    }

    void decoded(long pts) {
        if (!decoded && pts >= targetUs) {
            decoded = true;
            log("decoded", pts);
        }
    }

    void inferred(long pts) {
        if (!inferred && pts >= targetUs) {
            inferred = true;
            log("inferred", pts);
        }
    }

    synchronized void ready(long pts) {
        if (!ready) {
            ready = true;
            log("ready", pts);
        }
    }

    boolean isDrawn() { return drawn; }

    void drawn(long pts) {
        if (!drawn && Math.abs(pts - targetUs) <= 500_000) {
            ready(pts);
            log("drawn", pts);
            drawn = true;
        }
    }
}
