package com.chronotrigger.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.io.File;

/** Fullscreen game screen: GL view + touch gamepad overlay. */
public class GameActivity extends Activity implements PadView.Listener {
    private static final String TAG = "CTMobile";

    private GameView gameView;
    private PadView padView;
    private int keyMask = 0;
    private boolean exitDialogShowing = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String lang = getIntent().getStringExtra("lang");
        if (lang == null || !lang.equals("en")) lang = "ptbr";
        File rom = new File(new File(new File(getFilesDir(), "roms"), lang), "Chrono Trigger (USA).sfc");
        if (!rom.exists()) {
            Log.e(TAG, "ROM not found: " + rom);
            finish();
            return;
        }
        Log.i(TAG, "starting game lang=" + lang + " rom=" + rom);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        gameView = new GameView(this, rom.getAbsolutePath(), getFilesDir());
        root.addView(gameView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        padView = new PadView(this);
        padView.setListener(this);
        root.addView(padView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        goFullscreen();
        gameView.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        goFullscreen();
        if (gameView != null) gameView.onResumeGame();
    }

    @Override
    protected void onPause() {
        // Drop any held inputs so nothing stays pressed when we come back.
        if (padView != null) padView.cancelTouches();
        if (keyMask != 0) {
            keyMask = 0;
            applyKeyMask();
        }
        if (gameView != null) gameView.onPauseGame();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (gameView != null) gameView.destroyGame();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) goFullscreen();
    }

    @SuppressWarnings("deprecation")
    private void goFullscreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    /* ---------------- touch pad callbacks ---------------- */

    @Override
    public void onMaskChanged(int padMask) {
        if (gameView != null) gameView.setPadMask(padMask);
    }

    @Override
    public void onExitRequested() {
        if (exitDialogShowing || isFinishing()) return;
        exitDialogShowing = true;
        // The dialog window will receive the remaining key/touch events, so
        // release everything now to avoid stuck buttons if the player cancels.
        if (padView != null) padView.cancelTouches();
        if (keyMask != 0) {
            keyMask = 0;
            applyKeyMask();
        }
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Sair do jogo?")
                .setMessage("Seu progresso é salvo automaticamente.")
                .setPositiveButton("Sair", (d, which) -> {
                    exitDialogShowing = false;
                    finish();
                })
                .setNegativeButton("Cancelar", (d, which) -> {
                    exitDialogShowing = false;
                    goFullscreen();
                })
                .setOnCancelListener(d -> {
                    exitDialogShowing = false;
                    goFullscreen();
                })
                .create();
        dlg.show();
    }

    /* ---------------- physical keyboard / gamepad ---------------- */

    private static int keyToBit(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_W:
            case KeyEvent.KEYCODE_DPAD_UP:
                return 1 << PadView.UP;
            case KeyEvent.KEYCODE_S:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return 1 << PadView.DOWN;
            case KeyEvent.KEYCODE_A:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return 1 << PadView.LEFT;
            case KeyEvent.KEYCODE_D:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return 1 << PadView.RIGHT;
            case KeyEvent.KEYCODE_I:
            case KeyEvent.KEYCODE_BUTTON_X:
                return 1 << PadView.X;
            case KeyEvent.KEYCODE_J:
            case KeyEvent.KEYCODE_BUTTON_Y:
                return 1 << PadView.Y;
            case KeyEvent.KEYCODE_K:
            case KeyEvent.KEYCODE_BUTTON_B:
                return 1 << PadView.B;
            case KeyEvent.KEYCODE_L:
            case KeyEvent.KEYCODE_BUTTON_A:
                return 1 << PadView.A;
            case KeyEvent.KEYCODE_Q:
            case KeyEvent.KEYCODE_BUTTON_L1:
                return 1 << PadView.L;
            case KeyEvent.KEYCODE_E:
            case KeyEvent.KEYCODE_BUTTON_R1:
                return 1 << PadView.R;
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_BUTTON_START:
                return 1 << PadView.START;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                return 1 << PadView.SELECT;
            default:
                return 0;
        }
    }

    private void applyKeyMask() {
        if (gameView != null) gameView.setKeyMask(keyMask);
        if (padView != null) padView.setPadMask(keyMask);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int bit = keyToBit(keyCode);
        if (bit != 0) {
            keyMask |= bit;
            applyKeyMask();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        int bit = keyToBit(keyCode);
        if (bit != 0) {
            keyMask &= ~bit;
            applyKeyMask();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }
}
