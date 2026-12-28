package com.chronotrigger.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashMap;
import java.util.Map;

/**
 * On-screen gamepad overlay (v2):
 *  - D-pad (bottom-left) with pointer capture, dead zone and 8-way hysteresis
 *    (safe diagonal detection, no dropouts when the thumb overshoots);
 *  - A/B/X/Y diamond (bottom-right) with generous hit areas and slide between buttons;
 *  - L/R shoulders, Select/Start on top, SAIR with confirmation;
 *  - translucency so the game stays visible; light haptic ticks.
 */
public class PadView extends View {

    public interface Listener {
        void onMaskChanged(int padMask);
        void onExitRequested();
    }

    // libretro joypad button ids
    public static final int B = 0, Y = 1, SELECT = 2, START = 3, UP = 4, DOWN = 5,
            LEFT = 6, RIGHT = 7, A = 8, X = 9, L = 10, R = 11;

    private static final int KIND_NONE = 0, KIND_DPAD = 1, KIND_BTN = 2, KIND_EXIT = 3;
    private static final float HYS_DEG = 7f;

    private Listener listener;
    private int touchMask = 0;   // buttons currently held on the touch pad
    private int extMask = 0;     // buttons held on a physical keyboard/gamepad (visual only)
    private int padMask = 0;     // touchMask | extMask (drawing state)

    // geometry (pixels)
    private float w, h, density;
    private float dpadCx, dpadCy, dpadR, dpadCapture;
    private float faceCx, faceCy, faceR, faceD, faceHit, faceCapture;
    private final RectF lRect = new RectF();
    private final RectF rRect = new RectF();
    private final RectF selRect = new RectF();
    private final RectF startRect = new RectF();
    private final RectF exitRect = new RectF();

    private static class Ptr {
        int kind = KIND_NONE;
        int sector = -1;   // 0=right, 1=down-right, 2=down, ... 7=up-right
        int btnBit = 0;
    }

    private final Map<Integer, Ptr> pointers = new HashMap<Integer, Ptr>();

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    // palette (navy + gold, same as launcher)
    private static final int GOLD = 0xFFF2C14E;
    private static final int BTN_FILL = 0x7310182F;
    private static final int BTN_STROKE = 0x59FFFFFF;
    private static final int PAD_FILL = 0x5210182F;
    private static final int ARROW_IDLE = 0xCCFFFFFF;
    private static final int LABEL_A = 0xFFFF8A80;
    private static final int LABEL_B = 0xFFFFE082;
    private static final int LABEL_X = 0xFF90CAF9;
    private static final int LABEL_Y = 0xFFA5D6A7;
    private static final int TEXT_IDLE = 0xCCFFFFFF;
    private static final int PRESSED_TEXT = 0xFF1A1508;

