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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * YuNet (OpenCV Zoo, MIT) face detector on ONNX Runtime: fixed [1,3,640,640] BGR 0..255 input
 * with the frame scaled to 640 on its long side, top-left on a black canvas.
 */
public final class YuNet implements AutoCloseable {
    public static final int SIDE = 640;
    public static final float SCORE = 0.6f, ENSEMBLE_SCORE = 0.44f, NMS_IOU = 0.3f;
    private static final int[] STRIDES = {8, 16, 32};

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final FloatBuffer input = ByteBuffer.allocateDirect(3 * SIDE * SIDE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private int contentW, contentH;

    public YuNet(Context context) throws IOException, OrtException {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            session = env.createSession(SafaaModelStores.modesty(context).pathByName("yunet.onnx"), options);
        }
    }

    public YuNet(byte[] modelBytes) throws OrtException {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            session = env.createSession(modelBytes, options);
        }
    }

    /** Faces in an upright frame, normalized to it, best first: x1,y1,x2,y2 each. */
    public float[] detect(Frame frame) throws OrtException {
        return detect(frame, SCORE);
    }

    public float[] detect(Frame frame, float minScore) throws OrtException {
        fill(frame);
        return run(minScore);
    }

    float[] detect(float[] canvasNchw, int w, int h) throws OrtException {
        input.clear();
        input.put(canvasNchw);
        contentW = w;
        contentH = h;
        return run(SCORE);
    }

    private float[] run(float minScore) throws OrtException {
        input.rewind();
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, input, new long[] {1, 3, SIDE, SIDE});
             OrtSession.Result r = session.run(Collections.singletonMap("input", tensor))) {
            float[][] cls = new float[3][], obj = new float[3][], box = new float[3][];
            for (int s = 0; s < 3; s++) {
                cls[s] = floats(r, "cls_" + STRIDES[s]);
                obj[s] = floats(r, "obj_" + STRIDES[s]);
                box[s] = floats(r, "bbox_" + STRIDES[s]);
            }
            return normalize(decode(cls, obj, box, minScore), contentW, contentH);
        }
    }

    private static float[] floats(OrtSession.Result r, String name) {
        FloatBuffer b = ((OnnxTensor) r.get(name).get()).getFloatBuffer();
        float[] out = new float[b.remaining()];
        b.get(out);
        return out;
    }

    private void fill(Frame frame) {
        int size = letterbox(frame, input, SIDE, true, contentW << 16 | contentH);
        contentW = size >>> 16;
        contentH = size & 0xFFFF;
    }

    static int letterbox(Frame frame, FloatBuffer input, int side, boolean bgr, int last) {
        float scale = (float) side / Math.max(frame.width(), frame.height());
        int w = Math.max(1, Math.round(frame.width() * scale));
        int h = Math.max(1, Math.round(frame.height() * scale));
        if ((w << 16 | h) != last) {
            for (int i = 0; i < 3 * side * side; i++) {
                input.put(i, 0f);
            }
        }
        int plane = side * side, first = bgr ? 0 : 16, last3 = bgr ? 16 : 0;
        float div = bgr ? 1f : 255f;
        for (int cy = 0; cy < h; cy++) {
            int sy = (int) (cy / scale);
            for (int cx = 0; cx < w; cx++) {
                int rgb = frame.rgb((int) (cx / scale), sy), at = cy * side + cx;
                input.put(at, ((rgb >> first) & 0xFF) / div);
                input.put(plane + at, ((rgb >> 8) & 0xFF) / div);
                input.put(2 * plane + at, ((rgb >> last3) & 0xFF) / div);
            }
        }
        return w << 16 | h;
    }

    /** YuNet's anchor-free decode then greedy NMS; boxes in canvas pixels, best score first. */
    public static List<float[]> decode(float[][] cls, float[][] obj, float[][] box) {
        return decode(cls, obj, box, SCORE);
    }

    public static List<float[]> decode(float[][] cls, float[][] obj, float[][] box, float minScore) {
        List<float[]> found = new ArrayList<>(); // score, x1, y1, x2, y2
        for (int s = 0; s < STRIDES.length; s++) {
            int stride = STRIDES[s], cols = SIDE / stride;
            for (int i = 0; i < cls[s].length; i++) {
                float score = (float) Math.sqrt(clamp01(cls[s][i]) * clamp01(obj[s][i]));
                if (score < minScore) {
                    continue;
                }
                float cx = (i % cols + box[s][4 * i]) * stride;
                float cy = (i / cols + box[s][4 * i + 1]) * stride;
                float w = (float) Math.exp(box[s][4 * i + 2]) * stride;
                float h = (float) Math.exp(box[s][4 * i + 3]) * stride;
                found.add(new float[] {score, cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2});
            }
        }
        Collections.sort(found, (a, b) -> Float.compare(b[0], a[0]));
        List<float[]> kept = new ArrayList<>();
        for (float[] f : found) {
            boolean overlaps = false;
            for (float[] k : kept) {
                overlaps |= iou(f, k) > NMS_IOU;
            }
            if (!overlaps) {
                kept.add(f);
            }
        }
        return kept;
    }

    private static float clamp01(float x) {
        return x < 0 ? 0 : Math.min(x, 1);
    }

    public static float iou(float[] a, float[] b) {
        float ix = Math.max(0, Math.min(a[3], b[3]) - Math.max(a[1], b[1]));
        float iy = Math.max(0, Math.min(a[4], b[4]) - Math.max(a[2], b[2]));
        float inter = ix * iy;
        float union = (a[3] - a[1]) * (a[4] - a[2]) + (b[3] - b[1]) * (b[4] - b[2]) - inter;
        return union > 0 ? inter / union : 0;
    }

    /** Canvas-pixel boxes to frame fractions (x1,y1,x2,y2 flat), clipped to the frame. */
    public static float[] normalize(List<float[]> boxes, int contentW, int contentH) {
        float[] out = new float[boxes.size() * 4];
        for (int i = 0; i < boxes.size(); i++) {
            float[] b = boxes.get(i);
            out[4 * i] = Math.max(0, b[1] / contentW);
            out[4 * i + 1] = Math.max(0, b[2] / contentH);
            out[4 * i + 2] = Math.min(1, b[3] / contentW);
            out[4 * i + 3] = Math.min(1, b[4] / contentH);
        }
        return out;
    }

    @Override
    public void close() throws OrtException {
        session.close();
    }
}
