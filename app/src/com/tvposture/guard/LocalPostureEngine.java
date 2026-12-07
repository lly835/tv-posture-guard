package com.tvposture.guard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Process;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * 100% On-TV offline YOLOv8n-Pose (320x320) ONNX inference engine + debounced posture state machine.
 * Features:
 * - Low-light auto white-balance & contrast boost
 * - Sofa-zone zoom fallback for small kids sitting far away in dim rooms
 * - 90-degree CCW/CW rotated pass for flat horizontal lying detection (with phantom overlap suppression)
 * - Configurable floor/mat proximity red line (tooCloseY, default 0.85) with sofa-adult exemption
 * - Configurable nobody-detected blackout pause with seamless timer inheritance
 * - Runs with low thread priority and 2 CPU threads so 4K TV video playback stays smooth
 */
public class LocalPostureEngine {
    private static final int INPUT_SIZE = 320;
    private static final String MODEL_ASSET = "yolo11n-pose.onnx";

    // COCO 17 keypoint indices
    private static final int NOSE = 0;
    private static final int LEFT_EYE = 1;
    private static final int RIGHT_EYE = 2;
    private static final int LEFT_EAR = 3;
    private static final int RIGHT_EAR = 4;
    private static final int LEFT_SHOULDER = 5;
    private static final int RIGHT_SHOULDER = 6;
    private static final int LEFT_ELBOW = 7;
    private static final int RIGHT_ELBOW = 8;
    private static final int LEFT_WRIST = 9;
    private static final int RIGHT_WRIST = 10;
    private static final int LEFT_HIP = 11;
    private static final int RIGHT_HIP = 12;
    private static final int LEFT_KNEE = 13;
    private static final int RIGHT_KNEE = 14;
    private static final int LEFT_ANKLE = 15;
    private static final int RIGHT_ANKLE = 16;

    private static final int[][] SKELETON_EDGES = {
            {LEFT_EYE, RIGHT_EYE}, {NOSE, LEFT_EYE}, {NOSE, RIGHT_EYE},
            {LEFT_EYE, LEFT_EAR}, {RIGHT_EYE, RIGHT_EAR},
            {LEFT_SHOULDER, RIGHT_SHOULDER},
            {LEFT_SHOULDER, LEFT_ELBOW}, {LEFT_ELBOW, LEFT_WRIST},
            {RIGHT_SHOULDER, RIGHT_ELBOW}, {RIGHT_ELBOW, RIGHT_WRIST},
            {LEFT_SHOULDER, LEFT_HIP}, {RIGHT_SHOULDER, RIGHT_HIP},
            {LEFT_HIP, RIGHT_HIP},
            {LEFT_HIP, LEFT_KNEE}, {LEFT_KNEE, LEFT_ANKLE},
            {RIGHT_HIP, RIGHT_KNEE}, {RIGHT_KNEE, RIGHT_ANKLE}
    };

    private static LocalPostureEngine instance;
    private final Context appContext;

    private OrtEnvironment ortEnv;
    private OrtSession ortSession;
    private String inputName;
    private final float[] inputFloatBuf = new float[3 * INPUT_SIZE * INPUT_SIZE];
    private final int[] pixelBuf = new int[INPUT_SIZE * INPUT_SIZE];

    private volatile boolean modelLoaded = false;
    private volatile String modelError = "";
    private volatile long loadTimeMs = 0L;

    // Debounced posture state machine
    private volatile String postureState = "idle"; // idle / good / warning / paused
    private volatile long badSinceMs = 0L;
    private volatile long nobodySinceMs = 0L;
    private volatile long goodSinceMs = 0L;
    private volatile int abnormalStreak = 0;
    private volatile boolean warned = false;
    private volatile boolean tvPausedByUs = false;

    // Stationary-person temporal EMA keypoint smoother
    private long prevSmoothTsMs = 0L;
    private float[] prevSmoothBox = null;
    private float[][] prevSmoothKpts = null;

    private volatile JSONObject lastResult = null;
    private volatile byte[] lastPreviewJpeg = null;
    private volatile byte[] lastBlackoutJpeg = null;
    private volatile String lastBlackoutSummary = "";
    private volatile String lastBlackoutTime = "";

    private static class Detection {
        float x1, y1, x2, y2, conf;
        float[][] kpts; // [17][3] -> x, y, c
        boolean fromRotated = false;
    }