    public PadView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(2f, 1.3f * density));
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        setBackgroundColor(Color.TRANSPARENT);
        setWillNotDraw(false);
        setHapticFeedbackEnabled(true);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** Only for visual feedback of physical keys / gamepads; merged with the touch state. */
    public void setPadMask(int mask) {
        mask &= 0xFFF;
        if (mask != extMask) {
            extMask = mask;
            updateCombinedMask();
        }
    }

    private void updateCombinedMask() {
        int combined = (touchMask | extMask) & 0xFFF;
        if (combined != padMask) {
            padMask = combined;
            invalidate();
        }
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldw, int oldh) {
        super.onSizeChanged(width, height, oldw, oldh);
        w = width;
        h = height;
        if (w <= 0 || h <= 0) return;

        float margin = 0.012f * w;
        float bottomM = 0.042f * h;

        // ---- D-pad: bottom-left corner ----
        dpadR = 0.185f * h;
        dpadCx = dpadR + margin;
        dpadCy = h - dpadR - bottomM;
        // capture radius: a little beyond the visual pad so the thumb can rest
        // slightly outside it without losing the direction
        dpadCapture = dpadR * 1.42f;

        // ---- Face buttons: bottom-right corner ----
        faceR = 0.074f * h;
        faceD = 0.110f * h;
        faceCx = w - (faceD + faceR + margin);
        faceCy = h - (faceD + faceR) - bottomM;
        faceHit = faceR * 1.36f;
        faceCapture = faceD + faceHit;

        // ---- Shoulders L/R: top corners (inside the pillarbox bars when they exist) ----
        float shW = 0.115f * h, shH = 0.082f * h, topM = 0.026f * h;
        lRect.set(margin, topM, margin + shW, topM + shH);
        rRect.set(w - margin - shW, topM, w - margin, topM + shH);

        // ---- SAIR: small pill under R ----
        float exW = 0.105f * h, exH = 0.068f * h;
        float exTop = topM + shH + 0.020f * h;
        exitRect.set(w - margin - exW, exTop, w - margin, exTop + exH);

        // ---- SELECT / START: top center ----
        float ssW = 0.140f * h, ssH = 0.078f * h, ssGap = 0.020f * h, ssTop = 0.020f * h;
        float mid = w * 0.5f;
        selRect.set(mid - ssGap * 0.5f - ssW, ssTop, mid - ssGap * 0.5f, ssTop + ssH);
        startRect.set(mid + ssGap * 0.5f, ssTop, mid + ssGap * 0.5f + ssW, ssTop + ssH);
    }

    /* ---------------- hit testing ---------------- */

    private static boolean inRect(RectF r, float x, float y, float pad) {
        return x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad;
    }

    private int faceButtonAt(float x, float y) {
        float bestD = faceHit * faceHit;
        int best = -1;
        float r2;
        float bx = faceCx, by = faceCy - faceD;             // X (top)
        r2 = (x - bx) * (x - bx) + (y - by) * (y - by);
        if (r2 <= bestD) { bestD = r2; best = X; }
        bx = faceCx - faceD; by = faceCy;                   // Y (left)
        r2 = (x - bx) * (x - bx) + (y - by) * (y - by);
        if (r2 <= bestD) { bestD = r2; best = Y; }
        bx = faceCx + faceD; by = faceCy;                   // A (right)
        r2 = (x - bx) * (x - bx) + (y - by) * (y - by);
        if (r2 <= bestD) { bestD = r2; best = A; }
        bx = faceCx; by = faceCy + faceD;                   // B (bottom)
        r2 = (x - bx) * (x - bx) + (y - by) * (y - by);
        if (r2 <= bestD) { bestD = r2; best = B; }
        return best;
    }

    private void updateDpad(Ptr p, float x, float y) {
        float dx = x - dpadCx, dy = y - dpadCy;
        float dist2 = dx * dx + dy * dy;
        float dz = dpadR * 0.20f;
        if (dist2 < dz * dz) {
            p.sector = -1;
            return;
        }
        float deg = (float) Math.toDegrees(Math.atan2(dy, dx)); // -180..180, y down
        int old = p.sector;
        if (old >= 0) {
            float diff = deg - old * 45f;
            while (diff > 180f) diff -= 360f;
            while (diff < -180f) diff += 360f;
            if (Math.abs(diff) <= 22.5f + HYS_DEG) return; // stay: hysteresis
        }
        int sect = (int) Math.floor(deg / 45f + 0.5f) & 7;
        p.sector = sect;
    }

    private static int sectorToMask(int sect) {
        int m = 0;
        switch (sect) {
            case 0: m = (1 << RIGHT); break;
            case 1: m = (1 << RIGHT) | (1 << DOWN); break;
            case 2: m = (1 << DOWN); break;
            case 3: m = (1 << LEFT) | (1 << DOWN); break;
            case 4: m = (1 << LEFT); break;
            case 5: m = (1 << LEFT) | (1 << UP); break;
            case 6: m = (1 << UP); break;
            case 7: m = (1 << RIGHT) | (1 << UP); break;
            default: break;
        }
        return m;
    }

    private static boolean isFaceBit(int bit) {
        return bit == (1 << A) || bit == (1 << B) || bit == (1 << X) || bit == (1 << Y);
    }

    private void pointerDown(Ptr p, float x, float y) {
        p.kind = KIND_NONE;
        p.sector = -1;
        p.btnBit = 0;
        float pad = 0.010f * h;
        if (inRect(exitRect, x, y, pad)) { p.kind = KIND_EXIT; return; }
        float dx = x - dpadCx, dy = y - dpadCy;
        if (dx * dx + dy * dy <= dpadCapture * dpadCapture) {
            p.kind = KIND_DPAD;
            updateDpad(p, x, y);
            return;
        }
        int fb = faceButtonAt(x, y);
        if (fb >= 0) { p.kind = KIND_BTN; p.btnBit = 1 << fb; return; }
        if (inRect(lRect, x, y, pad)) { p.kind = KIND_BTN; p.btnBit = 1 << L; return; }
        if (inRect(rRect, x, y, pad)) { p.kind = KIND_BTN; p.btnBit = 1 << R; return; }
        if (inRect(selRect, x, y, pad)) { p.kind = KIND_BTN; p.btnBit = 1 << SELECT; return; }
        if (inRect(startRect, x, y, pad)) { p.kind = KIND_BTN; p.btnBit = 1 << START; return; }
    }

    private void pointerMove(Ptr p, float x, float y) {
        if (p.kind == KIND_DPAD) {
            updateDpad(p, x, y);
        } else if (p.kind == KIND_BTN && isFaceBit(p.btnBit)) {
            float cdx = x - faceCx, cdy = y - faceCy;
            if (cdx * cdx + cdy * cdy <= faceCapture * faceCapture) {
                int fb = faceButtonAt(x, y);
                p.btnBit = (fb >= 0) ? (1 << fb) : 0;
            }
            // outside the cluster: keep the last button while the finger is held
        }
    }

    private void recompute() {
        int mask = 0;
        boolean exitHeld = false;
        for (Ptr p : pointers.values()) {
            if (p.kind == KIND_DPAD) {
                if (p.sector >= 0) mask |= sectorToMask(p.sector);
            } else if (p.kind == KIND_BTN) {
                mask |= p.btnBit;
            } else if (p.kind == KIND_EXIT) {
                exitHeld = true;
            }
        }
        if (exitHeld) {
            // The confirmation dialog takes over the touch stream, so drop every
            // held pointer (otherwise a D-pad/button could stay stuck down).
            pointers.clear();
            mask = 0;
        }
        int added = mask & ~touchMask;
        if (mask != touchMask) {
            touchMask = mask;
            if (listener != null) listener.onMaskChanged(touchMask);
        }
        updateCombinedMask();
        if (added != 0 || exitHeld) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
        if (exitHeld && listener != null) {
            listener.onExitRequested();
        }
        invalidate();
    }

    /** Releases every held touch button (used when the activity is paused). */
    public void cancelTouches() {
        if (!pointers.isEmpty()) {
            pointers.clear();
            recompute();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = ev.getActionIndex();
                int id = ev.getPointerId(i);
                Ptr p = pointers.get(id);
                if (p == null) { p = new Ptr(); pointers.put(id, p); }
                pointerDown(p, ev.getX(i), ev.getY(i));
                recompute();
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int count = ev.getPointerCount();
                for (int i = 0; i < count; i++) {
                    Ptr p = pointers.get(ev.getPointerId(i));
                    if (p != null) pointerMove(p, ev.getX(i), ev.getY(i));
                }
                recompute();
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = ev.getActionIndex();
                pointers.remove(ev.getPointerId(i));
                recompute();
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                pointers.clear();
                recompute();
                break;
            }
        }
        return true;
    }

    /* ---------------- drawing ---------------- */

    private void drawCircleButton(Canvas c, float cx, float cy, float r, String label, int labelColor, boolean pressed) {
        fill.setColor(pressed ? GOLD : BTN_FILL);
        c.drawCircle(cx, cy, r, fill);
        stroke.setColor(pressed ? 0xFFFFFFFF : BTN_STROKE);
        c.drawCircle(cx, cy, r, stroke);
        text.setColor(pressed ? PRESSED_TEXT : labelColor);
        text.setTextSize(r * 0.98f);
        float ty = cy - (text.descent() + text.ascent()) / 2f;
        c.drawText(label, cx, ty, text);
    }

    private void drawPill(Canvas c, RectF r, String label, boolean pressed, float textSize, int labelColor) {
        float rad = r.height() * 0.40f;
        fill.setColor(pressed ? GOLD : BTN_FILL);
        c.drawRoundRect(r, rad, rad, fill);
        stroke.setColor(pressed ? 0xFFFFFFFF : BTN_STROKE);
        c.drawRoundRect(r, rad, rad, stroke);
        text.setColor(pressed ? PRESSED_TEXT : labelColor);
        text.setTextSize(textSize);
        float cx = r.centerX();
        float cy = r.centerY() - (text.descent() + text.ascent()) / 2f;
        c.drawText(label, cx, cy, text);
    }

    private void drawArrow(Canvas c, float cx, float cy, float size, int dir, boolean pressed) {
        path.reset();
        float halfW = size * 0.60f, halfH = size * 0.52f;
        switch (dir) {
            case UP:
                path.moveTo(cx, cy - halfH);
                path.lineTo(cx - halfW, cy + halfH);
                path.lineTo(cx + halfW, cy + halfH);
                break;
            case DOWN:
                path.moveTo(cx, cy + halfH);
                path.lineTo(cx - halfW, cy - halfH);
                path.lineTo(cx + halfW, cy - halfH);
                break;
            case LEFT:
                path.moveTo(cx - halfW, cy);
                path.lineTo(cx + halfW, cy - halfH);
                path.lineTo(cx + halfW, cy + halfH);
                break;
            default:
                path.moveTo(cx + halfW, cy);
                path.lineTo(cx - halfW, cy - halfH);
                path.lineTo(cx - halfW, cy + halfH);
                break;
        }
        path.close();
        if (pressed) {
            fill.setColor(0x33F2C14E);
            c.drawCircle(cx, cy, size * 1.35f, fill);
        }
        fill.setColor(pressed ? GOLD : ARROW_IDLE);
        c.drawPath(path, fill);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (w <= 0 || h <= 0) return;
        int padBits = padMask & ((1 << UP) | (1 << DOWN) | (1 << LEFT) | (1 << RIGHT));

        // ---- D-pad ----
        if (padBits != 0) {
            fill.setColor(0x1FF2C14E);
            c.drawCircle(dpadCx, dpadCy, dpadR * 1.07f, fill);
        }
        fill.setColor(PAD_FILL);
        c.drawCircle(dpadCx, dpadCy, dpadR, fill);
        stroke.setColor(0x55FFFFFF);
        c.drawCircle(dpadCx, dpadCy, dpadR, stroke);
        stroke.setColor(0x1FFFFFFF);
        c.drawCircle(dpadCx, dpadCy, dpadR * 0.62f, stroke);
        float off = dpadR * 0.52f;
        float asize = dpadR * 0.34f;
        drawArrow(c, dpadCx, dpadCy - off, asize, UP, (padBits & (1 << UP)) != 0);
        drawArrow(c, dpadCx, dpadCy + off, asize, DOWN, (padBits & (1 << DOWN)) != 0);
        drawArrow(c, dpadCx - off, dpadCy, asize, LEFT, (padBits & (1 << LEFT)) != 0);
        drawArrow(c, dpadCx + off, dpadCy, asize, RIGHT, (padBits & (1 << RIGHT)) != 0);

        // ---- Face buttons: X top, Y left, A right, B bottom ----
        drawCircleButton(c, faceCx, faceCy - faceD, faceR, "X", LABEL_X, (padMask & (1 << X)) != 0);
        drawCircleButton(c, faceCx - faceD, faceCy, faceR, "Y", LABEL_Y, (padMask & (1 << Y)) != 0);
        drawCircleButton(c, faceCx + faceD, faceCy, faceR, "A", LABEL_A, (padMask & (1 << A)) != 0);
        drawCircleButton(c, faceCx, faceCy + faceD, faceR, "B", LABEL_B, (padMask & (1 << B)) != 0);

        // ---- Shoulders, select/start, exit ----
        drawPill(c, lRect, "L", (padMask & (1 << L)) != 0, lRect.height() * 0.50f, TEXT_IDLE);
        drawPill(c, rRect, "R", (padMask & (1 << R)) != 0, rRect.height() * 0.50f, TEXT_IDLE);
        drawPill(c, selRect, "SELECT", (padMask & (1 << SELECT)) != 0, selRect.height() * 0.36f, TEXT_IDLE);
        drawPill(c, startRect, "START", (padMask & (1 << START)) != 0, startRect.height() * 0.36f, TEXT_IDLE);
        drawPill(c, exitRect, "SAIR", false, exitRect.height() * 0.44f, 0xB3FFFFFF);
    }
}
