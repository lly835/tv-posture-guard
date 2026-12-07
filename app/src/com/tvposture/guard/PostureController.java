package com.tvposture.guard;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Controls kid-friendly TV warning pills, animated full-screen blackout overlays,
 * transient media AudioFocus pausing, and automatic STREAM_MUSIC mute fallback.
 */
public class PostureController {
    private static PostureController instance;
    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AudioManager audioManager;
    private final WindowManager windowManager;

    private View blackoutOverlayView;
    private View warnBannerView;
    private Runnable dismissWarnTask;
    private AudioFocusRequest audioFocusRequest;
    private final AudioManager.OnAudioFocusChangeListener dummyFocusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int focusChange) {}
            };

    private volatile boolean blackoutActive = false;
    private volatile String activeMode = "none";
    private volatile long blackoutSince = 0L;
    private volatile boolean wePausedPlayback = false;
    private volatile boolean weMutedMusic = false;

    private PostureController(Context context) {
        this.appContext = context.getApplicationContext();
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        this.windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
    }

    public static synchronized PostureController getInstance(Context context) {
        if (instance == null) {
            instance = new PostureController(context);
        }
        return instance;
    }

    public boolean isBlackoutActive() {
        return blackoutActive || BlackoutActivity.isShowing();
    }

    public String getActiveMode() {
        return activeMode;
    }

    public long getBlackoutSince() {
        return blackoutSince;
    }

    public boolean isMusicActive() {
        return audioManager != null && audioManager.isMusicActive();
    }

    /**
     * Silently clear all overlays when the TV enters standby (prevents STR wake conflicts).
     */
    public void clearAllOverlaysSilently() {
        blackoutActive = false;
        activeMode = "none";
        blackoutSince = 0L;
        wePausedPlayback = false;
        restoreMusicUnmute();
        abandonAudioFocus();
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                removeWarnBannerLocked();
                removeOverlayBlackoutLocked();
                BlackoutActivity.dismissIfShowing();
            }
        });
    }

    public void showWarning(final String message, final long durationMs) {
        String text = (message != null && !message.trim().isEmpty())
                ? message
                : "🪑 ⬆️  坐直直哦！ ✨";
        showTopPill(text, "#EBF59E0B", "#0F172A", Math.max(1800L, durationMs));
    }

    public void showPraisePill() {
        showTopPill("🌟 坐得真棒！ 👍", "#EB10B981", "#FFFFFF", 2000L);
    }

    private void showTopPill(final String text, final String bgHex, final String textHex, final long durationMs) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!Settings.canDrawOverlays(appContext) || windowManager == null) {
                    return;
                }
                removeWarnBannerLocked();

                TextView tv = new TextView(appContext);
                tv.setText(text);
                tv.setTextColor(Color.parseColor(textHex));
                tv.setTextSize(28);
                tv.setTypeface(null, Typeface.BOLD);
                tv.setPadding(dp(30), dp(14), dp(30), dp(14));
                tv.setGravity(Gravity.CENTER);

                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.parseColor(bgHex));
                bg.setCornerRadius(dp(40));
                bg.setStroke(dp(3), Color.WHITE);
                tv.setBackground(bg);

                int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = dp(32);

                try {
                    windowManager.addView(tv, lp);
                    warnBannerView = tv;
                    dismissWarnTask = new Runnable() {
                        @Override
                        public void run() {
                            removeWarnBannerLocked();
                        }
                    };
                    mainHandler.postDelayed(dismissWarnTask, durationMs);
                    PostureConfigStore.getInstance(appContext).addLog("显示提示胶囊：" + text);
                } catch (Exception e) {
                    PostureConfigStore.getInstance(appContext).addLog("显示提示胶囊失败: " + e.getMessage());
                }
            }
        });
    }

    public void pauseAndBlackout(final String mode, final String message) {
        final String useMode = "activity".equalsIgnoreCase(mode) ? "activity" : "overlay";
        final String tip = (message != null && !message.trim().isEmpty()) ? message : "坐直直哦 ✨";

        if (blackoutActive && useMode.equals(activeMode)) {
            return;
        }

        blackoutActive = true;
        activeMode = useMode;
        blackoutSince = System.currentTimeMillis();

        final boolean wasPlaying = (audioManager != null && audioManager.isMusicActive());

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                removeWarnBannerLocked();
                if ("overlay".equals(useMode)) {
                    BlackoutActivity.dismissIfShowing();
                    wePausedPlayback = wasPlaying;
                    // 1. Grab transient media audio focus -> triggers AUDIOFOCUS_LOSS_TRANSIENT on players
                    requestTransientAudioFocus();
                    // 2. Also dispatch standard media pause key
                    sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE);
                    showOverlayBlackoutLocked(tip);
                    // 3. Fallback safety: if player ignores AudioFocus/MediaKey and audio still plays after 350ms, mute STREAM_MUSIC
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (blackoutActive && audioManager != null && audioManager.isMusicActive()) {
                                muteMusicForBlackout();
                                PostureConfigStore.getInstance(appContext).addLog("播放器未响应焦点暂停，已自动静音遮罩期间背景音");
                            }
                        }
                    }, 350L);
                } else {
                    wePausedPlayback = wasPlaying;
                    sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE);
                    requestTransientAudioFocus();
                    removeOverlayBlackoutLocked();
                    Intent it = new Intent(appContext, BlackoutActivity.class);
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_NO_ANIMATION
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    it.putExtra("message", tip);
                    appContext.startActivity(it);
                }
            }
        });
        PostureConfigStore.getInstance(appContext).addLog("触发电视黑屏暂停 (mode=" + useMode + ", tip=" + tip + ")");
    }

    public void resumePlayback() {
        final boolean wasBlackout = isBlackoutActive();
        final String prevMode = activeMode;
        final boolean shouldTapResume = wePausedPlayback;
        blackoutActive = false;
        activeMode = "none";
        blackoutSince = 0L;
        wePausedPlayback = false;

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                removeWarnBannerLocked();
                removeOverlayBlackoutLocked();
                BlackoutActivity.dismissIfShowing();
            }
        });

        restoreMusicUnmute();
        abandonAudioFocus();

        long delayMs = "activity".equals(prevMode) ? 400L : 220L;
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                boolean currentlyPlaying = (audioManager != null && audioManager.isMusicActive());
                if (shouldTapResume && !currentlyPlaying) {
                    sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY);
                }
                if (wasBlackout) {
                    showPraisePill();
                }
            }
        }, delayMs);

        PostureConfigStore.getInstance(appContext).addLog("坐姿恢复，解除黑屏并恢复播放");
    }

    public static View buildKidBlackoutLayout(Context ctx, String shortTitle) {
        float density = ctx.getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#060913"));
        root.setGravity(Gravity.CENTER);
        root.setPadding(Math.round(40 * density), Math.round(30 * density),
                Math.round(40 * density), Math.round(30 * density));

        PostureCartoonView cartoon = new PostureCartoonView(ctx);
        LinearLayout.LayoutParams cartoonLp = new LinearLayout.LayoutParams(
                Math.round(680 * density), Math.round(280 * density));
        cartoon.setLayoutParams(cartoonLp);
        root.addView(cartoon);

        TextView title = new TextView(ctx);
        title.setText(shortTitle != null && !shortTitle.isEmpty() ? shortTitle : "坐直直哦 ✨");
        title.setTextColor(Color.parseColor("#FEF08A"));
        title.setTextSize(38);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, Math.round(22 * density), 0, 0);
        root.addView(title);

        TextView sub = new TextView(ctx);
        sub.setText("坐好后自动继续播放");
        sub.setTextColor(Color.parseColor("#64748B"));
        sub.setTextSize(15);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Math.round(10 * density), 0, 0);
        root.addView(sub);

        return root;
    }

    private void showOverlayBlackoutLocked(String tip) {
        if (!Settings.canDrawOverlays(appContext) || windowManager == null) {
            return;
        }
        removeOverlayBlackoutLocked();

        View root = buildKidBlackoutLayout(appContext, tip);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.CENTER;

        try {
            windowManager.addView(root, lp);
            blackoutOverlayView = root;
        } catch (Exception e) {
            PostureConfigStore.getInstance(appContext).addLog("悬浮黑屏失败: " + e.getMessage());
        }
    }

    private void removeOverlayBlackoutLocked() {
        if (blackoutOverlayView != null && windowManager != null) {
            try {
                windowManager.removeViewImmediate(blackoutOverlayView);
            } catch (Exception ignored) {}
            blackoutOverlayView = null;
        }
    }

    private void removeWarnBannerLocked() {
        if (dismissWarnTask != null) {
            mainHandler.removeCallbacks(dismissWarnTask);
            dismissWarnTask = null;
        }
        if (warnBannerView != null && windowManager != null) {
            try {
                windowManager.removeViewImmediate(warnBannerView);
            } catch (Exception ignored) {}
            warnBannerView = null;
        }
    }

    private void sendMediaKey(int keyCode) {
        if (audioManager == null) return;
        try {
            long now = SystemClock.uptimeMillis();
            KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0);
            KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0);
            audioManager.dispatchMediaKeyEvent(down);
            audioManager.dispatchMediaKeyEvent(up);
        } catch (Exception ignored) {}
    }

    private void muteMusicForBlackout() {
        if (audioManager == null || weMutedMusic) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
            } else {
                audioManager.setStreamMute(AudioManager.STREAM_MUSIC, true);
            }
            weMutedMusic = true;
        } catch (Exception ignored) {}
    }

    private void restoreMusicUnmute() {
        if (audioManager == null || !weMutedMusic) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
            } else {
                audioManager.setStreamMute(AudioManager.STREAM_MUSIC, false);
            }
        } catch (Exception ignored) {}
        weMutedMusic = false;
    }

    private void requestTransientAudioFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                .build())
                        .setAcceptsDelayedFocusGain(false)
                        .setWillPauseWhenDucked(true)
                        .setOnAudioFocusChangeListener(dummyFocusListener)
                        .build();
                audioManager.requestAudioFocus(audioFocusRequest);
            } else {
                audioManager.requestAudioFocus(dummyFocusListener,
                        AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
        } catch (Exception ignored) {}
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
                audioManager.abandonAudioFocusRequest(audioFocusRequest);
                audioFocusRequest = null;
            } else {
                audioManager.abandonAudioFocus(dummyFocusListener);
            }
        } catch (Exception ignored) {}
    }

    private int dp(int v) {
        return Math.round(v * appContext.getResources().getDisplayMetrics().density);
    }
}
