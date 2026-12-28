package com.chronotrigger.mobile;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Renders the libretro core's frames with OpenGL ES 2.0 (nearest-neighbour,
 * 4:3 letterboxed), runs the emulation thread (paced at 60.0988 fps), streams
 * audio through AudioTrack and persists SRAM (.srm) atomically.
 */
public class GameView extends GLSurfaceView implements GLSurfaceView.Renderer {
    private static final String TAG = "CTMobile";
    public static final String SAVE_NAME = "Chrono Trigger (USA).srm";

    private final String romPath;
    private final File saveDir;
    private final File sramFile;

    // GL
    private final ByteBuffer frameBuf = ByteBuffer.allocateDirect(512 * 512 * 2);
    private int texId = 0, program = 0;
    private int aPosLoc, aUvLoc, uTexLoc, uUvMaxLoc;
    private final FloatBuffer quad;
    private int viewW = 1, viewH = 1;
    private volatile int texW = 0, texH = 0;
    private boolean glReady = false;

    // emulation / audio
    private volatile boolean running = false;
    private volatile boolean coreInited = false;
    private Thread gameThread = null;
    private Thread audioThread = null;
    private volatile AudioTrack audioTrack = null;
    private volatile int padMask = 0;
    private volatile int keyMask = 0;
    private byte[] lastSram = null;
    private long frames = 0;

    private static final String VS =
            "attribute vec4 aPos;\n" +
            "attribute vec2 aUv;\n" +
            "uniform vec2 uUvMax;\n" +
            "varying vec2 vUv;\n" +
            "void main() {\n" +
            "  gl_Position = aPos;\n" +
            "  vUv = aUv * uUvMax;\n" +
            "}\n";

    private static final String FS =
            "precision mediump float;\n" +
            "varying vec2 vUv;\n" +
            "uniform sampler2D uTex;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(uTex, vUv);\n" +
            "}\n";

