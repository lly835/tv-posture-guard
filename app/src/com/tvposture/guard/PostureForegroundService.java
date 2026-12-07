package com.tvposture.guard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * STR-safe foreground service for TV Posture Guard.
 * - Releases USB UVC camera, stops LAN Web server (:8899), and clears all overlays immediately on ACTION_SCREEN_OFF.
 * - Waits 5 seconds after ACTION_SCREEN_ON so TV fast-boot (STR) wake-up completes with zero interference.
 */
public class PostureForegroundService extends Service {
    public static final int WEB_PORT = 8899;
    private static final String CHANNEL_ID = "tv_posture_guard_channel";
    private static final int NOTIF_ID = 1001;
    private static final long WAKE_RESUME_DELAY_MS = 5000L;

    public static volatile boolean isRunning = false;

    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> wakeResumeFuture;
    private WebAdminServer webServer;
    private BroadcastReceiver screenReceiver;

    @Override
    public void onCreate() {
        super.onCreate();
        isRunning = true;
        startAsForeground();

        PostureConfigStore.getInstance(this).addLog("电视 AI 坐姿守护后台服务已启动");

        webServer = new WebAdminServer(this, WEB_PORT);
        scheduler = Executors.newSingleThreadScheduledExecutor();

        if (isScreenInteractive()) {
            webServer.start();
            UsbCameraMonitor.getInstance(this).start();
        } else {
            UsbCameraMonitor.getInstance(this).start();
            UsbCameraMonitor.getInstance(this).onScreenOff();
        }

        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String action = intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    cancelWakeResume();
                    PostureController.getInstance(context).clearAllOverlaysSilently();
                    UsbCameraMonitor.getInstance(context).onScreenOff();
                    if (webServer != null) {
                        webServer.stop();
                    }
                    PostureConfigStore.getInstance(context).addLog("电视息屏待机，已释放摄像头与 8899 网页服务（STR 零冲突）");
                } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    PostureConfigStore.getInstance(context).addLog("电视亮屏唤醒，5 秒后自动恢复坐姿监测");
                    scheduleWakeResume();
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenReceiver, filter);
    }

    private synchronized void scheduleWakeResume() {
        cancelWakeResume();
        if (scheduler == null || scheduler.isShutdown()) return;
        wakeResumeFuture = scheduler.schedule(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!isScreenInteractive()) return;
                    if (webServer != null) {
                        webServer.start();
                    }
                    UsbCameraMonitor.getInstance(PostureForegroundService.this).onScreenOn();
                } catch (Exception ignored) {}
            }
        }, WAKE_RESUME_DELAY_MS, TimeUnit.MILLISECONDS);
    }

    private synchronized void cancelWakeResume() {
        if (wakeResumeFuture != null) {
            wakeResumeFuture.cancel(false);
            wakeResumeFuture = null;
        }
    }

    private boolean isScreenInteractive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        cancelWakeResume();
        if (screenReceiver != null) {
            try { unregisterReceiver(screenReceiver); } catch (Exception ignored) {}
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        if (webServer != null) {
            webServer.stop();
        }
        UsbCameraMonitor.getInstance(this).stop();
        PostureController.getInstance(this).clearAllOverlaysSilently();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "电视 AI 坐姿守护状态", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("保持电视本机离线坐姿监测与手机管理页运行");
            nm.createNotificationChannel(ch);
        }

        Intent openIntent = new Intent(this, MainActivity.class);
        int piFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        Notification notif = builder
                .setContentTitle("电视 AI 坐姿守护运行中")
                .setContentText("本机离线推理 · 手机管理端口 :" + WEB_PORT)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
                return;
            } catch (Exception ignored) {}
        }
        startForeground(NOTIF_ID, notif);
    }
}
