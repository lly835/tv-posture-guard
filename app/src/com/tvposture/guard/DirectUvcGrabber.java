package com.tvposture.guard;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.util.Log;

import java.util.HashMap;

/**
 * Direct Android USB Host UVC MJPEG grabber bypassing Android Camera2 / MediaTek MTKExtCamDevSsn completely.
 * Uses UsbManager.openDevice() + UsbDeviceConnection.claimInterface(force=true) to detach kernel uvcvideo
 * and stream Burst-Grab-Idle MJPEG via Linux usbdevfs Isochronous URBs inside libuvcgrab.so.
 */
public class DirectUvcGrabber {
    private static final String TAG = "DirectUvcGrabber";
    public static final String ACTION_USB_PERMISSION = "com.tvposture.guard.USB_PERMISSION";

    private static boolean nativeLoaded = false;
    private static String nativeLoadError = "";

    static {
        try {
            System.loadLibrary("uvcgrab");
            nativeLoaded = true;
        } catch (Throwable t) {
            nativeLoadError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            Log.e(TAG, "Failed to load libuvcgrab.so", t);
        }
    }

    private static native long nativeStart(int fd, byte[] rawDesc, int vsIface, int wantW, int wantH);
    private static native byte[] nativeGetLatestJpeg(long handle);
    private static native long nativeGetFrameCount(long handle);
    private static native String nativeGetInfo(long handle);
    private static native boolean nativeIsRunning(long handle);
    private static native void nativeStop(long handle);

    private final Context appContext;
    private final UsbManager usbManager;

    private UsbDevice currentDevice;
    private UsbDeviceConnection connection;
    private UsbInterface claimedVcIface;
    private UsbInterface claimedVsIface;
    private long nativeHandle = 0L;
    private long lastConsumedFrame = 0L;
    private long lastPermRequestAt = 0L;
    private boolean receiverRegistered = false;

