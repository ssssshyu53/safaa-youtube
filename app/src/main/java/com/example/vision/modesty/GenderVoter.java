package com.example.vision.modesty;

import android.content.Context;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;

/**
 * InsightFace genderage on one face: +1 male, -1 female, 0 unreadable. Input [1,3,96,96] RGB
 * 0..255: a square of 1.5x the face's long side, centred on it, upright. Output [female, male, age].
 */
public final class GenderVoter implements AutoCloseable {
    public static final int SIDE = 96;
    public static final int MIN_FACE_PX = 24;
    public static final float VIDEO_FLOOR = 0.75f, PICTURE_FLOOR = 0.9f;

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final String inputName;
    private final FloatBuffer input = ByteBuffer.allocateDirect(3 * SIDE * SIDE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    public GenderVoter(Context context) throws IOException, OrtException {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            session = env.createSession(SafaaModelStores.modesty(context).pathByName("genderage.onnx"), options);
        }
        inputName = session.getInputNames().iterator().next();
    }

    public int vote(Frame frame, float[] box, int at) {
        return vote(frame, box, at, VIDEO_FLOOR);
    }

    public int vote(Frame frame, float[] box, int at, float floor) {
        try {
            return voteInternal(frame, box, at, floor);
        } catch (OrtException e) {
            return 0;
        }
    }

    public float predictFemaleProbability(Frame frame, float[] box, int at) {
        try {
            return predictFemaleProbabilityInternal(frame, box, at);
        } catch (OrtException e) {
            return Float.NaN;
        }
    }

    private int voteInternal(Frame frame, float[] box, int at, float floor) throws OrtException {
        float pFemale = predictFemaleProbabilityInternal(frame, box, at);
        if (Float.isNaN(pFemale)) {
            return 0;
        }
        float pMale = 1f - pFemale;
        if (Math.max(pMale, pFemale) < floor) {
            return 0;
        }
        return pMale >= 0.5f ? 1 : -1;
    }

    private float predictFemaleProbabilityInternal(Frame frame, float[] box, int at) throws OrtException {
        int w = frame.width(), h = frame.height();
        float half = Math.max((box[at + 2] - box[at]) * w, (box[at + 3] - box[at + 1]) * h) * 0.75f;
        if (half * 2 / 1.5f < MIN_FACE_PX) {
            return Float.NaN;
        }
        float x0 = (box[at] + box[at + 2]) / 2 * w - half, y0 = (box[at + 1] + box[at + 3]) / 2 * h - half;
        float step = 2 * half / SIDE;
        int plane = SIDE * SIDE;
        for (int oy = 0; oy < SIDE; oy++) {
            float sy = y0 + (oy + 0.5f) * step - 0.5f;
            int iy0 = (int) Math.floor(sy);
            float wy = sy - iy0;
            for (int ox = 0; ox < SIDE; ox++) {
                float sx = x0 + (ox + 0.5f) * step - 0.5f;
                int ix0 = (int) Math.floor(sx);
                float wx = sx - ix0;
                int c00 = frame.rgb(ix0, iy0);
                int c10 = frame.rgb(ix0 + 1, iy0);
                int c01 = frame.rgb(ix0, iy0 + 1);
                int c11 = frame.rgb(ix0 + 1, iy0 + 1);
                int i = oy * SIDE + ox;
                input.put(i, bilerp((c00 >> 16) & 0xFF, (c10 >> 16) & 0xFF, (c01 >> 16) & 0xFF, (c11 >> 16) & 0xFF, wx, wy));
                input.put(plane + i, bilerp((c00 >> 8) & 0xFF, (c10 >> 8) & 0xFF, (c01 >> 8) & 0xFF, (c11 >> 8) & 0xFF, wx, wy));
                input.put(2 * plane + i, bilerp(c00 & 0xFF, c10 & 0xFF, c01 & 0xFF, c11 & 0xFF, wx, wy));
            }
        }
        input.rewind();
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, input, new long[] {1, 3, SIDE, SIDE});
             OrtSession.Result r = session.run(Collections.singletonMap(inputName, tensor))) {
            float[] out = ((float[][]) r.get(0).getValue())[0];
            return (float) (1.0 / (1.0 + Math.exp(out[1] - out[0])));
        }
    }

    private static float bilerp(int c00, int c10, int c01, int c11, float wx, float wy) {
        float top = c00 + (c10 - c00) * wx;
        float bottom = c01 + (c11 - c01) * wx;
        return top + (bottom - top) * wy;
    }

    /** Softmax over the two gender logits, as a fail-closed vote (+1 male, -1 female, 0 unsure). */
    public static int decide(float female, float male, float floor) {
        float pMale = (float) (1 / (1 + Math.exp(female - male)));
        if (Math.max(pMale, 1 - pMale) < floor) {
            return 0;
        }
        return pMale >= 0.5f ? 1 : -1;
    }

    /**
     * Ensemble gender vote combining InsightFace GenderAge (`pFemaleInsight`, NaN if unavailable)
     * with NudeNet v3 `FACE_FEMALE` / `FACE_MALE` and overlapping female body cues.
     * Returns +1 male (spare), -1 female (cover), or 0 unsure.
     */
    public static int decideEnsemble(
            float pFemaleInsight,
            float nudeNetFemaleFaceScore,
            float nudeNetMaleFaceScore,
            boolean hasOverlappingFemaleBody,
            float maleClearFloor,
            float femaleBlockFloor) {
        if (hasOverlappingFemaleBody) {
            return -1;
        }
        if (nudeNetFemaleFaceScore >= 0.36f && nudeNetFemaleFaceScore >= nudeNetMaleFaceScore * 0.95f) {
            return -1;
        }
        if (!Float.isNaN(pFemaleInsight)) {
            // Corroborate bearded men / sheikhs in ghutra or turban so InsightFace ambiguity never blurs them
            if (nudeNetMaleFaceScore >= 0.52f && nudeNetFemaleFaceScore < 0.28f && pFemaleInsight < 0.68f) {
                return 1;
            }
            if (pFemaleInsight >= femaleBlockFloor) {
                return -1;
            }
            if ((1f - pFemaleInsight) >= maleClearFloor) {
                return 1;
            }
        } else {
            if (nudeNetMaleFaceScore >= 0.55f && nudeNetFemaleFaceScore < 0.25f) {
                return 1;
            }
            if (nudeNetFemaleFaceScore >= 0.30f) {
                return -1;
            }
        }
        return 0;
    }

    @Override
    public void close() throws OrtException {
        session.close();
    }
}
