package com.limelight.ui;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Handles pinch-to-zoom and pan gestures by transforming the StreamView.
 *
 * The transform is applied entirely on the client side using the standard
 * view scale and position properties, so it has no effect on the video
 * pipeline. All math uses a top-left pivot to keep the scaled bounds simple:
 * the rendered top-left corner is (getX(), getY()) and the rendered size is
 * (getWidth() * scale, getHeight() * scale).
 */
public class StreamPanZoomHandler {
    private static final float MIN_SCALE = 1.0f;
    private static final float MAX_SCALE = 5.0f;
    private static final float IMPLICIT_DECISION_SLOP_DP = 24;

    // Results of filterImplicitGesture()
    public static final int IMPLICIT_PASS = 0;
    public static final int IMPLICIT_CONSUMED = 1;
    public static final int IMPLICIT_CLAIM_STARTED = 2;

    private static final int GESTURE_IDLE = 0;
    private static final int GESTURE_UNDECIDED = 1;
    private static final int GESTURE_CLAIMED = 2;
    private static final int GESTURE_REJECTED = 3;

    private final View streamView;
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector panDetector;
    private final float implicitDecisionSlop;

    private float scaleFactor = 1.0f;

    private int implicitGestureState = GESTURE_IDLE;
    private float implicitStartSpan, implicitStartFocusX, implicitStartFocusY;
    private float implicitPrevSpan, implicitPrevFocusX, implicitPrevFocusY;

