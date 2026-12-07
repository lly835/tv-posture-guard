package com.tvposture.guard;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Kid-friendly animated vector illustration comparing:
 *   Left  (X): Lying / slouching on sofa
 *   Mid  (->): Bouncing golden arrow
 *   Right (✓): Sitting upright & smiling with sparkling stars
 */
public class PostureCartoonView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ValueAnimator animator;
    private float phase = 0f; // 0..1 continuous loop

    public PostureCartoonView(Context context) {
        super(context);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startAnim();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnim();
        super.onDetachedFromWindow();
    }

    private void startAnim() {
        stopAnim();
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(1800);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                phase = (Float) animation.getAnimatedValue();
                invalidate();
            }
        });
        animator.start();
    }

    private void stopAnim() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float wave = (float) Math.sin(phase * 2.0 * Math.PI); // -1..1
        float pulse = 0.5f + 0.5f * wave;                     // 0..1

        float cardH = h * 0.88f;
        float cardW = w * 0.38f;
        float top = (h - cardH) / 2f;
        float leftCardX = w * 0.04f;
        float rightCardX = w - w * 0.04f - cardW;

        // ===== 1. LEFT CARD: Lying / Slouching (Red X) =====
        RectF leftRect = new RectF(leftCardX, top, leftCardX + cardW, top + cardH);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#1F1418"));
        canvas.drawRoundRect(leftRect, 28, 28, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(4);
        paint.setColor(Color.parseColor("#7F1D1D"));
        canvas.drawRoundRect(leftRect, 28, 28, paint);

        drawSofa(canvas, leftCardX + cardW * 0.14f, top + cardH * 0.56f, cardW * 0.72f, cardH * 0.28f, "#475569", "#334155");
        drawLyingKid(canvas, leftCardX + cardW * 0.50f, top + cardH * 0.54f, cardW * 0.55f);
        drawBadgeX(canvas, leftCardX + cardW - 38, top + 38, 26);

        // ===== 2. MIDDLE: Animated Bouncing Arrow =====
        float arrowCenterX = w * 0.50f + wave * 12f;
        float arrowCenterY = h * 0.50f;
        drawArrow(canvas, arrowCenterX, arrowCenterY, w * 0.065f, 0.65f + 0.35f * pulse);

        // ===== 3. RIGHT CARD: Sitting Upright (Green Check + Sparkles) =====
        RectF rightRect = new RectF(rightCardX, top, rightCardX + cardW, top + cardH);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#0D231C"));
        canvas.drawRoundRect(rightRect, 28, 28, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(5 + pulse * 3);
        paint.setColor(Color.parseColor("#10B981"));
        canvas.drawRoundRect(rightRect, 28, 28, paint);

        drawSofa(canvas, rightCardX + cardW * 0.14f, top + cardH * 0.56f, cardW * 0.72f, cardH * 0.28f, "#475569", "#334155");
        // Gentle upward breathing lift so kids feel "sit tall!"
        float lift = -pulse * 8f;
        drawSittingKid(canvas, rightCardX + cardW * 0.50f, top + cardH * 0.54f + lift, cardW * 0.52f);
        drawBadgeCheck(canvas, rightCardX + cardW - 38, top + 38, 26 + pulse * 3f);

        // Sparkling stars around the good posture kid
        drawStar(canvas, rightCardX + cardW * 0.22f, top + cardH * 0.24f, 12 + pulse * 6, Color.parseColor("#FACC15"));
        drawStar(canvas, rightCardX + cardW * 0.76f, top + cardH * 0.34f, 10 + (1f - pulse) * 6, Color.parseColor("#38BDF8"));
        drawStar(canvas, rightCardX + cardW * 0.30f, top + cardH * 0.42f, 7 + (1f - pulse) * 4, Color.parseColor("#FDE047"));
    }

    private void drawSofa(Canvas c, float x, float y, float w, float h, String backHex, String seatHex) {
        paint.setStyle(Paint.Style.FILL);
        // Backrest
        paint.setColor(Color.parseColor(backHex));
        c.drawRoundRect(new RectF(x + w * 0.08f, y - h * 0.45f, x + w * 0.92f, y + h * 0.35f), 18, 18, paint);
        // Seat cushion
        paint.setColor(Color.parseColor(seatHex));
        c.drawRoundRect(new RectF(x, y + h * 0.10f, x + w, y + h * 0.78f), 16, 16, paint);
        // Armrests
        paint.setColor(Color.parseColor(backHex));
        c.drawRoundRect(new RectF(x - w * 0.04f, y - h * 0.05f, x + w * 0.14f, y + h * 0.78f), 14, 14, paint);
        c.drawRoundRect(new RectF(x + w * 0.86f, y - h * 0.05f, x + w * 1.04f, y + h * 0.78f), 14, 14, paint);
        // Legs
        paint.setColor(Color.parseColor("#92400E"));
        c.drawRect(x + w * 0.10f, y + h * 0.76f, x + w * 0.16f, y + h * 0.96f, paint);
        c.drawRect(x + w * 0.84f, y + h * 0.76f, x + w * 0.90f, y + h * 0.96f, paint);
    }

    private void drawLyingKid(Canvas c, float cx, float cy, float scale) {
        c.save();
        // Slouched / lying horizontally across sofa
        float headR = scale * 0.21f;
        float headX = cx - scale * 0.34f;
        float headY = cy + scale * 0.02f;

        // Horizontal torso (orange shirt)
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#F97316"));
        c.drawRoundRect(new RectF(headX + headR * 0.6f, cy - scale * 0.02f, cx + scale * 0.30f, cy + scale * 0.17f), 18, 18, paint);

        // Legs stretched out / dangling up
        paint.setColor(Color.parseColor("#3B82F6"));
        paint.setStrokeWidth(scale * 0.11f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(cx + scale * 0.26f, cy + scale * 0.08f, cx + scale * 0.50f, cy - scale * 0.06f, paint);
        c.drawLine(cx + scale * 0.28f, cy + scale * 0.12f, cx + scale * 0.48f, cy + scale * 0.18f, paint);

        // Head tilted sideways
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#FDE68A"));
        c.drawCircle(headX, headY, headR, paint);

        // Cute hair cap
        paint.setColor(Color.parseColor("#3F2E21"));
        c.drawArc(new RectF(headX - headR, headY - headR, headX + headR, headY + headR), 150, 170, true, paint);

        // Sad / sleepy eyes & mouth
        paint.setColor(Color.parseColor("#1E293B"));
        paint.setStrokeWidth(4);
        paint.setStyle(Paint.Style.STROKE);
        c.drawLine(headX - headR * 0.28f, headY + headR * 0.05f, headX - headR * 0.05f, headY + headR * 0.05f, paint);
        c.drawLine(headX + headR * 0.10f, headY + headR * 0.05f, headX + headR * 0.32f, headY + headR * 0.05f, paint);
        c.drawArc(new RectF(headX - headR * 0.18f, headY + headR * 0.35f, headX + headR * 0.22f, headY + headR * 0.60f), 200, 140, false, paint);

        c.restore();
    }

    private void drawSittingKid(Canvas c, float cx, float cy, float scale) {
        c.save();
        float headR = scale * 0.23f;
        float headX = cx;
        float headY = cy - scale * 0.42f;

        // Straight upright torso (bright cheerful shirt)
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#38BDF8"));
        c.drawRoundRect(new RectF(cx - scale * 0.20f, cy - scale * 0.20f, cx + scale * 0.20f, cy + scale * 0.18f), 20, 20, paint);

        // Cute arms resting neatly
        paint.setColor(Color.parseColor("#FDE68A"));
        paint.setStrokeWidth(scale * 0.09f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(cx - scale * 0.18f, cy - scale * 0.10f, cx - scale * 0.26f, cy + scale * 0.12f, paint);
        c.drawLine(cx + scale * 0.18f, cy - scale * 0.10f, cx + scale * 0.26f, cy + scale * 0.12f, paint);

        // Neat legs sitting straight down
        paint.setColor(Color.parseColor("#1D4ED8"));
        paint.setStrokeWidth(scale * 0.11f);
        c.drawLine(cx - scale * 0.10f, cy + scale * 0.15f, cx - scale * 0.10f, cy + scale * 0.40f, paint);
        c.drawLine(cx + scale * 0.10f, cy + scale * 0.15f, cx + scale * 0.10f, cy + scale * 0.40f, paint);

        // Cute shoes
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#FACC15"));
        c.drawCircle(cx - scale * 0.10f, cy + scale * 0.42f, scale * 0.06f, paint);
        c.drawCircle(cx + scale * 0.10f, cy + scale * 0.42f, scale * 0.06f, paint);

        // Head straight up
        paint.setColor(Color.parseColor("#FDE68A"));
        c.drawCircle(headX, headY, headR, paint);

        // Cute hair
        paint.setColor(Color.parseColor("#3F2E21"));
        c.drawArc(new RectF(headX - headR, headY - headR, headX + headR, headY + headR), 190, 160, true, paint);

        // Rosy cheeks
        paint.setColor(Color.parseColor("#FDA4AF"));
        c.drawCircle(headX - headR * 0.50f, headY + headR * 0.22f, headR * 0.16f, paint);
        c.drawCircle(headX + headR * 0.50f, headY + headR * 0.22f, headR * 0.16f, paint);

        // Bright smiling eyes
        paint.setColor(Color.parseColor("#0F172A"));
        c.drawCircle(headX - headR * 0.30f, headY + headR * 0.02f, headR * 0.10f, paint);
        c.drawCircle(headX + headR * 0.30f, headY + headR * 0.02f, headR * 0.10f, paint);

        // Big happy smile
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(4.5f);
        paint.setColor(Color.parseColor("#DC2626"));
        c.drawArc(new RectF(headX - headR * 0.32f, headY + headR * 0.12f, headX + headR * 0.32f, headY + headR * 0.56f), 15, 150, false, paint);

        c.restore();
    }

    private void drawArrow(Canvas c, float cx, float cy, float size, float alphaFrac) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#FACC15"));
        paint.setAlpha((int) (255 * alphaFrac));
        Path p = new Path();
        p.moveTo(cx - size * 0.6f, cy - size * 0.28f);
        p.lineTo(cx + size * 0.05f, cy - size * 0.28f);
        p.lineTo(cx + size * 0.05f, cy - size * 0.62f);
        p.lineTo(cx + size * 0.72f, cy);
        p.lineTo(cx + size * 0.05f, cy + size * 0.62f);
        p.lineTo(cx + size * 0.05f, cy + size * 0.28f);
        p.lineTo(cx - size * 0.6f, cy + size * 0.28f);
        p.close();
        c.drawPath(p, paint);
        paint.setAlpha(255);
    }

    private void drawBadgeX(Canvas c, float cx, float cy, float r) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#EF4444"));
        c.drawCircle(cx, cy, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(6);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float d = r * 0.42f;
        c.drawLine(cx - d, cy - d, cx + d, cy + d, paint);
        c.drawLine(cx + d, cy - d, cx - d, cy + d, paint);
    }

    private void drawBadgeCheck(Canvas c, float cx, float cy, float r) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#10B981"));
        c.drawCircle(cx, cy, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(6);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        Path p = new Path();
        p.moveTo(cx - r * 0.42f, cy + r * 0.02f);
        p.lineTo(cx - r * 0.10f, cy + r * 0.34f);
        p.lineTo(cx + r * 0.44f, cy - r * 0.32f);
        c.drawPath(p, paint);
    }

    private void drawStar(Canvas c, float cx, float cy, float r, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        Path p = new Path();
        p.moveTo(cx, cy - r);
        p.quadTo(cx, cy, cx + r, cy);
        p.quadTo(cx, cy, cx, cy + r);
        p.quadTo(cx, cy, cx - r, cy);
        p.quadTo(cx, cy, cx, cy - r);
        p.close();
        c.drawPath(p, paint);
    }
}
