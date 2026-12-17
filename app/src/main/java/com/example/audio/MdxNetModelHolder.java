package com.example.audio;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.util.Log;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import com.example.vision.modesty.SafaaModelStores;
import com.example.vision.modesty.VerifiedModelStore;
import java.util.Collections;

/**
 * Shared ONNX Runtime session holder for {@code UVR_MDXNET_1_9703.onnx} (28.3 MB high-accuracy
 * on-device vocal separator). Reuses {@link MusiclessModelHolder}'s single ORT worker thread to avoid
 * CPU contention when users switch between playback and offline downloads.
 */
public final class MdxNetModelHolder {
    private static final MdxNetModelHolder INSTANCE = new MdxNetModelHolder();

    public static MdxNetModelHolder get() {
        return INSTANCE;
    }

    OrtSession session;
    String inputName;
    private long loadMs;

    private MdxNetModelHolder() {
    }

    public static void preload(Context context) {
        VerifiedModelStore models = SafaaModelStores.mdxNet(context);
        models.start();
        if (models.getStatus() == VerifiedModelStore.Status.READY) {
            MusiclessModelHolder.get().executor.execute(() -> {
                try {
                    INSTANCE.load(models);
                } catch (Exception | OutOfMemoryError | LinkageError error) {
                    Log.e("MdxNet", "Preload failed", error);
                }
            });
        }
    }

    synchronized long load(VerifiedModelStore models) throws Exception {
        if (session != null) {
            return 0;
        }
        models.awaitReady();
        long start = System.nanoTime();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            int threads = Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
            options.setIntraOpNumThreads(threads);
            options.setInterOpNumThreads(1);
            options.setCPUArenaAllocator(false);
            options.setMemoryPatternOptimization(false);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            options.addConfigEntry("session.set_denormal_as_zero", "1");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            try {
                options.addXnnpack(Collections.singletonMap("intra_op_num_threads", String.valueOf(threads)));
            } catch (Throwable ignored) {
                // Fall back to default ORT CPU EP on older kernels/devices.
            }
            OrtEnvironment environment = OrtEnvironment.getEnvironment();
            environment.setTelemetry(false);
            session = environment.createSession(models.path(0), options);
            inputName = session.getInputNames().iterator().next();
        } catch (Exception | OutOfMemoryError | LinkageError failure) {
            close();
            throw failure;
        }
        loadMs = (System.nanoTime() - start) / 1_000_000L;
        Log.i("MdxNet", "UVR_MDXNET_1_9703 loaded in " + loadMs + "ms");
        return loadMs;
    }

    public synchronized void close() {
        if (session != null) {
            try {
                session.close();
            } catch (Exception ignored) {
            }
            session = null;
            inputName = null;
        }
    }

    public static void onTrimMemory(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                && MusiclessModelHolder.get().userCount() == 0) {
            MusiclessModelHolder.get().executor.execute(INSTANCE::close);
        }
    }
}
