package com.tvposture.guard;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;

/**
 * Persistent configuration and ring-buffer runtime logger for TV Posture Guard.
 * All inference and settings stay 100% offline on the Android TV.
 */
public class PostureConfigStore {
    private static final String PREFS_NAME = "tv_posture_guard_prefs";
    private static final int MAX_LOGS = 80;

    private static PostureConfigStore instance;
    private final SharedPreferences prefs;
    private final Deque<String> logs = new ArrayDeque<>();

    private PostureConfigStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized PostureConfigStore getInstance(Context context) {
        if (instance == null) {
            instance = new PostureConfigStore(context);
        }
        return instance;
    }

    public synchronized void addLog(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        logs.addFirst("[" + ts + "] " + msg);
        while (logs.size() > MAX_LOGS) {
            logs.removeLast();
        }
    }

    public synchronized JSONArray getLogsJson() {
        JSONArray arr = new JSONArray();
        for (String line : logs) {
            arr.put(line);
        }
        return arr;
    }

    public boolean isEnabled() {
        return prefs.getBoolean("enabled", true);
    }

    public void setEnabled(boolean enabled) {
        prefs.edit().putBoolean("enabled", enabled).apply();
    }

    public long getCaptureIntervalMs() {
        return Math.max(1500L, prefs.getLong("capture_interval_ms", 3000L));
    }

    public float getWarnAfterSec() {
        return prefs.getFloat("warn_after_sec", 2.0f);
    }

    public float getPauseAfterSec() {
        return prefs.getFloat("pause_after_sec", 5.0f);
    }

    public float getResumeAfterSec() {
        return prefs.getFloat("resume_after_sec", 1.5f);
    }

    public float getConfThresh() {
        return prefs.getFloat("conf_thresh", 0.35f);
    }

    public float getTorsoMaxDeg() {
        return prefs.getFloat("torso_max_deg", 32.0f);
    }

    public float getShoulderMaxDeg() {
        return prefs.getFloat("shoulder_max_deg", 25.0f);
    }

    public float getBoxRatioMax() {
        return prefs.getFloat("box_ratio_max", 1.20f);
    }

    public boolean isTooCloseEnabled() {
        return prefs.getBoolean("too_close_enabled", true);
    }

    public float getTooCloseY() {
        return prefs.getFloat("too_close_y", 0.85f);
    }

    public boolean isPauseOnNobody() {
        return prefs.getBoolean("pause_on_nobody", true);
    }

    public float getNobodyPauseAfterSec() {
        return prefs.getFloat("nobody_pause_after_sec", 5.0f);
    }

    public float getRoiX1() { return prefs.getFloat("roi_x1", 0.05f); }
    public float getRoiY1() { return prefs.getFloat("roi_y1", 0.05f); }
    public float getRoiX2() { return prefs.getFloat("roi_x2", 0.95f); }
    public float getRoiY2() { return prefs.getFloat("roi_y2", 0.95f); }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", isEnabled());
            o.put("captureIntervalMs", getCaptureIntervalMs());
            o.put("warnAfterSec", round1(getWarnAfterSec()));
            o.put("pauseAfterSec", round1(getPauseAfterSec()));
            o.put("resumeAfterSec", round1(getResumeAfterSec()));
            o.put("confThresh", round2(getConfThresh()));
            o.put("torsoMaxDeg", round1(getTorsoMaxDeg()));
            o.put("shoulderMaxDeg", round1(getShoulderMaxDeg()));
            o.put("boxRatioMax", round2(getBoxRatioMax()));
            o.put("tooCloseEnabled", isTooCloseEnabled());
            o.put("tooCloseY", round2(getTooCloseY()));
            o.put("pauseOnNobody", isPauseOnNobody());
            o.put("nobodyPauseAfterSec", round1(getNobodyPauseAfterSec()));
            JSONObject roi = new JSONObject();
            roi.put("x1", round2(getRoiX1()));
            roi.put("y1", round2(getRoiY1()));
            roi.put("x2", round2(getRoiX2()));
            roi.put("y2", round2(getRoiY2()));
            o.put("roi", roi);
        } catch (Exception ignored) {}
        return o;
    }

    public void updateFromJson(JSONObject j) {
        if (j == null) return;
        SharedPreferences.Editor ed = prefs.edit();
        if (j.has("enabled")) ed.putBoolean("enabled", j.optBoolean("enabled", true));
        if (j.has("captureIntervalMs")) {
            long iv = Math.max(1500L, Math.min(10000L, j.optLong("captureIntervalMs", 3000L)));
            ed.putLong("capture_interval_ms", iv);
        }
        if (j.has("warnAfterSec")) ed.putFloat("warn_after_sec", clamp((float) j.optDouble("warnAfterSec", 2.0), 0.5f, 30f));
        if (j.has("pauseAfterSec")) ed.putFloat("pause_after_sec", clamp((float) j.optDouble("pauseAfterSec", 5.0), 1.0f, 60f));
        if (j.has("resumeAfterSec")) ed.putFloat("resume_after_sec", clamp((float) j.optDouble("resumeAfterSec", 1.5), 0.0f, 15f));
        if (j.has("confThresh")) ed.putFloat("conf_thresh", clamp((float) j.optDouble("confThresh", 0.35), 0.15f, 0.80f));
        if (j.has("torsoMaxDeg")) ed.putFloat("torso_max_deg", clamp((float) j.optDouble("torsoMaxDeg", 32.0), 10f, 70f));
        if (j.has("shoulderMaxDeg")) ed.putFloat("shoulder_max_deg", clamp((float) j.optDouble("shoulderMaxDeg", 25.0), 10f, 60f));
        if (j.has("boxRatioMax")) ed.putFloat("box_ratio_max", clamp((float) j.optDouble("boxRatioMax", 1.20), 0.8f, 2.5f));
        if (j.has("tooCloseEnabled")) ed.putBoolean("too_close_enabled", j.optBoolean("tooCloseEnabled", true));
        if (j.has("tooCloseY")) ed.putFloat("too_close_y", clamp((float) j.optDouble("tooCloseY", 0.85), 0.40f, 0.98f));
        if (j.has("pauseOnNobody")) ed.putBoolean("pause_on_nobody", j.optBoolean("pauseOnNobody", true));
        if (j.has("nobodyPauseAfterSec")) ed.putFloat("nobody_pause_after_sec", clamp((float) j.optDouble("nobodyPauseAfterSec", 5.0), 1.0f, 60f));
        JSONObject roi = j.optJSONObject("roi");
        if (roi != null) {
            float x1 = clamp((float) roi.optDouble("x1", 0.05), 0f, 0.9f);
            float y1 = clamp((float) roi.optDouble("y1", 0.05), 0f, 0.9f);
            float x2 = clamp((float) roi.optDouble("x2", 0.95), x1 + 0.1f, 1.0f);
            float y2 = clamp((float) roi.optDouble("y2", 0.95), y1 + 0.1f, 1.0f);
            ed.putFloat("roi_x1", x1);
            ed.putFloat("roi_y1", y1);
            ed.putFloat("roi_x2", x2);
            ed.putFloat("roi_y2", y2);
        }
        ed.apply();
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double round1(float v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(float v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
