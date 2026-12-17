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
    public static final int MIN_FACE_PX = 80;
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
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            options.addConfigEntry("session.set_denormal_as_zero", "1");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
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

    private int voteInternal(Frame frame, float[] box, int at, float floor) throws OrtException {
        int w = frame.width(), h = frame.height();
        float half = Math.max((box[at + 2] - box[at]) * w, (box[at + 3] - box[at + 1]) * h) * 0.75f;
        if (half * 2 / 1.5f < MIN_FACE_PX) {
            return 0;
        }
        float x0 = (box[at] + box[at + 2]) / 2 * w - half, y0 = (box[at + 1] + box[at + 3]) / 2 * h - half;
        float step = 2 * half / SIDE;
        int plane = SIDE * SIDE;
        for (int oy = 0; oy < SIDE; oy++) {
            for (int ox = 0; ox < SIDE; ox++) {
                int rgb = frame.rgb((int) (x0 + (ox + 0.5f) * step), (int) (y0 + (oy + 0.5f) * step));
                int i = oy * SIDE + ox;
                input.put(i, (rgb >> 16) & 0xFF);
                input.put(plane + i, (rgb >> 8) & 0xFF);
                input.put(2 * plane + i, rgb & 0xFF);
            }
        }
        input.rewind();
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, input, new long[] {1, 3, SIDE, SIDE});
             OrtSession.Result r = session.run(Collections.singletonMap(inputName, tensor))) {
            float[] out = ((float[][]) r.get(0).getValue())[0];
            return decide(out[0], out[1], floor);
        }
    }

    /** Softmax over the two gender logits, as a fail-closed vote (+1 male, -1 female, 0 unsure). */
    public static int decide(float female, float male, float floor) {
        float pMale = (float) (1 / (1 + Math.exp(female - male)));
        if (Math.max(pMale, 1 - pMale) < floor) {
            return 0;
        }
        return pMale >= 0.5f ? 1 : -1;
    }

    @Override
    public void close() throws OrtException {
        session.close();
    }
}