    private volatile String statusText = "未检测到 USB 摄像头";
    private volatile String sizeStr = "-";
    private volatile String deviceLabel = "";

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (granted && dev != null) {
                    lastPermRequestAt = 0L;
                    PostureConfigStore.getInstance(appContext).addLog("已获得 USB 摄像头直连授权: " + dev.getProductName());
                    statusText = "USB 授权成功，准备直连 UVC...";
                } else {
                    statusText = "USB 摄像头授权被拒绝，请在弹窗点确认";
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (dev != null && currentDevice != null && dev.getDeviceId() == currentDevice.getDeviceId()) {
                    lastPermRequestAt = 0L;
                    PostureConfigStore.getInstance(appContext).addLog("USB 摄像头已拔出/重置，准备自动重连 (Direct UVC)");
                    close();
                }
            }
        }
    };

    public DirectUvcGrabber(Context context) {
        this.appContext = context.getApplicationContext();
        this.usbManager = (UsbManager) appContext.getSystemService(Context.USB_SERVICE);
    }

    public synchronized void register() {
        if (receiverRegistered) return;
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_USB_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        appContext.registerReceiver(usbReceiver, f);
        receiverRegistered = true;
    }

    public synchronized void unregister() {
        close();
        if (receiverRegistered) {
            try { appContext.unregisterReceiver(usbReceiver); } catch (Exception ignored) {}
            receiverRegistered = false;
        }
    }

    public synchronized boolean isOpen() {
        return nativeHandle != 0L && connection != null;
    }

    public boolean isDetected() {
        return findUvcDevice() != null;
    }

    public String getStatusText() {
        return statusText;
    }

    public String getSizeStr() {
        return sizeStr;
    }

    public String getDeviceLabel() {
        return deviceLabel;
    }

    public UsbDevice findUvcDevice() {
        if (usbManager == null) return null;
        HashMap<String, UsbDevice> map = usbManager.getDeviceList();
        if (map == null || map.isEmpty()) return null;
        for (UsbDevice dev : map.values()) {
            if (findVsInterface(dev) != null) {
                return dev;
            }
        }
        return null;
    }

    private UsbInterface findVcInterface(UsbDevice dev) {
        int count = dev.getInterfaceCount();
        for (int i = 0; i < count; i++) {
            UsbInterface iface = dev.getInterface(i);
            if (iface.getInterfaceClass() == UsbConstants.USB_CLASS_VIDEO && iface.getInterfaceSubclass() == 1) {
                return iface;
            }
        }
        return null;
    }

    private UsbInterface findVsInterface(UsbDevice dev) {
        int count = dev.getInterfaceCount();
        for (int i = 0; i < count; i++) {
            UsbInterface iface = dev.getInterface(i);
            if (iface.getInterfaceClass() == UsbConstants.USB_CLASS_VIDEO && iface.getInterfaceSubclass() == 2) {
                return iface;
            }
        }
        return null;
    }

    public synchronized void requestPermissionNow() {
        UsbDevice dev = findUvcDevice();
        if (dev == null || usbManager == null) return;
        if (usbManager.hasPermission(dev)) return;
        lastPermRequestAt = System.currentTimeMillis();
        Intent permIntent = new Intent(ACTION_USB_PERMISSION);
        permIntent.setPackage(appContext.getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(appContext, 0, permIntent, PendingIntent.FLAG_UPDATE_CURRENT);
        usbManager.requestPermission(dev, pi);
        PostureConfigStore.getInstance(appContext).addLog("已发起 USB Host 直连授权请求");
    }

    public synchronized boolean ensureOpen() {
        if (!nativeLoaded) {
            statusText = "直连 UVC 引擎加载失败: " + nativeLoadError;
            return false;
        }
        if (nativeHandle != 0L && connection != null) {
            if (nativeIsRunning(nativeHandle)) {
                return true;
            }
            close();
        }

        UsbDevice dev = findUvcDevice();
        if (dev == null) {
            deviceLabel = "";
            statusText = "未检测到 USB 摄像头（请插入免驱 UVC 摄像头）";
            return false;
        }

        String prod = dev.getProductName() != null ? dev.getProductName() : "UVC Camera";
        deviceLabel = prod + " (" + String.format("0x%04X:0x%04X", dev.getVendorId(), dev.getProductId()) + ")";

        if (!usbManager.hasPermission(dev)) {
            long now = System.currentTimeMillis();
            if (now - lastPermRequestAt >= 20_000L) {
                requestPermissionNow();
            }
            statusText = "等待授权 USB 直连权限（请在电视弹窗按确认）";
            return false;
        }

        UsbDeviceConnection conn = usbManager.openDevice(dev);
        if (conn == null) {
            statusText = "无法打开 USB 设备: " + deviceLabel;
            return false;
        }

        UsbInterface vcIface = findVcInterface(dev);
        UsbInterface vsIface = findVsInterface(dev);
        if (vsIface == null) {
            conn.close();
            statusText = "设备缺少 UVC 视频流接口";
            return false;
        }

        // Force-detach kernel uvcvideo driver so buggy TV Camera2 HAL cannot interfere
        if (vcIface != null) {
            conn.claimInterface(vcIface, true);
        }
        boolean claimedVs = conn.claimInterface(vsIface, true);
        if (!claimedVs) {
            if (vcIface != null) conn.releaseInterface(vcIface);
            conn.close();
            statusText = "无法独占 USB 视频接口（正被其他驱动占用）";
            return false;
        }

        byte[] rawDesc = conn.getRawDescriptors();
        int fd = conn.getFileDescriptor();
        // 640x360 MJPEG Burst-Grab-Idle: ~45KB/frame, prevents 500mA USB bus brownouts
        long handle = nativeStart(fd, rawDesc, vsIface.getId(), 640, 360);
        if (handle == 0L) {
            conn.releaseInterface(vsIface);
            if (vcIface != null) conn.releaseInterface(vcIface);
            conn.close();
            statusText = "UVC MJPEG 描述符解析或启动失败";
            return false;
        }

        currentDevice = dev;
        connection = conn;
        claimedVcIface = vcIface;
        claimedVsIface = vsIface;
        nativeHandle = handle;
        lastConsumedFrame = 0L;

        String info = nativeGetInfo(handle);
        if (info != null && info.contains("|")) {
            sizeStr = info.split("\\|")[0];
        }
        statusText = "USB Host 直连 UVC 运行中 (" + sizeStr + " MJPG)";
        PostureConfigStore.getInstance(appContext).addLog("USB Host 直连 UVC 已启动: " + info);
        return true;
    }

    public synchronized byte[] grabFreshJpeg() {
        if (nativeHandle == 0L) return null;
        long fc = nativeGetFrameCount(nativeHandle);
        String info = nativeGetInfo(nativeHandle);
        if (info != null && !info.isEmpty()) {
            String[] parts = info.split("\\|");
            if (parts.length > 0) sizeStr = parts[0];
            if (parts.length >= 4) statusText = parts[3] + " (" + parts[1] + ", " + parts[2] + ")";
        }
        if (fc <= lastConsumedFrame) {
            return null;
        }
        byte[] jpg = nativeGetLatestJpeg(nativeHandle);
        if (jpg != null && jpg.length > 512) {
            lastConsumedFrame = fc;
            return jpg;
        }
        return null;
    }

    public synchronized void close() {
        if (nativeHandle != 0L) {
            try { nativeStop(nativeHandle); } catch (Exception ignored) {}
            nativeHandle = 0L;
        }
        if (connection != null) {
            if (claimedVsIface != null) {
                try { connection.releaseInterface(claimedVsIface); } catch (Exception ignored) {}
                claimedVsIface = null;
            }
            if (claimedVcIface != null) {
                try { connection.releaseInterface(claimedVcIface); } catch (Exception ignored) {}
                claimedVcIface = null;
            }
            try { connection.close(); } catch (Exception ignored) {}
            connection = null;
        }
        currentDevice = null;
        lastConsumedFrame = 0L;
    }
}
