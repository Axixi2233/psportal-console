package cn.axi.psportal;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

/**
 * Official PS Portal Obsidian Charcoal x Ultra-Light Liquid Glass touchpad surface.
 * Supports:
 *   - 1-finger slide: relative cursor movement (with sub-pixel accumulator)
 *   - 1-finger tap: left click
 *   - Double-tap & hold + drag: left-button drag & drop
 *   - 2-finger tap: right click
 *   - 2-finger vertical slide: scroll wheel
 *   - 3-finger tap: middle click
 */
final class UsbTouchpadView extends View {
    static final int BTN_LEFT = 0x01;
    static final int BTN_RIGHT = 0x02;
    static final int BTN_MIDDLE = 0x04;

    interface Listener {
        void onMove(int dx, int dy);
        void onWheel(int delta);
        void onClick(int buttonBit);
        void onDragStateChanged(boolean leftHeld);
    }

    private final Listener listener;
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();

    private final float cornerRadiusPx;
    private final float dotSpacingPx;
    private final float dotRadiusPx;
    private final float glowRadiusPx;
    private final float tapSlopPx;
    private final float scrollStepPx;

    private float sensitivity = 1.5f;
    private float accumX;
    private float accumY;
    private float accumScroll;

    private boolean touching;
    private int maxPointerCount;
    private long gestureDownAtMs;
    private long lastSingleTapUpAtMs;
    private float downX;
    private float downY;
    private float lastCentroidX;
    private float lastCentroidY;
    private float totalMoveDist;
    private boolean draggingLeft;

    private final float[] touchX = new float[3];
    private final float[] touchY = new float[3];
    private int activeTouches;

