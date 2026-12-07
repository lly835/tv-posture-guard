package com.tvposture.guard;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight zero-dependency embedded HTTP server (:8899) for mobile phone management on LAN.
 */
public class WebAdminServer {
    private final Context context;
    private final int port;
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService pool;

    public WebAdminServer(Context context, int port) {
        this.context = context.getApplicationContext();
        this.port = port;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        pool = Executors.newFixedThreadPool(4);
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    serverSocket = new ServerSocket(port);
                    PostureConfigStore.getInstance(context).addLog("手机管理网页已启动: http://" + getLocalIpAddress() + ":" + port);
                    while (running) {
                        final Socket client = serverSocket.accept();
                        if (pool != null && !pool.isShutdown()) {
                            pool.execute(new Runnable() {
                                @Override
                                public void run() {
                                    handleClient(client);
                                }
                            });
                        }
                    }
                } catch (Exception e) {
                    if (running) {
                        PostureConfigStore.getInstance(context).addLog("网页服务异常: " + e.getMessage());
                    }
                }
            }
        }, "WebAdminAccept");
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Exception ignored) {}
            serverSocket = null;
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(8000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
            int prev3 = 0, prev2 = 0, prev1 = 0, cur;
            while ((cur = in.read()) != -1) {
                headerBuf.write(cur);
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && cur == '\n') {
                    break;
                }
                prev3 = prev2;
                prev2 = prev1;
                prev1 = cur;
                if (headerBuf.size() > 32768) break;
            }
            if (headerBuf.size() == 0) return;

            String headerStr = new String(headerBuf.toByteArray(), StandardCharsets.UTF_8);
            String[] lines = headerStr.split("\r\n");
            if (lines.length == 0) return;
            String[] reqParts = lines[0].split(" ");
            if (reqParts.length < 2) return;

            String method = reqParts[0].toUpperCase(Locale.US);
            String rawPath = reqParts[1];
            int qIdx = rawPath.indexOf('?');
            String path = qIdx >= 0 ? rawPath.substring(0, qIdx) : rawPath;
            String query = qIdx >= 0 ? rawPath.substring(qIdx + 1) : "";

            int contentLength = 0;
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.US);
                    String v = lines[i].substring(colon + 1).trim();
                    if ("content-length".equals(k)) {
                        try { contentLength = Integer.parseInt(v); } catch (Exception ignored) {}
                    }
                }
            }

            byte[] bodyBytes = new byte[0];
            if (contentLength > 0 && contentLength < 8 * 1024 * 1024) {
                bodyBytes = new byte[contentLength];
                int readTotal = 0;
                while (readTotal < contentLength) {
                    int r = in.read(bodyBytes, readTotal, contentLength - readTotal);
                    if (r == -1) break;
                    readTotal += r;
                }
            }

            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                sendResponse(out, 200, "text/html; charset=utf-8", loadAdminHtml());
            } else if ("GET".equals(method) && "/api/status".equals(path)) {
                sendJson(out, 200, buildStatusJson());
            } else if ("POST".equals(method) && "/api/config".equals(path)) {
                String body = new String(bodyBytes, StandardCharsets.UTF_8);
                JSONObject json = new JSONObject(body);
                PostureConfigStore.getInstance(context).updateFromJson(json);
                PostureConfigStore.getInstance(context).addLog("通过手机网页更新了坐姿检测配置");
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("config", PostureConfigStore.getInstance(context).toJson());
                sendJson(out, 200, ok);
            } else if ("POST".equals(method) && "/api/posture/warn".equals(path)) {
                String body = bodyBytes.length > 0 ? new String(bodyBytes, StandardCharsets.UTF_8) : "{}";
                JSONObject json = new JSONObject(body);
                String msg = json.optString("message", "");
                long dur = json.optLong("durationMs", 3500L);
                PostureController.getInstance(context).showWarning(msg, dur);
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("message", "已发送顶部提醒");
                sendJson(out, 200, ok);
            } else if ("POST".equals(method) && "/api/posture/pause".equals(path)) {
                String body = bodyBytes.length > 0 ? new String(bodyBytes, StandardCharsets.UTF_8) : "{}";
                JSONObject json = new JSONObject(body);
                String mode = json.optString("mode", "overlay");
                String msg = json.optString("message", "");
                PostureController.getInstance(context).pauseAndBlackout(mode, msg);
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("message", "已触发黑屏暂停");
                sendJson(out, 200, ok);
            } else if ("POST".equals(method) && "/api/posture/resume".equals(path)) {
                PostureController.getInstance(context).resumePlayback();
                LocalPostureEngine.getInstance(context).resetStateMachine();
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("message", "已解除黑屏并恢复播放");
                sendJson(out, 200, ok);
            } else if ("GET".equals(method) && "/api/preview.jpg".equals(path)) {
                byte[] jpg = LocalPostureEngine.getInstance(context).getLastPreviewJpeg();
                if (jpg == null) {
                    sendResponse(out, 204, "text/plain", new byte[0]);
                } else {
                    sendResponse(out, 200, "image/jpeg", jpg);
                }
            } else if ("GET".equals(method) && "/api/last_blackout.jpg".equals(path)) {
                byte[] jpg = LocalPostureEngine.getInstance(context).getLastBlackoutJpeg();
                if (jpg == null) {
                    sendResponse(out, 204, "text/plain", new byte[0]);
                } else {
                    sendResponse(out, 200, "image/jpeg", jpg);
                }
            } else if ("POST".equals(method) && "/api/posture/benchmark".equals(path)) {
                JSONObject bench = LocalPostureEngine.getInstance(context).runBenchmark(5);
                JSONObject ok = new JSONObject();
                ok.put("ok", true);
                ok.put("benchmark", bench);
                ok.put("message", "本机 5 帧平均 " + bench.optDouble("avgMs") + "ms (最慢 " + bench.optDouble("maxMs") + "ms)");
                sendJson(out, 200, ok);
            } else if ("POST".equals(method) && "/api/posture/analyze".equals(path)) {
                if (bodyBytes.length == 0) {
                    JSONObject err = new JSONObject();
                    err.put("ok", false);
                    err.put("error", "未收到图片数据");
                    sendJson(out, 400, err);
                } else {
                    boolean triggerTv = query.contains("trigger_tv=1");
                    JSONObject res = LocalPostureEngine.getInstance(context).analyzeJpeg(bodyBytes, false, triggerTv);
                    JSONObject ok = new JSONObject();
                    ok.put("ok", true);
                    ok.put("result", res);
                    sendJson(out, 200, ok);
                }
            } else {
                JSONObject nf = new JSONObject();
                nf.put("error", "Not Found");
                sendJson(out, 404, nf);
            }
        } catch (Exception e) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                sendJson(socket.getOutputStream(), 500, err);
            } catch (Exception ignored) {}
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private JSONObject buildStatusJson() throws Exception {
        PostureConfigStore store = PostureConfigStore.getInstance(context);
        UsbCameraMonitor cam = UsbCameraMonitor.getInstance(context);
        PostureController pc = PostureController.getInstance(context);
        LocalPostureEngine ai = LocalPostureEngine.getInstance(context);

        JSONObject root = new JSONObject();
        root.put("device", Build.MANUFACTURER + " " + Build.MODEL + " (Android " + Build.VERSION.RELEASE + ")");
        root.put("ip", getLocalIpAddress());
        root.put("port", port);
        root.put("overlayGranted", Settings.canDrawOverlays(context));
        root.put("blackoutActive", pc.isBlackoutActive());

        JSONObject camObj = new JSONObject();
        camObj.put("detected", cam.isCameraDetected());
        camObj.put("open", cam.isCameraOpen());
        camObj.put("deviceLabel", cam.getDetectedCameraId());
        camObj.put("captureSize", cam.getCaptureSizeStr());
        camObj.put("statusText", cam.getStatusText());
        camObj.put("lastAnalyzeOkAt", cam.getLastAnalyzeOkAt());
        root.put("camera", camObj);

        root.put("ai", ai.getStatusJson());
        root.put("config", store.toJson());
        root.put("logs", store.getLogsJson());
        return root;
    }

    private byte[] loadAdminHtml() throws Exception {
        InputStream is = context.getResources().openRawResource(R.raw.admin);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        is.close();
        return baos.toByteArray();
    }

    private void sendJson(OutputStream out, int code, JSONObject json) throws Exception {
        sendResponse(out, code, "application/json; charset=utf-8", json.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void sendResponse(OutputStream out, int code, String contentType, byte[] body) throws Exception {
        String statusText = code == 200 ? "OK" : (code == 204 ? "No Content" : (code == 400 ? "Bad Request" : (code == 404 ? "Not Found" : "Error")));
        String headers = "HTTP/1.1 " + code + " " + statusText + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    public static String getLocalIpAddress() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "127.0.0.1";
    }
}