    public StreamPanZoomHandler(Context context, View streamView) {
        this.streamView = streamView;

        scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        panDetector = new GestureDetector(context, new PanListener());
        this.implicitDecisionSlop = IMPLICIT_DECISION_SLOP_DP * context.getResources().getDisplayMetrics().density;

        streamView.setPivotX(0);
        streamView.setPivotY(0);

        // Re-clamp if the view's layout changes (rotation, resolution change)
        streamView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                    constrainToBounds();
                }
            }
        });
    }

    public void handleTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        panDetector.onTouchEvent(event);
    }

    // Watches multi-touch gestures outside of navigation mode and claims those
    // that look like a pinch, so zooming works without switching modes. Returns
    // IMPLICIT_CLAIM_STARTED when a pinch is first recognized (the caller
    // should cancel any in-progress touch handling), IMPLICIT_CONSUMED while a
    // pinch (or an undecided two-finger movement) is in progress, and
    // IMPLICIT_PASS for everything else.
    public int filterImplicitGesture(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                implicitGestureState = GESTURE_IDLE;
                return IMPLICIT_PASS;

            case MotionEvent.ACTION_POINTER_DOWN:
                if (implicitGestureState == GESTURE_CLAIMED) {
                    if (event.getPointerCount() == 2) {
                        primeImplicitPinch(event);
                    }
                    return IMPLICIT_CONSUMED;
                }
                if (implicitGestureState == GESTURE_IDLE && event.getPointerCount() == 2) {
                    implicitGestureState = GESTURE_UNDECIDED;
                    implicitStartSpan = pointerSpan(event);
                    implicitStartFocusX = pointerFocusX(event);
                    implicitStartFocusY = pointerFocusY(event);
                }
                else if (implicitGestureState == GESTURE_UNDECIDED) {
                    // A third finger is not a pinch (e.g. the keyboard gesture)
                    implicitGestureState = GESTURE_REJECTED;
                }
                return IMPLICIT_PASS;

            case MotionEvent.ACTION_MOVE:
                if (implicitGestureState == GESTURE_UNDECIDED) {
                    if (event.getPointerCount() < 2) {
                        return IMPLICIT_PASS;
                    }

                    float spanDelta = Math.abs(pointerSpan(event) - implicitStartSpan);
                    float focusDelta = (float) Math.hypot(
                            pointerFocusX(event) - implicitStartFocusX,
                            pointerFocusY(event) - implicitStartFocusY);

                    if (spanDelta > implicitDecisionSlop && spanDelta > focusDelta) {
                        implicitGestureState = GESTURE_CLAIMED;
                        primeImplicitPinch(event);
                        return IMPLICIT_CLAIM_STARTED;
                    }
                    else if (focusDelta > implicitDecisionSlop * 1.5f && focusDelta > spanDelta * 2) {
                        // Fingers moving together: this is a scroll
                        implicitGestureState = GESTURE_REJECTED;
                        return IMPLICIT_PASS;
                    }

                    // Hold the gesture back until we know what it is, so a
                    // pinch doesn't cause a scroll before it's recognized
                    return IMPLICIT_CONSUMED;
                }
                if (implicitGestureState == GESTURE_CLAIMED) {
                    if (event.getPointerCount() >= 2) {
                        continueImplicitPinch(event);
                    }
                    return IMPLICIT_CONSUMED;
                }
                return IMPLICIT_PASS;

            case MotionEvent.ACTION_POINTER_UP:
                if (implicitGestureState == GESTURE_CLAIMED) {
                    return IMPLICIT_CONSUMED;
                }
                if (implicitGestureState == GESTURE_UNDECIDED) {
                    // Released before moving enough to decide: it was a tap
                    implicitGestureState = GESTURE_REJECTED;
                }
                return IMPLICIT_PASS;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                boolean wasClaimed = implicitGestureState == GESTURE_CLAIMED;
                implicitGestureState = GESTURE_IDLE;
                return wasClaimed ? IMPLICIT_CONSUMED : IMPLICIT_PASS;

            default:
                return IMPLICIT_PASS;
        }
    }

    public void resetImplicitGesture() {
        implicitGestureState = GESTURE_IDLE;
    }

    private void primeImplicitPinch(MotionEvent event) {
        implicitPrevSpan = pointerSpan(event);
        implicitPrevFocusX = pointerFocusX(event);
        implicitPrevFocusY = pointerFocusY(event);
    }

    private void continueImplicitPinch(MotionEvent event) {
        float span = pointerSpan(event);
        float focusX = pointerFocusX(event);
        float focusY = pointerFocusY(event);

        if (implicitPrevSpan > 0) {
            float newScaleFactor = Math.max(MIN_SCALE,
                    Math.min(scaleFactor * (span / implicitPrevSpan), MAX_SCALE));

            // Anchor the zoom at the gesture's focal point, then pan with it
            float x = focusX + (streamView.getX() - focusX) / scaleFactor * newScaleFactor;
            float y = focusY + (streamView.getY() - focusY) / scaleFactor * newScaleFactor;

            scaleFactor = newScaleFactor;

            streamView.setScaleX(scaleFactor);
            streamView.setScaleY(scaleFactor);
            streamView.setX(x + (focusX - implicitPrevFocusX));
            streamView.setY(y + (focusY - implicitPrevFocusY));

            constrainToBounds();
        }

        implicitPrevSpan = span;
        implicitPrevFocusX = focusX;
        implicitPrevFocusY = focusY;
    }

    private static float pointerSpan(MotionEvent event) {
        return (float) Math.hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0));
    }

    private static float pointerFocusX(MotionEvent event) {
        return (event.getX(0) + event.getX(1)) / 2;
    }

    private static float pointerFocusY(MotionEvent event) {
        return (event.getY(0) + event.getY(1)) / 2;
    }

    public float getScaleFactor() {
        return scaleFactor;
    }

    public void reset() {
        scaleFactor = 1.0f;
        streamView.setScaleX(1.0f);
        streamView.setScaleY(1.0f);
        constrainToBounds();
    }

    /** 当前变换（缩放、左上角位置），给「输入框对准」用：进输入框前存下，离开时还原。 */
    public float[] saveTransform() {
        return new float[] { scaleFactor, streamView.getX(), streamView.getY() };
    }

    public void restoreTransform(float[] s) {
        if (s == null) return;
        // 还原用普通边界规则：画面比屏幕矮时居中（竖屏上下有黑边），不能套对准输入框时「贴顶」的规则
        applyTransform(s[0], s[1], s[2], false);
    }

    /**
     * 把画面里 (rx, ry, rw, rh)（相对视频画面的 0~1 比例）这块区域放大到至少 minScale 倍，
     * 并把它放进父视图里 [0, visibleBottom) 这段可见高度的中间偏上（键盘挡住下面）。
     */
    public void focusOnRect(float rx, float ry, float rw, float rh, float minScale, float visibleBottom) {
        View parent = (View) streamView.getParent();
        if (parent == null || streamView.getWidth() == 0) return;
        float pw = parent.getWidth();
        float vw = streamView.getWidth(), vh = streamView.getHeight();
        // 输入框宽度最多占屏幕宽的 90%，否则放大倍数降下来
        float fitScale = rw > 0 ? (pw * 0.9f) / (rw * vw) : MAX_SCALE;
        float s = Math.max(scaleFactor, Math.min(minScale, fitScale));
        s = Math.max(MIN_SCALE, Math.min(s, MAX_SCALE));
        float cx = (rx + rw / 2) * vw * s;          // 输入框中心在缩放后画面里的位置
        float cy = (ry + rh / 2) * vh * s;
        float x = pw / 2 - cx;
        float y = visibleBottom * 0.45f - cy;       // 放在可见区域偏上
        applyTransform(s, x, y, true);
    }

    private void applyTransform(float s, float x, float y, boolean allowAboveTop) {
        scaleFactor = Math.max(MIN_SCALE, Math.min(s, MAX_SCALE));
        streamView.setScaleX(scaleFactor);
        streamView.setScaleY(scaleFactor);
        streamView.setX(x);
        streamView.setY(y);
        constrainToBounds(allowAboveTop);
    }

    private void constrainToBounds() {
        constrainToBounds(false);
    }

    /** allowAboveTop：对准输入框时允许画面往上推出屏幕（键盘挡住的下半部分不用盖满）。 */
    private void constrainToBounds(boolean allowAboveTop) {
        View parent = (View) streamView.getParent();
        if (parent == null) {
            return;
        }

        float scaledWidth = streamView.getWidth() * scaleFactor;
        float scaledHeight = streamView.getHeight() * scaleFactor;
        float parentWidth = parent.getWidth();
        float parentHeight = parent.getHeight();

        float x = streamView.getX();
        float y = streamView.getY();

        if (scaledWidth <= parentWidth) {
            // Content narrower than the parent gets centered
            x = (parentWidth - scaledWidth) / 2;
        }
        else {
            // Content wider than the parent must cover it entirely
            x = Math.max(parentWidth - scaledWidth, Math.min(x, 0));
        }

        if (allowAboveTop) {
            // 画面底边最多推到屏幕顶，顶边不低于 0
            y = Math.max(-scaledHeight + parentHeight * 0.3f, Math.min(y, 0));
        }
        else if (scaledHeight <= parentHeight) {
            y = (parentHeight - scaledHeight) / 2;
        }
        else {
            y = Math.max(parentHeight - scaledHeight, Math.min(y, 0));
        }

        streamView.setX(x);
        streamView.setY(y);
    }

    private class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScale(ScaleGestureDetector detector) {
            float newScaleFactor = Math.max(MIN_SCALE, Math.min(scaleFactor * detector.getScaleFactor(), MAX_SCALE));

            // Anchor the zoom at the gesture's focal point by scaling the
            // vector from the focal point to the view's origin
            float focusX = detector.getFocusX();
            float focusY = detector.getFocusY();

            float x = focusX + (streamView.getX() - focusX) / scaleFactor * newScaleFactor;
            float y = focusY + (streamView.getY() - focusY) / scaleFactor * newScaleFactor;

            scaleFactor = newScaleFactor;

            streamView.setScaleX(scaleFactor);
            streamView.setScaleY(scaleFactor);
            streamView.setX(x);
            streamView.setY(y);

            constrainToBounds();
            return true;
        }
    }

    private class PanListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
            streamView.setX(streamView.getX() - distanceX);
            streamView.setY(streamView.getY() - distanceY);

            constrainToBounds();
            return true;
        }
    }
}