    UsbTouchpadView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        this.cornerRadiusPx = dp(24);
        this.dotSpacingPx = dp(28);
        this.dotRadiusPx = dp(1.25f);
        this.glowRadiusPx = dp(96);
        this.tapSlopPx = dp(12);
        this.scrollStepPx = dp(20);

        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(Color.parseColor("#13FFFFFF"));

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1.2f));
        borderPaint.setColor(Color.parseColor("#24FFFFFF"));

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(Color.parseColor("#14FFFFFF"));

        hintPaint.setColor(Color.parseColor("#36F5F6F8"));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 13, getResources().getDisplayMetrics()));
        hintPaint.setLetterSpacing(0.18f);

        setFocusable(false);
        setDefaultFocusHighlightEnabled(false);
    }

    void setSensitivity(float sensitivity) {
        this.sensitivity = sensitivity;
    }

    float getSensitivity() {
        return sensitivity;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float inset = dp(1);
        bounds.set(inset, inset, getWidth() - inset, getHeight() - inset);

        // Obsidian ultra-light glass surface
        bgPaint.setColor(touching ? Color.parseColor("#19FFFFFF") : Color.parseColor("#12FFFFFF"));
        canvas.drawRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, bgPaint);

        // Subtle official-style dot matrix texture inside touchpad
        int cols = Math.max(1, (int) ((getWidth() - dp(48)) / dotSpacingPx));
        int rows = Math.max(1, (int) ((getHeight() - dp(48)) / dotSpacingPx));
        float startX = (getWidth() - (cols - 1) * dotSpacingPx) * 0.5f;
        float startY = (getHeight() - (rows - 1) * dotSpacingPx) * 0.5f;
        for (int r = 0; r < rows; r++) {
            float cy = startY + r * dotSpacingPx;
            for (int c = 0; c < cols; c++) {
                canvas.drawCircle(startX + c * dotSpacingPx, cy, dotRadiusPx, dotPaint);
            }
        }

        // Reactive Fresnel white touch glow following active fingers
        if (touching && activeTouches > 0) {
            canvas.save();
            android.graphics.Path clip = new android.graphics.Path();
            clip.addRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, android.graphics.Path.Direction.CW);
            canvas.clipPath(clip);
            for (int i = 0; i < activeTouches; i++) {
                glowPaint.setShader(new RadialGradient(
                        touchX[i], touchY[i], glowRadiusPx,
                        new int[]{Color.parseColor("#2EFFFFFF"), Color.parseColor("#0DFFFFFF"), Color.TRANSPARENT},
                        new float[]{0f, 0.45f, 1f},
                        Shader.TileMode.CLAMP));
                canvas.drawCircle(touchX[i], touchY[i], glowRadiusPx, glowPaint);
            }
            canvas.restore();
        } else {
            // Ultra-subtle center watermark when idle
            Paint.FontMetrics fm = hintPaint.getFontMetrics();
            float textY = getHeight() * 0.5f - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText("TOUCHPAD", getWidth() * 0.5f, textY, hintPaint);
        }

        // Crisp hairline Fresnel border (brightens gently while touched / dragging)
        borderPaint.setColor(draggingLeft
                ? Color.parseColor("#CCFFFFFF")
                : (touching ? Color.parseColor("#70FFFFFF") : Color.parseColor("#24FFFFFF")));
        borderPaint.setStrokeWidth(draggingLeft ? dp(1.8f) : dp(1.2f));
        canvas.drawRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, borderPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev == null) {
            return false;
        }
        int action = ev.getActionMasked();
        int count = ev.getPointerCount();

        updateTouchPoints(ev);

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                long now = SystemClock.uptimeMillis();
                touching = true;
                maxPointerCount = 1;
                gestureDownAtMs = now;
                downX = ev.getX(0);
                downY = ev.getY(0);
                lastCentroidX = downX;
                lastCentroidY = downY;
                totalMoveDist = 0f;
                accumX = 0f;
                accumY = 0f;
                accumScroll = 0f;

                // Double-tap and hold -> drag with left button held
                if (now - lastSingleTapUpAtMs <= 260L) {
                    draggingLeft = true;
                    lastSingleTapUpAtMs = 0L;
                    if (listener != null) {
                        listener.onDragStateChanged(true);
                    }
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (count > maxPointerCount) {
                    maxPointerCount = count;
                }
                float[] c = computeCentroid(ev, -1);
                lastCentroidX = c[0];
                lastCentroidY = c[1];
                accumScroll = 0f;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float[] c = computeCentroid(ev, -1);
                float dx = c[0] - lastCentroidX;
                float dy = c[1] - lastCentroidY;
                lastCentroidX = c[0];
                lastCentroidY = c[1];
                totalMoveDist += (float) Math.hypot(dx, dy);

                if (count == 1) {
                    accumX += dx * sensitivity;
                    accumY += dy * sensitivity;
                    int ix = (int) accumX;
                    int iy = (int) accumY;
                    if (ix != 0 || iy != 0) {
                        accumX -= ix;
                        accumY -= iy;
                        if (listener != null) {
                            listener.onMove(ix, iy);
                        }
                    }
                } else if (count == 2) {
                    accumScroll += dy;
                    int steps = (int) (accumScroll / scrollStepPx);
                    if (steps != 0) {
                        accumScroll -= steps * scrollStepPx;
                        if (listener != null) {
                            // Natural direction: drag up scrolls down (-1), drag down scrolls up (+1)
                            listener.onWheel(steps);
                        }
                    }
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int upIdx = ev.getActionIndex();
                float[] c = computeCentroid(ev, upIdx);
                lastCentroidX = c[0];
                lastCentroidY = c[1];
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                long duration = SystemClock.uptimeMillis() - gestureDownAtMs;
                boolean wasDragging = draggingLeft;
                draggingLeft = false;
                touching = false;
                activeTouches = 0;

                if (wasDragging) {
                    if (listener != null) {
                        listener.onDragStateChanged(false);
                    }
                } else if (action == MotionEvent.ACTION_UP
                        && duration <= 240L
                        && totalMoveDist <= tapSlopPx) {
                    if (maxPointerCount == 1) {
                        lastSingleTapUpAtMs = SystemClock.uptimeMillis();
                        if (listener != null) {
                            listener.onClick(BTN_LEFT);
                        }
                    } else if (maxPointerCount == 2) {
                        if (listener != null) {
                            listener.onClick(BTN_RIGHT);
                        }
                    } else if (maxPointerCount >= 3) {
                        if (listener != null) {
                            listener.onClick(BTN_MIDDLE);
                        }
                    }
                }
                invalidate();
                return true;
            }
            default:
                return super.onTouchEvent(ev);
        }
    }

    private void updateTouchPoints(MotionEvent ev) {
        int n = Math.min(ev.getPointerCount(), touchX.length);
        activeTouches = n;
        for (int i = 0; i < n; i++) {
            touchX[i] = ev.getX(i);
            touchY[i] = ev.getY(i);
        }
    }

    private static float[] computeCentroid(MotionEvent ev, int skipIndex) {
        float sx = 0f;
        float sy = 0f;
        int n = 0;
        for (int i = 0; i < ev.getPointerCount(); i++) {
            if (i == skipIndex) {
                continue;
            }
            sx += ev.getX(i);
            sy += ev.getY(i);
            n++;
        }
        if (n == 0) {
            return new float[]{0f, 0f};
        }
        return new float[]{sx / n, sy / n};
    }

    private float dp(float v) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
