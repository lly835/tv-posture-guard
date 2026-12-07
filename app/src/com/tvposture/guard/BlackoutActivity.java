package com.tvposture.guard;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.WindowManager;

public class BlackoutActivity extends Activity {
    private static volatile BlackoutActivity activeInstance;

    public static void dismissIfShowing() {
        final BlackoutActivity act = activeInstance;
        if (act != null) {
            act.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!act.isFinishing()) {
                        act.finish();
                        act.overridePendingTransition(0, 0);
                    }
                }
            });
        }
    }

    public static boolean isShowing() {
        BlackoutActivity act = activeInstance;
        return act != null && !act.isFinishing();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        String msg = getIntent() != null ? getIntent().getStringExtra("message") : null;
        setContentView(PostureController.buildKidBlackoutLayout(this, msg));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String msg = intent != null ? intent.getStringExtra("message") : null;
        setContentView(PostureController.buildKidBlackoutLayout(this, msg));
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.onDestroy();
    }
}
