package com.tvposture.guard;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Clean Android TV Leanback dashboard displaying live local AI posture status,
 * USB camera status, overlay permission check, and LAN QR code for mobile configuration.
 */
public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView statusTitle;
    private TextView statusDetail;
    private TextView camDetail;
    private TextView urlText;
    private ImageView qrView;
    private Button toggleBtn;
    private String lastQrUrl = "";

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            handler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ensureForegroundService();
        setContentView(buildRootView());
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ensureForegroundService();
        handler.removeCallbacks(refreshTask);
        handler.post(refreshTask);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refreshTask);
    }

    private void ensureForegroundService() {
        Intent svc = new Intent(this, PostureForegroundService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
        } catch (Exception ignored) {}
    }

    private View buildRootView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(Color.parseColor("#0B1120"));
        root.setPadding(dp(42), dp(36), dp(42), dp(36));
        root.setGravity(Gravity.CENTER_VERTICAL);

        // Left column: status + controls
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f);
        leftLp.rightMargin = dp(32);
        left.setLayoutParams(leftLp);

        TextView title = new TextView(this);
        title.setText("电视 AI 坐姿守护");
        title.setTextColor(Color.WHITE);
        title.setTextSize(32);
        title.setTypeface(null, Typeface.BOLD);
        left.addView(title);

        TextView sub = new TextView(this);
        sub.setText("纯电视本机离线运行 · Direct UVC + YOLOv8n-Pose ONNX · 支持 STR 秒开");
        sub.setTextColor(Color.parseColor("#94A3B8"));
        sub.setTextSize(14);
        sub.setPadding(0, dp(6), 0, dp(20));
        left.addView(sub);

        // Status card
        LinearLayout statusCard = makeCard("#162033");
        statusTitle = new TextView(this);
        statusTitle.setTextSize(20);
        statusTitle.setTypeface(null, Typeface.BOLD);
        statusCard.addView(statusTitle);

        statusDetail = new TextView(this);
        statusDetail.setTextColor(Color.parseColor("#CBD5E1"));
        statusDetail.setTextSize(14);
        statusDetail.setPadding(0, dp(8), 0, 0);
        statusCard.addView(statusDetail);

        camDetail = new TextView(this);
        camDetail.setTextColor(Color.parseColor("#94A3B8"));
        camDetail.setTextSize(13);
        camDetail.setPadding(0, dp(8), 0, 0);
        statusCard.addView(camDetail);
        left.addView(statusCard);

        // Action buttons row
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(22), 0, 0);

        toggleBtn = makeTvButton("暂停监测", "#2563EB", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PostureConfigStore st = PostureConfigStore.getInstance(MainActivity.this);
                st.setEnabled(!st.isEnabled());
                refreshUi();
            }
        });
        btnRow.addView(toggleBtn);

        Button usbBtn = makeTvButton("USB 授权", "#059669", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UsbCameraMonitor.getInstance(MainActivity.this).requestUsbPermissionNow();
            }
        });
        btnRow.addView(usbBtn);

        Button testBtn = makeTvButton("测试黑屏(3秒)", "#D97706", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PostureController.getInstance(MainActivity.this).pauseAndBlackout("overlay", "坐直直哦 ✨");
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        PostureController.getInstance(MainActivity.this).resumePlayback();
                    }
                }, 3000L);
            }
        });
        btnRow.addView(testBtn);

        Button overlayBtn = makeTvButton("悬浮窗权限", "#475569", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(MainActivity.this)) {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception ignored) {}
                }
            }
        });
        btnRow.addView(overlayBtn);

        left.addView(btnRow);
        root.addView(left);

        // Right column: QR code card
        LinearLayout qrCard = new LinearLayout(this);
        qrCard.setOrientation(LinearLayout.VERTICAL);
        qrCard.setGravity(Gravity.CENTER_HORIZONTAL);
        qrCard.setPadding(dp(24), dp(24), dp(24), dp(24));
        GradientDrawable qrBg = new GradientDrawable();
        qrBg.setColor(Color.WHITE);
        qrBg.setCornerRadius(dp(18));
        qrCard.setBackground(qrBg);
        LinearLayout.LayoutParams qrCardLp = new LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT);
        qrCard.setLayoutParams(qrCardLp);

        TextView qrTitle = new TextView(this);
        qrTitle.setText("手机扫码调参 & 看预览");
        qrTitle.setTextColor(Color.parseColor("#0F172A"));
        qrTitle.setTextSize(17);
        qrTitle.setTypeface(null, Typeface.BOLD);
        qrCard.addView(qrTitle);

        TextView qrSub = new TextView(this);
        qrSub.setText("需连接同一家庭 Wi-Fi");
        qrSub.setTextColor(Color.parseColor("#64748B"));
        qrSub.setTextSize(12);
        qrSub.setPadding(0, dp(4), 0, dp(14));
        qrCard.addView(qrSub);

        qrView = new ImageView(this);
        LinearLayout.LayoutParams qvLp = new LinearLayout.LayoutParams(dp(210), dp(210));
        qrView.setLayoutParams(qvLp);
        qrCard.addView(qrView);

        urlText = new TextView(this);
        urlText.setTextColor(Color.parseColor("#2563EB"));
        urlText.setTextSize(14);
        urlText.setTypeface(null, Typeface.BOLD);
        urlText.setPadding(0, dp(12), 0, 0);
        qrCard.addView(urlText);

        root.addView(qrCard);
        return root;
    }

    private void refreshUi() {
        PostureConfigStore st = PostureConfigStore.getInstance(this);
        UsbCameraMonitor cam = UsbCameraMonitor.getInstance(this);
        boolean enabled = st.isEnabled();
        boolean overlayOk = Settings.canDrawOverlays(this);

        statusTitle.setText(enabled ? "✅ 坐姿监测运行中（100% 本机离线）" : "⏸ 坐姿监测已暂停");
        statusTitle.setTextColor(enabled ? Color.parseColor("#34D399") : Color.parseColor("#FBBF24"));
        toggleBtn.setText(enabled ? "暂停监测" : "开启监测");

        String permStr = overlayOk ? "悬浮黑屏权限：已授权" : "⚠ 悬浮黑屏权限未授权（请点击右侧按钮或 ADB 授予）";
        statusDetail.setText(permStr + "  |  近距红线 y=" + st.getTooCloseY()
                + "  |  无人黑屏：" + (st.isPauseOnNobody() ? "开" : "关"));
        camDetail.setText("摄像头：" + cam.getStatusText());

        String url = "http://" + WebAdminServer.getLocalIpAddress() + ":" + PostureForegroundService.WEB_PORT;
        urlText.setText(url);
        if (!url.equals(lastQrUrl)) {
            lastQrUrl = url;
            try {
                Bitmap qr = QrCodeGenerator.generateBitmap(url, dp(210));
                if (qr != null) qrView.setImageBitmap(qr);
            } catch (Exception ignored) {}
        }
    }

    private LinearLayout makeCard(String bgHex) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(20), dp(18), dp(20), dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.parseColor("#334155"));
        ll.setBackground(bg);
        return ll;
    }

    private Button makeTvButton(String text, String colorHex, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setPadding(dp(18), dp(10), dp(18), dp(10));

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.parseColor(colorHex));
        normal.setCornerRadius(dp(10));

        GradientDrawable focused = new GradientDrawable();
        focused.setColor(Color.parseColor(colorHex));
        focused.setCornerRadius(dp(10));
        focused.setStroke(dp(3), Color.parseColor("#FACC15"));

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{}, normal);
        b.setBackground(sld);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(12);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
