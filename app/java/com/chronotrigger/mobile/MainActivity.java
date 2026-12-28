package com.chronotrigger.mobile;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** Menu screen: copies bundled assets on first run and launches the game. */
public class MainActivity extends Activity {
    private static final String TAG = "CTMobile";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String error = null;
        try {
            prepareFiles();
        } catch (Throwable t) {
            Log.e(TAG, "prepareFiles failed", t);
            error = t.toString();
        }
        buildUi(error);
        goFullscreen();
    }

    @Override
    protected void onResume() {
        super.onResume();
        goFullscreen();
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

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void prepareFiles() throws Exception {
        File files = getFilesDir();
        String[] langs = { "ptbr", "en" };
        for (String lang : langs) {
            File dir = new File(new File(files, "roms"), lang);
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "Chrono Trigger (USA).sfc");
            if (!out.exists() || out.length() != 4194304L) {
                copyAsset(lang + "/Chrono Trigger (USA).sfc", out);
            }
        }
        File saves = new File(files, "saves");
        if (!saves.exists()) saves.mkdirs();
        File srm = new File(saves, "Chrono Trigger (USA).srm");
        if (!srm.exists() || srm.length() == 0) {
            copyAsset("saves/Chrono Trigger (USA).srm", srm);
        }
        Log.i(TAG, "files ready at " + files.getAbsolutePath());
    }

    private void copyAsset(String name, File dst) throws Exception {
        InputStream in = getAssets().open(name);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { out.close(); } catch (Throwable ignored) {}
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private TextView makeButton(String label, boolean primary, float textSp, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setGravity(Gravity.CENTER);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(18), dp(13), dp(18), dp(13));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        if (primary) {
            bg.setColor(0xFFF2C14E);
            tv.setTextColor(0xFF1A1508);
        } else {
            bg.setColor(0xFF232A4D);
            bg.setStroke(dp(1.5f), 0xFF4A5590);
            tv.setTextColor(0xFFE8ECFF);
        }
        tv.setBackground(bg);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(l);
        return tv;
    }

    private void buildUi(String error) {
        FrameLayout root = new FrameLayout(this);
        GradientDrawable bgRoot = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF0B1026, 0xFF1D2140 });
        root.setBackground(bgRoot);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo_banner);
        logo.setContentDescription("Chrono Trigger");
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        logoLp.bottomMargin = dp(2);
        panel.addView(logo, logoLp);

        TextView sub = new TextView(this);
        sub.setText("Versão mobile  ·  Super Nintendo  ·  Snes9x 1.63");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sub.setTextColor(0xFFB8C0E0);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        subLp.bottomMargin = dp(14);
        panel.addView(sub, subLp);

        TextView playPt = makeButton("▶  Jogar — Português (Brasil)", true, 19f, v -> startGame("ptbr"));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp1.bottomMargin = dp(10);
        panel.addView(playPt, lp1);

        TextView playEn = makeButton("▶  Jogar — English (original)", false, 15f, v -> startGame("en"));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp2.bottomMargin = dp(14);
        panel.addView(playEn, lp2);

        TextView info = new TextView(this);
        info.setText("Controles de toque: D-pad, A/B/X/Y, L/R, Start/Select e SAIR.\n"
                + "O save do PC já vem incluído e é compartilhado entre os dois idiomas.\n"
                + "Também funciona com controle Bluetooth e teclado (WASD + J K L I).");
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        info.setTextColor(0xFF9AA3C7);
        info.setGravity(Gravity.CENTER);
        info.setLineSpacing(0f, 1.15f);
        panel.addView(info);

        if (error != null) {
            TextView err = new TextView(this);
            err.setText("Erro ao preparar arquivos: " + error);
            err.setTextColor(0xFFFF8080);
            err.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            err.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(10);
            panel.addView(err, elp);
        }

        TextView exit = new TextView(this);
        exit.setText("Sair");
        exit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        exit.setTextColor(0xFF9AA3C7);
        exit.setGravity(Gravity.CENTER);
        exit.setPadding(dp(14), dp(10), dp(14), dp(10));
        exit.setClickable(true);
        exit.setFocusable(true);
        exit.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams elp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        elp2.topMargin = dp(8);
        panel.addView(exit, elp2);

        int panelW = Math.min((int) (getResources().getDisplayMetrics().widthPixels * 0.84f), dp(560));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(panelW, LinearLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(panel, plp);
        setContentView(root);
    }

    private void startGame(String lang) {
        Intent i = new Intent(this, GameActivity.class);
        i.putExtra("lang", lang);
        startActivity(i);
    }
}