    public GameView(Context context, String romPath, File filesDir) {
        super(context);
        this.romPath = romPath;
        this.saveDir = new File(filesDir, "saves");
        if (!saveDir.exists()) saveDir.mkdirs();
        this.sramFile = new File(saveDir, SAVE_NAME);

        frameBuf.order(ByteOrder.LITTLE_ENDIAN);
        float[] q = {
                -1f, 1f, 0f, 0f,
                -1f, -1f, 0f, 1f,
                1f, 1f, 1f, 0f,
                1f, -1f, 1f, 1f
        };
        quad = ByteBuffer.allocateDirect(q.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(q).position(0);

        setEGLContextClientVersion(2);
        setRenderer(this);
        setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    public void setPadMask(int mask) {
        padMask = mask & 0xFFF;
    }

    public void setKeyMask(int mask) {
        keyMask = mask & 0xFFF;
    }

    /* ---------------- lifecycle ---------------- */

    public synchronized void onResumeGame() {
        onResume();
        if (!running) {
            running = true;
            final boolean needInit = !coreInited;
            gameThread = new Thread(() -> gameLoop(needInit), "ct-game");
            gameThread.start();
        }
    }

    public synchronized void onPauseGame() {
        stopThreads();
        onPause();
    }

    public synchronized void destroyGame() {
        stopThreads();
        if (coreInited) {
            coreInited = false;
            try {
                Native.shutdown();
            } catch (Throwable t) {
                Log.e(TAG, "shutdown error", t);
            }
        }
    }

    private void stopThreads() {
        running = false;
        Thread at = audioThread;
        Thread gt = gameThread;
        audioThread = null;
        gameThread = null;
        if (at != null) {
            try { at.join(1500); } catch (InterruptedException ignored) {}
        }
        if (gt != null) {
            try { gt.join(3000); } catch (InterruptedException ignored) {}
        }
        AudioTrack t = audioTrack;
        audioTrack = null;
        if (t != null) {
            try { t.pause(); t.flush(); } catch (Throwable ignored) {}
            try { t.release(); } catch (Throwable ignored) {}
        }
    }

    /* ---------------- emulation thread ---------------- */

    private void gameLoop(boolean needInit) {
        if (needInit) {
            boolean ok;
            try {
                ok = Native.init(romPath, saveDir.getAbsolutePath(), saveDir.getAbsolutePath());
            } catch (Throwable t) {
                Log.e(TAG, "Native.init threw", t);
                ok = false;
            }
            if (!ok) {
                Log.e(TAG, "Native.init failed");
                running = false;
                return;
            }
            coreInited = true;
            loadSramToCore();
        }
        startAudio();

        final long frameNs = (long) (1e9 / 60.0988138974405);
        long next = System.nanoTime();
        frames = 0;
        while (running) {
            Native.setInput(padMask | keyMask);
            Native.run();
            frames++;
            if ((frames & 63) == 0) saveSram(false);
            next += frameNs;
            long now = System.nanoTime();
            long diff = next - now;
            if (diff > 0) {
                LockSupport.parkNanos(diff);
            } else if (diff < -120_000_000L) {
                next = now;
            }
        }
        saveSram(true);
        Log.i(TAG, "game loop stopped frames=" + frames + " droppedAudioFrames=" + Native.audioDropped());
    }

    private void startAudio() {
        try {
            int minBuf = AudioTrack.getMinBufferSize(32040, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) minBuf = 8192;
            final int bufBytes = Math.max(minBuf * 2, 16384);
            final AudioTrack track = new AudioTrack(AudioManager.STREAM_MUSIC, 32040,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes, AudioTrack.MODE_STREAM);
            Log.i(TAG, "audio minBuf=" + minBuf + " bufBytes=" + bufBytes + " state=" + track.getState());
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                track.release();
                return;
            }
            audioTrack = track;
            track.play();
            audioThread = new Thread(() -> {
                short[] buf = new short[2048];
                while (running) {
                    int n = Native.readAudio(buf, 1024);
                    if (n > 0) {
                        try {
                            track.write(buf, 0, n * 2);
                        } catch (Throwable t) {
                            Log.e(TAG, "audio write error", t);
                            break;
                        }
                    } else {
                        LockSupport.parkNanos(4_000_000L);
                    }
                }
            }, "ct-audio");
            audioThread.start();
        } catch (Throwable t) {
            Log.e(TAG, "audio init error", t);
        }
    }

    /* ---------------- SRAM persistence ---------------- */

    private void loadSramToCore() {
        try {
            byte[] core = Native.getSram();
            if (core == null) {
                Log.w(TAG, "core exposes no SRAM");
                return;
            }
            boolean fromFile = false;
            if (sramFile.exists() && sramFile.length() > 0) {
                byte[] d = readFile(sramFile);
                if (d.length > 0) {
                    Native.setSram(d);
                    fromFile = true;
                }
            }
            lastSram = Native.getSram();
            Log.i(TAG, "sram ready coreSize=" + core.length + " fileSize=" + (fromFile ? sramFile.length() : -1) + " file=" + sramFile.getAbsolutePath());
        } catch (Throwable t) {
            Log.e(TAG, "loadSram error", t);
        }
    }

    private void saveSram(boolean force) {
        try {
            byte[] cur = Native.getSram();
            if (cur == null) return;
            if (lastSram != null && Arrays.equals(cur, lastSram)) return;
            File tmp = new File(saveDir, SAVE_NAME + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(cur);
                fos.flush();
                try { fos.getFD().sync(); } catch (Throwable ignored) {}
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(sramFile)) {
                if (sramFile.exists()) sramFile.delete();
                if (!tmp.renameTo(sramFile)) {
                    FileOutputStream f2 = new FileOutputStream(sramFile);
                    try { f2.write(cur); } finally { f2.close(); }
                    tmp.delete();
                }
            }
            lastSram = cur;
            Log.i(TAG, "sram saved (" + cur.length + " bytes)");
        } catch (Throwable t) {
            Log.e(TAG, "saveSram error", t);
        }
    }

    private static byte[] readFile(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    /* ---------------- GL renderer ---------------- */

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        program = buildProgram(VS, FS);
        aPosLoc = GLES20.glGetAttribLocation(program, "aPos");
        aUvLoc = GLES20.glGetAttribLocation(program, "aUv");
        uTexLoc = GLES20.glGetUniformLocation(program, "uTex");
        uUvMaxLoc = GLES20.glGetUniformLocation(program, "uUvMax");

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        texId = tex[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGB, 512, 512, 0,
                GLES20.GL_RGB, GLES20.GL_UNSIGNED_SHORT_5_6_5, null);
        texW = 0;
        texH = 0;
        glReady = true;
        Log.i(TAG, "GL surface created (program=" + program + ")");
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewW = Math.max(1, width);
        viewH = Math.max(1, height);
        GLES20.glViewport(0, 0, viewW, viewH);
        Log.i(TAG, "GL surface changed " + width + "x" + height);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (!glReady || !coreInited) return;
        if (Native.isNewFrame()) {
            int w = Native.frameWidth();
            int h = Native.frameHeight();
            if (w > 0 && h > 0 && w <= 512 && h <= 512) {
                frameBuf.position(0);
                Native.copyFrame(frameBuf);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2);
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                        GLES20.GL_RGB, GLES20.GL_UNSIGNED_SHORT_5_6_5, frameBuf);
                texW = w;
                texH = h;
            }
        }
        if (texW == 0 || texH == 0) return;

        int vx = 0, vy = 0, vw, vh;
        float aspect = 4f / 3f; // SNES 256x224 with 8:7 pixels = 4:3
        if (viewW >= viewH) {
            if ((float) viewW / (float) viewH > aspect) {
                vh = viewH;
                vw = Math.round(viewH * aspect);
                vx = (viewW - vw) / 2;
            } else {
                vw = viewW;
                vh = Math.round(viewW / aspect);
                vy = (viewH - vh) / 2;
            }
        } else {
            vw = viewW;
            vh = Math.round(viewW / aspect);
            if (vh > viewH) {
                vh = viewH;
                vw = Math.round(viewH * aspect);
                vx = (viewW - vw) / 2;
            } else {
                vy = (viewH - vh) / 2;
            }
        }
        GLES20.glViewport(vx, vy, vw, vh);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glUniform1i(uTexLoc, 0);
        GLES20.glUniform2f(uUvMaxLoc, (float) texW / 512f, (float) texH / 512f);

        quad.position(0);
        GLES20.glEnableVertexAttribArray(aPosLoc);
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(aUvLoc);
        GLES20.glVertexAttribPointer(aUvLoc, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aPosLoc);
        GLES20.glDisableVertexAttribArray(aUvLoc);
    }

    private static int buildProgram(String vs, String fs) {
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.e(TAG, "program link failed: " + GLES20.glGetProgramInfoLog(p));
        }
        GLES20.glDeleteShader(v);
        GLES20.glDeleteShader(f);
        return p;
    }

    private static int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.e(TAG, "shader compile failed: " + GLES20.glGetShaderInfoLog(s));
        }
        return s;
    }
}
