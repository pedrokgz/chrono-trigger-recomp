package com.chronotrigger.mobile;

import java.nio.ByteBuffer;

/** JNI bridge to libctnative.so (which drives the Snes9x libretro core). */
public final class Native {
    static {
        System.loadLibrary("ctnative");
    }

    private Native() {}

    public static native boolean init(String romPath, String saveDir, String sysDir);
    public static native void run();
    public static native void setInput(int mask);
    public static native int readAudio(short[] out, int maxFrames);
    public static native boolean isNewFrame();
    public static native void copyFrame(ByteBuffer dst);
    public static native int frameWidth();
    public static native int frameHeight();
    public static native byte[] getSram();
    public static native void setSram(byte[] data);
    public static native int audioDropped();
    public static native void reset();
    public static native void shutdown();
}
