package com.example.audio;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.util.Log;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import com.example.vision.modesty.SafaaModelStores;
import com.example.vision.modesty.VerifiedModelStore;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** All session loading, inference and disposal run on this single process-wide thread. */
public class MusiclessModelHolder {
    private static final MusiclessModelHolder INSTANCE = new MusiclessModelHolder();

    public static MusiclessModelHolder get() {
        return INSTANCE;
    }

    final ScheduledThreadPoolExecutor executor;

    private MusiclessModelHolder() {
        this(new ScheduledThreadPoolExecutor(1, r -> new Thread(r, "Musicless-ORT")));
    }

    MusiclessModelHolder(ScheduledThreadPoolExecutor executor) {
        this.executor = executor;
    }

    OrtSession vocals, accompaniment;
    private int users, epoch;
    private final java.util.concurrent.atomic.AtomicInteger playbackWork =
            new java.util.concurrent.atomic.AtomicInteger();
    private long loadMs;

    /** Live music suppression weight in Sawn's linear Wiener mask: (v + 5e-11) / (v + w * a + 1e-10). */
    public static volatile float musicWeight = 2.15f;
    public static volatile float suppressionExponent = 2.0f;
    public static volatile boolean preferMdxNet = false;

    public static void setMusicWeight(float weight) {
        if (Float.isFinite(weight) && weight >= 1.0f && weight <= 5.0f) {
            musicWeight = weight;
        }
    }

    public static float applyLinearWienerMask(float vocalMag, float musicMag, float weight) {
        float safeWeight = Float.isFinite(weight) && weight >= 1.0f && weight <= 5.0f ? weight : 2.15f;
        float v = Math.max(0f, vocalMag);
        float m = Math.max(0f, musicMag);
        return (v + 5e-11f) / (v + safeWeight * m + 1e-10f);
    }

    public static void setSuppressionExponent(float exponent) {
        if (Float.isFinite(exponent) && exponent >= 1.0f && exponent <= 4.0f) {
            suppressionExponent = exponent;
        }
    }

    public static void closeSessions() {
        INSTANCE.executor.execute(INSTANCE::close);
    }

    public static void preload(Context context) {
        VerifiedModelStore models = SafaaModelStores.musicless(context);
        models.start();
        if (models.getStatus() == VerifiedModelStore.Status.READY) {
            INSTANCE.executor.execute(() -> {
                try {
                    INSTANCE.load(models);
                } catch (Exception | OutOfMemoryError | LinkageError error) {
                    Log.e("Musicless", "Preload failed", error);
                }
                INSTANCE.scheduleRelease();
            });
        }
    }

    synchronized int userCount() {
        return users;
    }

    synchronized void acquire() {
        users++;
        epoch++;
    }

    synchronized void release() {
        if (users > 0) {
            users--;
        }
        scheduleRelease();
    }

    boolean hasPlaybackWork() {
        return playbackWork.get() > 0;
    }

    void execute(Runnable task, boolean export) {
        if (export) {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    if (hasPlaybackWork()) {
                        executor.schedule(this, 25, TimeUnit.MILLISECONDS);
                    } else {
                        task.run();
                    }
                }
            });
        } else {
            playbackWork.incrementAndGet();
            executor.execute(() -> {
                try {
                    task.run();
                } finally {
                    playbackWork.decrementAndGet();
                }
            });
        }
    }

    private synchronized void scheduleRelease() {
        if (users != 0) {
            return;
        }
        int token = ++epoch;
        executor.schedule(() -> {
            synchronized (this) {
                if (users == 0 && epoch == token) {
                    close();
                }
            }
        }, 2, TimeUnit.MINUTES);
    }

    public static void trimMemory(int level) {
        INSTANCE.executor.execute(() -> INSTANCE.trim(level));
    }

    synchronized void trim(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                && (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || users == 0)) {
            close();
        }
    }

    static int intraOpThreads(int processors) {
        return Math.max(1, Math.min(4, processors > 2 ? processors - 1 : processors));
    }

    long load(VerifiedModelStore models) throws Exception {
        if (vocals != null && accompaniment != null) {
            return 0;
        }
        models.awaitReady();
        long start = System.nanoTime();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(intraOpThreads(Runtime.getRuntime().availableProcessors()));
            options.setInterOpNumThreads(1);
            options.setCPUArenaAllocator(false);
            options.setMemoryPatternOptimization(false);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            options.setSymbolicDimensionValue("num_splits", 1);
            OrtEnvironment environment = OrtEnvironment.getEnvironment();
            environment.setTelemetry(false);
            vocals = environment.createSession(models.path(0), options);
            accompaniment = environment.createSession(models.path(1), options);
        } catch (Exception | OutOfMemoryError | LinkageError failure) {
            close();
            throw failure;
        }
        loadMs = (System.nanoTime() - start) / 1000000;
        Log.i("Musicless", "Model loaded ms=" + loadMs);
        return loadMs;
    }

    void close() {
        for (OrtSession session : new OrtSession[] {vocals, accompaniment}) {
            if (session != null) {
                try {
                    session.close();
                } catch (Exception failure) {
                    Log.e("Musicless", "Close failed", failure);
                }
            }
        }
        vocals = accompaniment = null;
    }
}