    private LocalPostureEngine(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public static synchronized LocalPostureEngine getInstance(Context context) {
        if (instance == null) {
            instance = new LocalPostureEngine(context);
        }
        return instance;
    }

    public synchronized boolean ensureLoaded() {
        if (modelLoaded && ortSession != null) return true;
        try {
            long t0 = System.currentTimeMillis();
            File modelFile = ensureModelExtracted();
            if (ortEnv == null) {
                ortEnv = OrtEnvironment.getEnvironment();
            }
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            opts.setIntraOpNumThreads(2); // Keep remaining CPU cores free for smooth 4K playback
            opts.setInterOpNumThreads(1);
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            ortSession = ortEnv.createSession(modelFile.getAbsolutePath(), opts);
            inputName = ortSession.getInputNames().iterator().next();
            loadTimeMs = System.currentTimeMillis() - t0;
            modelLoaded = true;
            modelError = "";
            PostureConfigStore.getInstance(appContext).addLog("电视本机 YOLO11n-Pose 模型加载成功 (" + loadTimeMs + "ms)");
            return true;
        } catch (Throwable t) {
            modelLoaded = false;
            modelError = t.getClass().getSimpleName() + ": " + t.getMessage();
            PostureConfigStore.getInstance(appContext).addLog("电视本机 AI 模型加载失败: " + modelError);
            return false;
        }
    }

    public synchronized void unload() {
        if (ortSession != null) {
            try { ortSession.close(); } catch (Exception ignored) {}
            ortSession = null;
        }
        modelLoaded = false;
        resetStateMachine();
    }

    public void resetStateMachine() {
        badSinceMs = 0L;
        nobodySinceMs = 0L;
        goodSinceMs = 0L;
        abnormalStreak = 0;
        warned = false;
        tvPausedByUs = false;
        postureState = "idle";
        prevSmoothBox = null;
        prevSmoothKpts = null;
    }

    private File ensureModelExtracted() throws Exception {
        File oldV8 = new File(appContext.getFilesDir(), "yolov8n-pose.onnx");
        if (oldV8.exists()) oldV8.delete();
        File outFile = new File(appContext.getFilesDir(), MODEL_ASSET);
        if (outFile.exists() && outFile.length() > 1024 * 1024) {
            return outFile;
        }
        InputStream is = appContext.getAssets().open(MODEL_ASSET);
        File tmpFile = new File(appContext.getFilesDir(), MODEL_ASSET + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmpFile);
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) != -1) {
            fos.write(buf, 0, n);
        }
        fos.flush();
        fos.close();
        is.close();
        if (outFile.exists()) outFile.delete();
        if (!tmpFile.renameTo(outFile)) {
            throw new IllegalStateException("Failed to rename extracted ONNX model");
        }
        return outFile;
    }

    public synchronized JSONObject analyzeJpeg(byte[] jpegBytes, boolean applyStateMachine, boolean forceTriggerTv) throws Exception {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        if (!ensureLoaded()) {
            throw new IllegalStateException("本机模型未加载: " + modelError);
        }
        Bitmap src = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length);
        if (src == null) {
            throw new IllegalArgumentException("无法解码图片");
        }
        try {
            return analyzeBitmapLocked(src, applyStateMachine, forceTriggerTv);
        } finally {
            src.recycle();
        }
    }

    public synchronized JSONObject runBenchmark(int frames) throws Exception {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        if (!ensureLoaded()) {
            throw new IllegalStateException("本机模型未加载: " + modelError);
        }
        int count = Math.max(1, Math.min(10, frames));
        Bitmap dummy = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        dummy.eraseColor(Color.rgb(40, 48, 60));
        double sum = 0, min = Double.MAX_VALUE, max = 0;
        JSONArray perFrame = new JSONArray();
        try {
            for (int i = 0; i < count; i++) {
                double ms = runRawInferenceOnlyLocked(dummy);
                sum += ms;
                if (ms < min) min = ms;
                if (ms > max) max = ms;
                perFrame.put(round1(ms));
            }
        } finally {
            dummy.recycle();
        }

        Runtime rt = Runtime.getRuntime();
        long heapUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);

        JSONObject res = new JSONObject();
        res.put("frames", count);
        res.put("loadMs", loadTimeMs);
        res.put("avgMs", round1(sum / count));
        res.put("minMs", round1(min));
        res.put("maxMs", round1(max));
        res.put("heapUsedMb", heapUsedMb);
        res.put("perFrameMs", perFrame);
        PostureConfigStore.getInstance(appContext).addLog(
                "电视本机 AI 压测(" + count + "帧): 平均 " + res.optDouble("avgMs") + "ms (最慢 " + res.optDouble("maxMs") + "ms)");
        return res;
    }

    private double runRawInferenceOnlyLocked(Bitmap src) throws Exception {
        long t0 = System.nanoTime();
        prepareInputTensor(src);
        long[] shape = new long[]{1, 3, INPUT_SIZE, INPUT_SIZE};
        try (OnnxTensor tensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(inputFloatBuf), shape);
             OrtSession.Result out = ortSession.run(Collections.singletonMap(inputName, tensor))) {
            out.get(0).getValue();
        }
        return (System.nanoTime() - t0) / 1_000_000.0;
    }

    private float[] prepareInputTensor(Bitmap src) {
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        float scale = Math.min((float) INPUT_SIZE / srcW, (float) INPUT_SIZE / srcH);
        int newW = Math.max(1, Math.round(srcW * scale));
        int newH = Math.max(1, Math.round(srcH * scale));
        int padW = (INPUT_SIZE - newW) / 2;
        int padH = (INPUT_SIZE - newH) / 2;

        Bitmap letterbox = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(letterbox);
        canvas.drawColor(Color.rgb(114, 114, 114));
        RectF dst = new RectF(padW, padH, padW + newW, padH + newH);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(src, null, dst, p);

        letterbox.getPixels(pixelBuf, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE);
        letterbox.recycle();

        int area = INPUT_SIZE * INPUT_SIZE;
        for (int i = 0; i < area; i++) {
            int px = pixelBuf[i];
            inputFloatBuf[i] = ((px >> 16) & 0xFF) / 255.0f;
            inputFloatBuf[area + i] = ((px >> 8) & 0xFF) / 255.0f;
            inputFloatBuf[area * 2 + i] = (px & 0xFF) / 255.0f;
        }
        return new float[]{scale, padW, padH};
    }

    private List<Detection> detectPeopleLocked(Bitmap src, float confThresh, double[] outInferMs) throws Exception {
        int wImg = src.getWidth();
        int hImg = src.getHeight();
        long t0 = System.nanoTime();
        float[] lb = prepareInputTensor(src);
        float scale = lb[0];
        float padW = lb[1];
        float padH = lb[2];

        float[][] pred;
        long[] shape = new long[]{1, 3, INPUT_SIZE, INPUT_SIZE};
        try (OnnxTensor tensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(inputFloatBuf), shape);
             OrtSession.Result result = ortSession.run(Collections.singletonMap(inputName, tensor))) {
            float[][][] raw = (float[][][]) result.get(0).getValue();
            pred = raw[0];
        }
        outInferMs[0] += (System.nanoTime() - t0) / 1_000_000.0;

        List<Detection> cands = new ArrayList<>();
        int numAnchors = pred[0].length;
        for (int i = 0; i < numAnchors; i++) {
            float conf = pred[4][i];
            if (conf < confThresh) continue;
            float cx = pred[0][i];
            float cy = pred[1][i];
            float bw = pred[2][i];
            float bh = pred[3][i];

            Detection d = new Detection();
            d.conf = conf;
            d.x1 = clamp((cx - bw / 2f - padW) / scale, 0, wImg - 1);
            d.y1 = clamp((cy - bh / 2f - padH) / scale, 0, hImg - 1);
            d.x2 = clamp((cx + bw / 2f - padW) / scale, 0, wImg - 1);
            d.y2 = clamp((cy + bh / 2f - padH) / scale, 0, hImg - 1);
            d.kpts = new float[17][3];
            for (int k = 0; k < 17; k++) {
                d.kpts[k][0] = (pred[5 + k * 3][i] - padW) / scale;
                d.kpts[k][1] = (pred[5 + k * 3 + 1][i] - padH) / scale;
                d.kpts[k][2] = pred[5 + k * 3 + 2][i];
            }
            cands.add(d);
        }
        return nms(cands, 0.45f);
    }

    private List<Detection> detectInCropLocked(
            Bitmap fullImg, int cx1, int cy1, int cx2, int cy2, float confThresh, double[] inferMs) throws Exception {
        int wImg = fullImg.getWidth();
        int hImg = fullImg.getHeight();
        int cw = cx2 - cx1;
        int ch = cy2 - cy1;
        if (cw < 48 || ch < 48) return Collections.emptyList();
        Bitmap sub = Bitmap.createBitmap(fullImg, cx1, cy1, cw, ch);
        List<Detection> dets;
        try {
            dets = detectPeopleLocked(sub, confThresh, inferMs);
        } finally {
            sub.recycle();
        }
        List<Detection> out = new ArrayList<>();
        for (Detection p : dets) {
            Detection m = new Detection();
            m.conf = p.conf;
            m.x1 = clamp(cx1 + p.x1, 0, wImg - 1);
            m.y1 = clamp(cy1 + p.y1, 0, hImg - 1);
            m.x2 = clamp(cx1 + p.x2, 0, wImg - 1);
            m.y2 = clamp(cy1 + p.y2, 0, hImg - 1);
            m.kpts = new float[17][3];
            for (int k = 0; k < 17; k++) {
                m.kpts[k][0] = cx1 + p.kpts[k][0];
                m.kpts[k][1] = cy1 + p.kpts[k][1];
                m.kpts[k][2] = p.kpts[k][2];
            }
            out.add(m);
        }
        return out;
    }

    /**
     * Lightweight pure-Java Gray-World auto white balance + adaptive gamma/contrast boost for dim living rooms.
     */
    private static Bitmap enhanceLowLight(Bitmap src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int n = w * h;
        int[] px = new int[n];
        src.getPixels(px, 0, w, 0, 0, w, h);

        long sumR = 0, sumG = 0, sumB = 0;
        int step = Math.max(1, n / 4096);
        int sampled = 0;
        for (int i = 0; i < n; i += step) {
            int c = px[i];
            sumR += (c >> 16) & 0xFF;
            sumG += (c >> 8) & 0xFF;
            sumB += c & 0xFF;
            sampled++;
        }
        float avgR = (float) sumR / Math.max(1, sampled);
        float avgG = (float) sumG / Math.max(1, sampled);
        float avgB = (float) sumB / Math.max(1, sampled);
        float gray = (avgR + avgG + avgB) / 3.0f;

        float sR = gray > 2f ? clamp(gray / (avgR + 1f), 0.72f, 1.45f) : 1f;
        float sG = gray > 2f ? clamp(gray / (avgG + 1f), 0.72f, 1.45f) : 1f;
        float sB = gray > 2f ? clamp(gray / (avgB + 1f), 0.72f, 1.45f) : 1f;

        // Apply mild gamma brightening when scene is dark
        double gamma = gray < 75f ? 0.68 : (gray < 110f ? 0.82 : 0.95);
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            double v = Math.pow(i / 255.0, gamma) * 255.0;
            // Mild S-curve contrast boost
            double c = (v - 128.0) * 1.12 + 128.0;
            lut[i] = Math.max(0, Math.min(255, (int) Math.round(c)));
        }

        for (int i = 0; i < n; i++) {
            int c = px[i];
            int r = Math.min(255, (int) (((c >> 16) & 0xFF) * sR));
            int g = Math.min(255, (int) (((c >> 8) & 0xFF) * sG));
            int b = Math.min(255, (int) ((c & 0xFF) * sB));
            px[i] = 0xFF000000 | (lut[r] << 16) | (lut[g] << 8) | lut[b];
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    /**
     * Zoomed 0-deg fallback for small kids sitting on the sofa in low light (1.6x-2.0x resolution).
     */
    private List<Detection> detectSofaZoomLocked(Bitmap enh, float confThresh, double[] inferMs) throws Exception {
        int wImg = enh.getWidth();
        int hImg = enh.getHeight();
        float zoomConf = Math.max(0.24f, confThresh - 0.11f);
        int[][] crops = new int[][]{
                {Math.round(wImg * 0.06f), Math.round(hImg * 0.05f), Math.round(wImg * 0.68f), Math.round(hImg * 0.62f)},
                {Math.round(wImg * 0.44f), Math.round(hImg * 0.05f), Math.round(wImg * 0.94f), Math.round(hImg * 0.62f)}
        };
        List<Detection> found = new ArrayList<>();
        for (int[] c : crops) {
            int cw = c[2] - c[0];
            int ch = c[3] - c[1];
            if (cw < 48 || ch < 48) continue;
            Bitmap sub = Bitmap.createBitmap(enh, c[0], c[1], cw, ch);
            List<Detection> dets;
            try {
                dets = detectPeopleLocked(sub, zoomConf, inferMs);
            } finally {
                sub.recycle();
            }
            for (Detection p : dets) {
                int validKpts = 0;
                for (int k = 0; k < 17; k++) {
                    if (p.kpts[k][2] >= 0.30f) validKpts++;
                }
                if (validKpts < 3 && p.conf < 0.34f) continue;

                Detection mapped = new Detection();
                mapped.conf = p.conf;
                mapped.x1 = clamp(c[0] + p.x1, 0, wImg - 1);
                mapped.y1 = clamp(c[1] + p.y1, 0, hImg - 1);
                mapped.x2 = clamp(c[0] + p.x2, 0, wImg - 1);
                mapped.y2 = clamp(c[1] + p.y2, 0, hImg - 1);
                mapped.kpts = new float[17][3];
                for (int k = 0; k < 17; k++) {
                    mapped.kpts[k][0] = c[0] + p.kpts[k][0];
                    mapped.kpts[k][1] = c[1] + p.kpts[k][1];
                    mapped.kpts[k][2] = p.kpts[k][2];
                }
                boolean dup = false;
                for (Detection fp : found) {
                    if (iou(mapped, fp) > 0.35f) { dup = true; break; }
                }
                if (!dup) found.add(mapped);
            }
            if (!found.isEmpty()) break;
        }
        return found;
    }

    /**
     * 90-degree CCW + CW rotated fallback for completely flat horizontal lying on sofa/mat,
     * with phantom self-duplicate suppression over already-detected upright people.
     */
    private List<Detection> detectLyingRotatedLocked(
            Bitmap enh, List<Detection> existingPeople, float confThresh, double[] inferMs) throws Exception {
        int wImg = enh.getWidth();
        int hImg = enh.getHeight();
        int cx1 = Math.round(wImg * 0.10f);
        int cy1 = Math.round(hImg * 0.10f);
        int cx2 = Math.round(wImg * 0.90f);
        int cy2 = Math.round(hImg * 0.99f);
        int cw = cx2 - cx1;
        int ch = cy2 - cy1;
        if (cw < 64 || ch < 64) return Collections.emptyList();

        Bitmap crop = Bitmap.createBitmap(enh, cx1, cy1, cw, ch);
        List<Detection> found = new ArrayList<>();
        float rotConf = Math.max(0.30f, confThresh - 0.03f);

        try {
            for (int dir = 0; dir < 2; dir++) {
                boolean isCcw = (dir == 0);
                Matrix m = new Matrix();
                m.postRotate(isCcw ? 270f : 90f);
                Bitmap rot = Bitmap.createBitmap(crop, 0, 0, cw, ch, m, true);
                List<Detection> dets;
                try {
                    dets = detectPeopleLocked(rot, rotConf, inferMs);
                } finally {
                    rot.recycle();
                }

                for (Detection p : dets) {
                    float[][] corners = new float[][]{
                            {p.x1, p.y1}, {p.x2, p.y1}, {p.x2, p.y2}, {p.x1, p.y2}
                    };
                    float minX = wImg, minY = hImg, maxX = 0, maxY = 0;
                    for (float[] pt : corners) {
                        float ox = isCcw ? (cx1 + (cw - 1f) - pt[1]) : (cx1 + pt[1]);
                        float oy = isCcw ? (cy1 + pt[0]) : (cy1 + (ch - 1f) - pt[0]);
                        if (ox < minX) minX = ox;
                        if (oy < minY) minY = oy;
                        if (ox > maxX) maxX = ox;
                        if (oy > maxY) maxY = oy;
                    }
                    float bx1 = clamp(minX, 0, wImg - 1);
                    float by1 = clamp(minY, 0, hImg - 1);
                    float bx2 = clamp(maxX, 0, wImg - 1);
                    float by2 = clamp(maxY, 0, hImg - 1);
                    float bw = Math.max(1f, bx2 - bx1);
                    float bh = Math.max(1f, by2 - by1);
                    if (bw / bh < 1.05f) continue;

                    float[][] mappedKpts = new float[17][3];
                    int validKpts = 0;
                    for (int k = 0; k < 17; k++) {
                        float u = p.kpts[k][0];
                        float v = p.kpts[k][1];
                        mappedKpts[k][0] = isCcw ? (cx1 + (cw - 1f) - v) : (cx1 + v);
                        mappedKpts[k][1] = isCcw ? (cy1 + u) : (cy1 + (ch - 1f) - u);
                        mappedKpts[k][2] = p.kpts[k][2];
                        if (p.kpts[k][2] >= 0.30f) validKpts++;
                    }
                    if (validKpts < 3 && p.conf < 0.45f) continue;

                    float candCy = (by1 + by2) / 2f;
                    // Guard against horizontal sofa cushion seams in upper band
                    if (candCy < hImg * 0.45f && p.conf < Math.max(0.40f, confThresh + 0.05f) && validKpts < 6) {
                        continue;
                    }

                    Detection cand = new Detection();
                    cand.x1 = bx1; cand.y1 = by1; cand.x2 = bx2; cand.y2 = by2;
                    cand.conf = p.conf;
                    cand.kpts = mappedKpts;
                    cand.fromRotated = true;

                    boolean dupExisting = false;
                    for (Detection ep : existingPeople) {
                        float epH = Math.max(1f, ep.y2 - ep.y1);
                        if (iou(cand, ep) > 0.25f || overlapMin(cand, ep) >= 0.25f) {
                            boolean isSeparateBelow = (by1 >= ep.y1 + 0.55f * epH && by2 >= ep.y2 + 12f);
                            if (!isSeparateBelow) {
                                dupExisting = true;
                                break;
                            }
                        }
                    }
                    if (dupExisting) continue;

                    boolean dupFound = false;
                    for (Detection fp : found) {
                        if (iou(cand, fp) > 0.30f) { dupFound = true; break; }
                    }
                    if (dupFound) continue;
                    found.add(cand);
                }
            }
        } finally {
            crop.recycle();
        }
        return found;
    }

    private JSONObject analyzeBitmapLocked(Bitmap src, boolean applyStateMachine, boolean forceTriggerTv) throws Exception {
        int wImg = src.getWidth();
        int hImg = src.getHeight();
        PostureConfigStore store = PostureConfigStore.getInstance(appContext);

        float confThresh = store.getConfThresh();
        float torsoMaxDeg = store.getTorsoMaxDeg();
        float shoulderMaxDeg = store.getShoulderMaxDeg();
        float boxRatioMax = store.getBoxRatioMax();
        boolean tooCloseEnabled = store.isTooCloseEnabled();
        float tooCloseY = store.getTooCloseY();

        float rx1 = wImg * store.getRoiX1();
        float ry1 = hImg * store.getRoiY1();
        float rx2 = wImg * store.getRoiX2();
        float ry2 = hImg * store.getRoiY2();
        int irx1 = Math.max(0, Math.min(wImg - 1, Math.round(rx1)));
        int iry1 = Math.max(0, Math.min(hImg - 1, Math.round(ry1)));
        int irx2 = Math.max(irx1 + 1, Math.min(wImg, Math.round(rx2)));
        int iry2 = Math.max(iry1 + 1, Math.min(hImg, Math.round(ry2)));
        boolean cropPass1ToRoi = ((irx2 - irx1) < wImg * 0.88f || (iry2 - iry1) < hImg * 0.88f);

        double[] inferMs = new double[]{0.0};

        // Pass 1: 0-deg directly on ROI crop (auto-zooms on wide-angle lenses like Hikvision DS-E12)
        List<Detection> people = new ArrayList<>(
                cropPass1ToRoi
                        ? detectInCropLocked(src, irx1, iry1, irx2, iry2, confThresh, inferMs)
                        : detectPeopleLocked(src, confThresh, inferMs)
        );
        Bitmap enh = enhanceLowLight(src);
        try {
            if (people.isEmpty()) {
                List<Detection> enhPeople = cropPass1ToRoi
                        ? detectInCropLocked(enh, irx1, iry1, irx2, iry2, confThresh, inferMs)
                        : detectPeopleLocked(enh, confThresh, inferMs);
                if (!enhPeople.isEmpty()) {
                    people.addAll(enhPeople);
                }
            }
            // Pass 1b: Zoomed sofa-band fallback when full frame missed OR only weakly detected a child on the sofa
            boolean weakSofaOnly = (people.size() == 1
                    && people.get(0).conf < 0.48f
                    && (people.get(0).y2 / (float) hImg) < 0.56f);
            if (people.isEmpty() || weakSofaOnly) {
                List<Detection> zoomPeople = detectSofaZoomLocked(enh, confThresh, inferMs);
                if (!zoomPeople.isEmpty()) {
                    if (people.isEmpty() || zoomPeople.get(0).conf > people.get(0).conf + 0.03f) {
                        people.clear();
                        people.addAll(zoomPeople);
                    }
                }
            }
            // Stationary-person temporal EMA keypoint smoothing (reduces low-light CMOS jitter)
            long nowSmoothMs = System.currentTimeMillis();
            if (people.size() == 1 && !people.get(0).fromRotated) {
                Detection p0 = people.get(0);
                float c0x = (p0.x1 + p0.x2) / 2f;
                float c0y = (p0.y1 + p0.y2) / 2f;
                if (prevSmoothBox != null && prevSmoothKpts != null && (nowSmoothMs - prevSmoothTsMs) < 6000L) {
                    float pcx = (prevSmoothBox[0] + prevSmoothBox[2]) / 2f;
                    float pcy = (prevSmoothBox[1] + prevSmoothBox[3]) / 2f;
                    if (Math.abs(c0x - pcx) < 18f && Math.abs(c0y - pcy) < 18f) {
                        float alpha = 0.55f;
                        for (int k = 0; k < 17; k++) {
                            if (p0.kpts[k][2] >= 0.30f && prevSmoothKpts[k][2] >= 0.30f
                                    && Math.abs(p0.kpts[k][0] - prevSmoothKpts[k][0]) < 25f
                                    && Math.abs(p0.kpts[k][1] - prevSmoothKpts[k][1]) < 25f) {
                                p0.kpts[k][0] = alpha * p0.kpts[k][0] + (1f - alpha) * prevSmoothKpts[k][0];
                                p0.kpts[k][1] = alpha * p0.kpts[k][1] + (1f - alpha) * prevSmoothKpts[k][1];
                            }
                        }
                    }
                }
                prevSmoothTsMs = nowSmoothMs;
                prevSmoothBox = new float[]{p0.x1, p0.y1, p0.x2, p0.y2};
                prevSmoothKpts = new float[17][3];
                for (int k = 0; k < 17; k++) {
                    prevSmoothKpts[k][0] = p0.kpts[k][0];
                    prevSmoothKpts[k][1] = p0.kpts[k][1];
                    prevSmoothKpts[k][2] = p0.kpts[k][2];
                }
            } else if (people.isEmpty()) {
                if ((nowSmoothMs - prevSmoothTsMs) > 4000L) {
                    prevSmoothBox = null;
                    prevSmoothKpts = null;
                }
            } else {
                prevSmoothBox = null;
                prevSmoothKpts = null;
            }
            // Pass 2: 90-deg rotated lying detection
            List<Detection> rotPeople = detectLyingRotatedLocked(enh, people, confThresh, inferMs);
            if (!rotPeople.isEmpty()) {
                people.addAll(rotPeople);
            }

            // Prepare annotated preview bitmap (max 640px wide)
            float visScale = wImg > 640 ? (640f / wImg) : 1f;
            int visW = Math.max(1, Math.round(wImg * visScale));
            int visH = Math.max(1, Math.round(hImg * visScale));
            Bitmap visBmp = (visW == wImg && visH == hImg)
                    ? enh.copy(Bitmap.Config.ARGB_8888, true)
                    : Bitmap.createScaledBitmap(enh, visW, visH, true).copy(Bitmap.Config.ARGB_8888, true);

            Canvas visCanvas = new Canvas(visBmp);

            // Draw ROI rectangle (cyan)
            Paint roiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            roiPaint.setStyle(Paint.Style.STROKE);
            roiPaint.setStrokeWidth(2.5f);
            roiPaint.setColor(Color.rgb(0, 200, 255));
            visCanvas.drawRect(rx1 * visScale, ry1 * visScale, rx2 * visScale, ry2 * visScale, roiPaint);

            // Draw proximity dashed orange-red line
            if (tooCloseEnabled && tooCloseY >= 0.10f && tooCloseY <= 0.99f) {
                float cyLine = hImg * tooCloseY * visScale;
                Paint nearLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                nearLinePaint.setStyle(Paint.Style.STROKE);
                nearLinePaint.setStrokeWidth(2.5f);
                nearLinePaint.setColor(Color.rgb(255, 90, 40));
                nearLinePaint.setPathEffect(new DashPathEffect(new float[]{14f, 8f}, 0f));
                visCanvas.drawLine(rx1 * visScale, cyLine, rx2 * visScale, cyLine, nearLinePaint);

                Paint nearTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
                nearTxt.setColor(Color.rgb(255, 120, 40));
                nearTxt.setTextSize(15f);
                nearTxt.setFakeBoldText(true);
                visCanvas.drawText(String.format(Locale.US, "NEAR LINE y=%.2f", tooCloseY),
                        rx1 * visScale + 8f, Math.max(18f, cyLine - 6f), nearTxt);
            }

            Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(3f);

            Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(2.5f);

            Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(Color.rgb(255, 230, 0));

            Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setTextSize(18f);
            textPaint.setFakeBoldText(true);

            float kpMin = 0.30f;
            JSONArray peopleArr = new JSONArray();
            boolean anyBad = false;
            boolean hasTooCloseAny = false;
            boolean hasBadPoseAny = false;
            String firstBadSummary = "";
            boolean firstBadOnlyTooClose = false;

            for (Detection d : people) {
                float cx = (d.x1 + d.x2) / 2f;
                float cy = (d.y1 + d.y2) / 2f;
                if (cx < rx1 || cx > rx2 || cy < ry1 || cy > ry2) {
                    continue;
                }

                float bw = Math.max(1f, d.x2 - d.x1);
                float bh = Math.max(1f, d.y2 - d.y1);
                float aspect = bw / bh;
                boolean nearEdge = (d.x1 <= 8f || d.x2 >= wImg - 8f);
                float by2Norm = d.y2 / (float) hImg;
                boolean inSofaZone = (by2Norm < 0.56f);

                List<String> reasons = new ArrayList<>();
                JSONObject metrics = new JSONObject();
                metrics.put("box_aspect", round2(aspect));

                boolean hasLs = d.kpts[LEFT_SHOULDER][2] >= kpMin;
                boolean hasRs = d.kpts[RIGHT_SHOULDER][2] >= kpMin;
                float hipMinConf = inSofaZone ? 0.42f : kpMin;
                boolean hasLh = d.kpts[LEFT_HIP][2] >= hipMinConf;
                boolean hasRh = d.kpts[RIGHT_HIP][2] >= hipMinConf;

                float[] shMid = null;
                double shTilt = -1;
                if (hasLs && hasRs) {
                    shMid = new float[]{
                            (d.kpts[LEFT_SHOULDER][0] + d.kpts[RIGHT_SHOULDER][0]) / 2f,
                            (d.kpts[LEFT_SHOULDER][1] + d.kpts[RIGHT_SHOULDER][1]) / 2f
                    };
                    shTilt = angleFromHorizontal(
                            d.kpts[RIGHT_SHOULDER][0] - d.kpts[LEFT_SHOULDER][0],
                            d.kpts[RIGHT_SHOULDER][1] - d.kpts[LEFT_SHOULDER][1]);
                    metrics.put("shoulder_tilt_deg", round1(shTilt));
                } else if (hasLs) {
                    shMid = new float[]{d.kpts[LEFT_SHOULDER][0], d.kpts[LEFT_SHOULDER][1]};
                } else if (hasRs) {
                    shMid = new float[]{d.kpts[RIGHT_SHOULDER][0], d.kpts[RIGHT_SHOULDER][1]};
                }

                float[] hipMid = null;
                if (hasLh && hasRh) {
                    hipMid = new float[]{
                            (d.kpts[LEFT_HIP][0] + d.kpts[RIGHT_HIP][0]) / 2f,
                            (d.kpts[LEFT_HIP][1] + d.kpts[RIGHT_HIP][1]) / 2f
                    };
                } else if (hasLh) {
                    hipMid = new float[]{d.kpts[LEFT_HIP][0], d.kpts[LEFT_HIP][1]};
                } else if (hasRh) {
                    hipMid = new float[]{d.kpts[RIGHT_HIP][0], d.kpts[RIGHT_HIP][1]};
                }

                double eyeTilt = -1;
                if (d.kpts[LEFT_EYE][2] >= kpMin && d.kpts[RIGHT_EYE][2] >= kpMin) {
                    eyeTilt = angleFromHorizontal(
                            d.kpts[RIGHT_EYE][0] - d.kpts[LEFT_EYE][0],
                            d.kpts[RIGHT_EYE][1] - d.kpts[LEFT_EYE][1]);
                    metrics.put("head_tilt_deg", round1(eyeTilt));
                    if (eyeTilt > shoulderMaxDeg + 5.0) {
                        reasons.add("歪头/侧躺 " + Math.round(eyeTilt) + "°");
                    }
                }

                boolean noseAboveShoulders = (shMid != null && d.kpts[NOSE][2] >= kpMin && d.kpts[NOSE][1] < shMid[1]);
                boolean sofaUpperUpright = (inSofaZone
                        && shTilt >= 0 && shTilt <= 20.0
                        && (eyeTilt < 0 || eyeTilt <= 22.0)
                        && (noseAboveShoulders || d.kpts[NOSE][2] < kpMin));
                double effTorsoMax = sofaUpperUpright ? Math.max(torsoMaxDeg + 10.0, 44.0) : torsoMaxDeg;

                double torsoTilt = -1;
                if (shMid != null && hipMid != null) {
                    torsoTilt = angleFromVertical(shMid[0] - hipMid[0], hipMid[1] - shMid[1]);
                    metrics.put("torso_tilt_deg", round1(torsoTilt));
                    if (torsoTilt > effTorsoMax) {
                        reasons.add("身体倾斜 " + Math.round(torsoTilt) + "°");
                    }
                    if (hipMid[1] - shMid[1] < bh * 0.12f && !sofaUpperUpright) {
                        reasons.add("身体呈水平/趴卧姿态");
                    }
                }

                // Shoulder tilt with edge-crop & side-profile upright guard
                if (shTilt >= 0 && shTilt > shoulderMaxDeg) {
                    boolean edgeOrSideUpright =
                            (nearEdge && aspect < 0.75f && (torsoTilt < 0 || torsoTilt < 14.0))
                                    || (aspect < 0.65f && torsoTilt >= 0 && torsoTilt < 10.0 && (eyeTilt < 0 || eyeTilt < 15.0));
                    if (!edgeOrSideUpright) {
                        reasons.add("双肩倾斜 " + Math.round(shTilt) + "°");
                    }
                }

                boolean torsoClearlyUpright = (torsoTilt >= 0 && torsoTilt <= 24.0 && shTilt >= 0 && shTilt <= 18.0);
                if (d.fromRotated) {
                    if (reasons.isEmpty()) {
                        reasons.add(String.format(Locale.US, "完全横躺/趴卧 (宽高比 %.2f)", aspect));
                    }
                } else if (aspect > boxRatioMax && !torsoClearlyUpright) {
                    reasons.add(String.format(Locale.US, "整体横躺/趴卧 (宽高比 %.2f)", aspect));
                }

                if (shMid != null && d.kpts[NOSE][2] >= kpMin) {
                    if (d.kpts[NOSE][1] > shMid[1] + bh * 0.05f) {
                        reasons.add("头部低于肩膀（趴着）");
                    }
                }

                boolean hasPoseIssue = !reasons.isEmpty();

                // Too-close to TV proximity line check
                float hipYNorm = hipMid != null ? (hipMid[1] / (float) hImg) : -1f;
                metrics.put("bottom_y", round2(by2Norm));
                if (hipYNorm >= 0f) metrics.put("hip_y", round2(hipYNorm));

                boolean tooClose = false;
                if (tooCloseEnabled && tooCloseY >= 0.10f && tooCloseY <= 0.99f) {
                    boolean sofaAdultDangling = (hipYNorm >= 0f && hipYNorm < 0.54f
                            && by2Norm < Math.min(0.93f, tooCloseY + 0.08f));
                    if ((by2Norm >= tooCloseY && !sofaAdultDangling) || (hipYNorm >= tooCloseY)) {
                        tooClose = true;
                        reasons.add(String.format(Locale.US, "离电视太近 (y=%.2f≥%.2f)", by2Norm, tooCloseY));
                    }
                }

                boolean isBad = !reasons.isEmpty();
                if (tooClose) hasTooCloseAny = true;
                if (hasPoseIssue) hasBadPoseAny = true;
                if (isBad && !anyBad) {
                    anyBad = true;
                    firstBadSummary = joinList(reasons, "、");
                    firstBadOnlyTooClose = (tooClose && !hasPoseIssue);
                }

                int color = isBad ? Color.rgb(245, 70, 70) : Color.rgb(16, 210, 120);
                boxPaint.setColor(color);
                linePaint.setColor(color);
                textPaint.setColor(color);

                visCanvas.drawRect(d.x1 * visScale, d.y1 * visScale, d.x2 * visScale, d.y2 * visScale, boxPaint);
                String label;
                if (!isBad) {
                    label = "GOOD";
                    if (torsoTilt >= 0) label += " T:" + Math.round(torsoTilt) + "d";
                } else if (tooClose && !hasPoseIssue) {
                    label = String.format(Locale.US, "TOO CLOSE y:%.2f", by2Norm);
                } else {
                    label = "BAD";
                    if (torsoTilt >= 0) label += " T:" + Math.round(torsoTilt) + "d";
                    if (tooClose) label += " CLOSE";
                }
                visCanvas.drawText(label, d.x1 * visScale + 4, Math.max(20f, d.y1 * visScale - 6), textPaint);

                for (int[] e : SKELETON_EDGES) {
                    if (d.kpts[e[0]][2] >= kpMin && d.kpts[e[1]][2] >= kpMin) {
                        visCanvas.drawLine(
                                d.kpts[e[0]][0] * visScale, d.kpts[e[0]][1] * visScale,
                                d.kpts[e[1]][0] * visScale, d.kpts[e[1]][1] * visScale,
                                linePaint);
                    }
                }
                for (int k = 0; k < 17; k++) {
                    if (d.kpts[k][2] >= kpMin) {
                        visCanvas.drawCircle(d.kpts[k][0] * visScale, d.kpts[k][1] * visScale, 3.5f, dotPaint);
                    }
                }

                JSONObject po = new JSONObject();
                po.put("posture", isBad ? "bad" : "good");
                po.put("too_close", tooClose);
                po.put("has_pose_issue", hasPoseIssue);
                po.put("conf", round2(d.conf));
                po.put("metrics", metrics);
                JSONArray rArr = new JSONArray();
                for (String rs : reasons) rArr.put(rs);
                po.put("reasons", rArr);
                peopleArr.put(po);
            }

            ByteArrayOutputStream jpgOut = new ByteArrayOutputStream();
            visBmp.compress(Bitmap.CompressFormat.JPEG, 82, jpgOut);
            visBmp.recycle();
            lastPreviewJpeg = jpgOut.toByteArray();

            String overall;
            String summary;
            if (peopleArr.length() == 0) {
                overall = "nobody";
                summary = "沙发区域未检测到人";
            } else if (anyBad) {
                overall = "bad";
                summary = firstBadOnlyTooClose ? firstBadSummary : ("姿态不良：" + firstBadSummary);
            } else {
                overall = "good";
                summary = "坐姿端正";
            }

            JSONObject res = new JSONObject();
            res.put("overall", overall);
            res.put("summary", summary);
            res.put("has_too_close", hasTooCloseAny);
            res.put("has_bad_pose", hasBadPoseAny);
            res.put("people_count", peopleArr.length());
            res.put("people", peopleArr);
            res.put("infer_ms", round1(inferMs[0]));
            res.put("timestamp", new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date()));
            lastResult = res;

            if (applyStateMachine || forceTriggerTv) {
                updateStateMachine(overall, summary, hasTooCloseAny, hasBadPoseAny, forceTriggerTv);
            }
            return res;
        } finally {
            enh.recycle();
        }
    }

    private void updateStateMachine(
            String overall, String summary, boolean hasTooClose, boolean hasBadPose, boolean forceNow) {
        PostureConfigStore store = PostureConfigStore.getInstance(appContext);
        long now = System.currentTimeMillis();
        long warnAfterMs = Math.round(store.getWarnAfterSec() * 1000f);
        long pauseAfterMs = Math.round(store.getPauseAfterSec() * 1000f);
        long resumeAfterMs = Math.round(store.getResumeAfterSec() * 1000f);
        boolean pauseOnNobody = store.isPauseOnNobody();
        long nobodyPauseAfterMs = Math.round(store.getNobodyPauseAfterSec() * 1000f);

        PostureController pc = PostureController.getInstance(appContext);

        String warnMsg;
        String pauseMsg;
        if (hasTooClose && !hasBadPose) {
            warnMsg = "👀 往后坐一点哦！ ⬅️";
            pauseMsg = "离电视太近啦，往后坐哦 👀";
        } else if (hasTooClose && hasBadPose) {
            warnMsg = "🪑 往后坐直直哦！ ✨";
            pauseMsg = "往后坐直直哦 ✨";
        } else {
            warnMsg = "🪑 ⬆️  坐直直哦！ ✨";
            pauseMsg = "坐直直哦 ✨";
        }

        if ("bad".equals(overall)) {
            abnormalStreak++;
            if (!forceNow && !tvPausedByUs && abnormalStreak < 2) {
                return;
            }
            goodSinceMs = 0L;
            if (badSinceMs == 0L) {
                badSinceMs = nobodySinceMs > 0L ? nobodySinceMs : now;
            }
            nobodySinceMs = 0L;
            long badDur = now - badSinceMs;

            if (forceNow || badDur >= pauseAfterMs) {
                if (!tvPausedByUs) {
                    tvPausedByUs = true;
                    warned = true;
                    postureState = "paused";
                    lastBlackoutJpeg = lastPreviewJpeg;
                    lastBlackoutSummary = summary;
                    lastBlackoutTime = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
                    store.addLog("本机 AI 持续异常 (" + summary + ") -> 触发电视黑屏暂停");
                    pc.pauseAndBlackout("overlay", pauseMsg);
                }
            } else if (badDur >= warnAfterMs && !warned && !tvPausedByUs) {
                warned = true;
                postureState = "warning";
                store.addLog("本机 AI 观影提醒 (" + summary + ")");
                pc.showWarning(warnMsg, 3500L);
            }
        } else if ("good".equals(overall)) {
            badSinceMs = 0L;
            nobodySinceMs = 0L;
            abnormalStreak = 0;
            warned = false;
            if (goodSinceMs == 0L) goodSinceMs = now;
            long goodDur = now - goodSinceMs;

            if (tvPausedByUs && (forceNow || goodDur >= resumeAfterMs)) {
                tvPausedByUs = false;
                postureState = "good";
                store.addLog("本机 AI 检测到坐直稳定 -> 解除黑屏并续播");
                pc.resumePlayback();
            } else if (!tvPausedByUs) {
                postureState = "good";
            }
        } else {
            // nobody detected
            if (!pauseOnNobody) {
                badSinceMs = 0L;
                nobodySinceMs = 0L;
                if (!tvPausedByUs) postureState = "idle";
                return;
            }
            abnormalStreak++;
            if (!forceNow && !tvPausedByUs && abnormalStreak < 2) {
                return;
            }
            goodSinceMs = 0L;
            if (nobodySinceMs == 0L) {
                nobodySinceMs = badSinceMs > 0L ? badSinceMs : now;
            }
            badSinceMs = 0L;
            long nobodyDur = now - nobodySinceMs;

            if (forceNow || nobodyDur >= nobodyPauseAfterMs) {
                if (!tvPausedByUs) {
                    tvPausedByUs = true;
                    warned = true;
                    postureState = "paused";
                    lastBlackoutJpeg = lastPreviewJpeg;
                    lastBlackoutSummary = "未检测到人";
                    lastBlackoutTime = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
                    store.addLog("持续未检测到人 -> 触发电视黑屏暂停");
                    pc.pauseAndBlackout("overlay", "请坐到沙发前看电视哦 🪑");
                }
            } else if (nobodyDur >= warnAfterMs && !warned && !tvPausedByUs) {
                warned = true;
                postureState = "warning";
                store.addLog("未检测到人 -> 电视顶部提醒");
                pc.showWarning("👀 没看到小朋友哦，坐好来！", 3500L);
            }
        }
    }

    public JSONObject getStatusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("modelLoaded", modelLoaded);
            o.put("modelError", modelError);
            o.put("loadTimeMs", loadTimeMs);
            o.put("postureState", postureState);
            o.put("hasPreview", lastPreviewJpeg != null);
            o.put("hasBlackoutSnapshot", lastBlackoutJpeg != null);
            o.put("lastBlackoutSummary", lastBlackoutSummary);
            o.put("lastBlackoutTime", lastBlackoutTime);
            if (lastResult != null) {
                o.put("lastResult", lastResult);
            }
        } catch (Exception ignored) {}
        return o;
    }

    public byte[] getLastPreviewJpeg() { return lastPreviewJpeg; }
    public byte[] getLastBlackoutJpeg() { return lastBlackoutJpeg; }

    private static List<Detection> nms(List<Detection> cands, float iouThresh) {
        Collections.sort(cands, new Comparator<Detection>() {
            @Override
            public int compare(Detection a, Detection b) {
                return Float.compare(b.conf, a.conf);
            }
        });
        List<Detection> out = new ArrayList<>();
        boolean[] suppressed = new boolean[cands.size()];
        for (int i = 0; i < cands.size(); i++) {
            if (suppressed[i]) continue;
            Detection a = cands.get(i);
            out.add(a);
            for (int j = i + 1; j < cands.size(); j++) {
                if (suppressed[j]) continue;
                if (iou(a, cands.get(j)) > iouThresh) {
                    suppressed[j] = true;
                }
            }
        }
        return out;
    }

    private static float iou(Detection a, Detection b) {
        float xx1 = Math.max(a.x1, b.x1);
        float yy1 = Math.max(a.y1, b.y1);
        float xx2 = Math.min(a.x2, b.x2);
        float yy2 = Math.min(a.y2, b.y2);
        float inter = Math.max(0f, xx2 - xx1) * Math.max(0f, yy2 - yy1);
        float areaA = Math.max(0f, a.x2 - a.x1) * Math.max(0f, a.y2 - a.y1);
        float areaB = Math.max(0f, b.x2 - b.x1) * Math.max(0f, b.y2 - b.y1);
        return inter / (areaA + areaB - inter + 1e-6f);
    }

    private static float overlapMin(Detection a, Detection b) {
        float xx1 = Math.max(a.x1, b.x1);
        float yy1 = Math.max(a.y1, b.y1);
        float xx2 = Math.min(a.x2, b.x2);
        float yy2 = Math.min(a.y2, b.y2);
        float inter = Math.max(0f, xx2 - xx1) * Math.max(0f, yy2 - yy1);
        float areaA = Math.max(1f, (a.x2 - a.x1) * (a.y2 - a.y1));
        float areaB = Math.max(1f, (b.x2 - b.x1) * (b.y2 - b.y1));
        return inter / (Math.min(areaA, areaB) + 1e-6f);
    }

    private static double angleFromVertical(float dx, float dy) {
        return Math.toDegrees(Math.atan2(Math.abs(dx), Math.max(1e-3, Math.abs(dy))));
    }

    private static double angleFromHorizontal(float dx, float dy) {
        return Math.toDegrees(Math.atan2(Math.abs(dy), Math.max(1e-3, Math.abs(dx))));
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String joinList(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
