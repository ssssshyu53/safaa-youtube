package com.example.audio;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;

/** Main-thread hold notifications; owner tokens prevent released sinks clearing a new player's hold. */
public final class MusiclessHold {
    public interface Listener {
        void changed(boolean holding);
        default void slow() { }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Listener> LISTENERS = new ArrayList<>();
    private static Object owner;
    private static boolean holding;

    private MusiclessHold() { }

    public static void addListener(Listener listener) {
        MAIN.post(() -> {
            if (!LISTENERS.contains(listener)) {
                LISTENERS.add(listener);
            }
            listener.changed(holding);
        });
    }

    public static void removeListener(Listener listener) {
        MAIN.post(() -> LISTENERS.remove(listener));
    }

    static void publishSlow(Object source) {
        MAIN.post(() -> {
            if (owner == source) {
                for (Listener listener : new ArrayList<>(LISTENERS)) {
                    listener.slow();
                }
            }
        });
    }

    static void publish(Object source, boolean value) {
        MAIN.post(() -> {
            if (!value && owner != source) {
                return;
            }
            owner = value ? source : null;
            if (holding == value) {
                return;
            }
            holding = value;
            for (Listener listener : new ArrayList<>(LISTENERS)) {
                listener.changed(value);
            }
        });
    }
}
