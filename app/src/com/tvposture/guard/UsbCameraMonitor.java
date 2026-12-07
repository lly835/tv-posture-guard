package com.tvposture.guard;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Monitors an external UVC USB camera plugged into the Android TV via Direct USB Host UVC
 * (DirectUvcGrabber + libuvcgrab.so) and runs 100% offline ONNX posture inference on the TV CPU.
 * - Immediately releases USB interfaces on screen-off for privacy and STR fast-boot compatibility.
 * - Captures 1 fresh MJPEG frame every ~3 seconds in Burst-Grab-Idle mode (~85% lower USB power).
 */
public class UsbCameraMonitor {
    private static UsbCameraMonitor instance;
    private final Context appContext;
    private final DirectUvcGrabber directUvc;
    private final ExecutorService inferExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean inferBusy = new AtomicBoolean(false);

    private HandlerThread camThread;
    private Handler camHandler;
    private boolean started = false;

    private volatile String statusText = "未检测到 USB 摄像头";
    private volatile long lastAnalyzeOkAt = 0L;

    private final Runnable tickTask = new Runnable() {
        @Override
        public void run() {
            if (!started) return;
            try {
                tickCapture();
            } catch (Exception e) {
                statusText = "USB UVC 异常: " + e.getMessage();
            }
            if (started && camHandler != null) {
                long interval = PostureConfigStore.getInstance(appContext).getCaptureIntervalMs();
                camHandler.postDelayed(this, interval);
            }
        }
    };

    private UsbCameraMonitor(Context context) {
        this.appContext = context.getApplicationContext();
        this.directUvc = new DirectUvcGrabber(appContext);
    }

    public static synchronized UsbCameraMonitor getInstance(Context context) {
        if (instance == null) {
            instance = new UsbCameraMonitor(context);
        }
        return instance;
    }

    public synchronized void start() {
        if (started) return;
        started = true;
        directUvc.register();
        camThread = new HandlerThread("DirectUvcMonitor");
        camThread.start();
        camHandler = new Handler(camThread.getLooper());
        camHandler.postDelayed(tickTask, 1200L);
    }

    public synchronized void stop() {
        started = false;
        if (camHandler != null) {
            camHandler.removeCallbacks(tickTask);
            camHandler.post(new Runnable() {
                @Override
                public void run() {
                    directUvc.unregister();
                }
            });
        } else {
            directUvc.unregister();
        }
        if (camThread != null) {
            camThread.quitSafely();
            camThread = null;
            camHandler = null;
        }
    }

    public void requestUsbPermissionNow() {
        directUvc.requestPermissionNow();
    }

    public void onScreenOff() {
        LocalPostureEngine.getInstance(appContext).resetStateMachine();
        if (camHandler != null) {
            camHandler.removeCallbacks(tickTask);
            camHandler.post(new Runnable() {
                @Override
                public void run() {
                    directUvc.close();
                    statusText = "电视已息屏，USB 摄像头已彻底释放";
                }
            });
        } else {
            directUvc.close();
        }
    }

    public void onScreenOn() {
        if (started && camHandler != null) {
            camHandler.removeCallbacks(tickTask);
            camHandler.postDelayed(tickTask, 2000L);
        }
    }

    public boolean isCameraDetected() { return directUvc.isDetected(); }
    public boolean isCameraOpen() { return directUvc.isOpen(); }
    public String getDetectedCameraId() { return directUvc.getDeviceLabel(); }
    public String getCaptureSizeStr() { return directUvc.getSizeStr(); }
    public String getStatusText() { return statusText; }
    public long getLastAnalyzeOkAt() { return lastAnalyzeOkAt; }

    private boolean isScreenInteractive() {
        try {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    private void tickCapture() {
        PostureConfigStore store = PostureConfigStore.getInstance(appContext);
        if (!store.isEnabled()) {
            directUvc.close();
            LocalPostureEngine.getInstance(appContext).resetStateMachine();
            statusText = "坐姿监测已暂停（摄像头已释放）";
            return;
        }
        if (!isScreenInteractive()) {
            directUvc.close();
            statusText = "电视已息屏，摄像头已释放";
            return;
        }

        if (!directUvc.ensureOpen()) {
            statusText = directUvc.getStatusText();
            return;
        }

        if (inferBusy.get()) {
            return;
        }

        byte[] jpg = directUvc.grabFreshJpeg();
        if (jpg != null) {
            analyzeFrameAsync(jpg);
        } else {
            statusText = directUvc.getStatusText();
        }
    }

    private void analyzeFrameAsync(final byte[] jpegBytes) {
        if (!inferBusy.compareAndSet(false, true)) {
            return;
        }
        inferExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String szStr = directUvc.getSizeStr();
                    JSONObject res = LocalPostureEngine.getInstance(appContext)
                            .analyzeJpeg(jpegBytes, true, false);
                    lastAnalyzeOkAt = System.currentTimeMillis();
                    statusText = "直连 UVC · 电视本机 AI (" + szStr + " · "
                            + res.optDouble("infer_ms") + "ms · " + res.optString("summary") + ")";
                } catch (Exception e) {
                    statusText = "本机 AI 推理异常: " + e.getMessage();
                } finally {
                    inferBusy.set(false);
                }
            }
        });
    }
}
