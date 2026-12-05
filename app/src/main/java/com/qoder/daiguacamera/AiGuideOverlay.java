package com.qoder.daiguacamera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * AI 构图引导的叠加层：主体框、理想位置框、上下左右箭头、自动变焦状态。
 * 和构图助手一样，只画在取景画面区域里，不拦截触摸。
 */
public class AiGuideOverlay extends View {
    private static final int CORAL = 0xFFFF5C7A;
    private static final int CYAN = 0xFF4DD0E1;
    private static final int GREEN = 0xFF4CD07D;

    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint targetPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bannerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF content = new RectF();
    private final RectF box = new RectF();

    private boolean active;
    private AiGuide guide;
    private boolean analyzing;
    private String status;
    private boolean statusError;
    private String hint;
    private float subjectU = -1f, subjectV = -1f;
    private float density;

    public AiGuideOverlay(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;

        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setStrokeWidth(dp(2f));
        boxPaint.setColor(CORAL);

        targetPaint.setStyle(Paint.Style.STROKE);
        targetPaint.setStrokeWidth(dp(2f));
        targetPaint.setColor(CYAN);
        targetPaint.setPathEffect(new DashPathEffect(new float[]{dp(7f), dp(5f)}, 0f));

        arrowPaint.setStyle(Paint.Style.FILL);
        arrowPaint.setColor(0xE6FF5C7A);

        bannerPaint.setStyle(Paint.Style.FILL);

        titlePaint.setColor(0xFFFFFFFF);
        titlePaint.setTextSize(sp(14f));
        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setFakeBoldText(true);

        bodyPaint.setColor(0xCCE9EAF2);
        bodyPaint.setTextSize(sp(10.5f));
        bodyPaint.setTextAlign(Paint.Align.CENTER);

        labelPaint.setColor(0xFFFFFFFF);
        labelPaint.setTextSize(sp(10.5f));
        labelPaint.setFakeBoldText(true);

        labelBgPaint.setStyle(Paint.Style.FILL);

        setWillNotDraw(false);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    public void setActive(boolean on) {
        active = on;
        if (!on) clear();
        else invalidate();
    }

    public void setContentRect(int left, int top, int right, int bottom) {
        if (right - left < 2 || bottom - top < 2) return;
        if (content.left == left && content.top == top
                && content.right == right && content.bottom == bottom) return;
        content.set(left, top, right, bottom);
        invalidate();
    }

    public void setGuide(AiGuide g) {
        guide = g;
        if (g != null && g.valid) status = null;
        invalidate();
    }

    public void setAnalyzing(boolean on) {
        if (analyzing == on) return;
        analyzing = on;
        invalidate();
    }

    public void setStatus(String text, boolean error) {
        status = text;
        statusError = error;
        invalidate();
    }

    /** 还没有选定主角时，底部常驻的操作提示。 */
    public void setHint(String text) {
        hint = text;
        invalidate();
    }

    /** 重新选主角时先清掉上一次的框和方向，避免旧结果误导。 */
    public void clearGuide() {
        guide = null;
        analyzing = false;
        invalidate();
    }

    public void setSubjectPoint(float u, float v) {
        subjectU = u;
        subjectV = v;
        invalidate();
    }

    public void clearSubject() {
        subjectU = -1f;
        subjectV = -1f;
        invalidate();
    }

    public void clear() {
        guide = null;
        analyzing = false;
        status = null;
        statusError = false;
        hint = null;
        subjectU = -1f;
        subjectV = -1f;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!active) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        RectF c = new RectF(0, 0, w, h);
        if (content.width() > 2 && content.height() > 2) c.set(content);
        bodyPaint.setColor(0xCCE9EAF2);
        bodyPaint.setTextSize(sp(10.5f));

        if (subjectU >= 0f && subjectV >= 0f) {
            drawSubjectPoint(canvas, c);
        }

        AiGuide g = guide;
        if (g != null && g.valid) {
            drawTarget(canvas, c, g);
            drawSubjectBox(canvas, c, g);
            if (g.aligned) {
                drawAligned(canvas, c, g);
            } else {
                drawArrows(canvas, c, g);
                drawBanner(canvas, c, g.status, pickAdvice(g), false);
            }
        }

        if (status != null) {
            drawStatusChip(canvas, c, status, statusError);
        } else if (analyzing && g == null) {
            drawStatusChip(canvas, c, "AI 正在分析构图…", false);
        } else if ((g == null || !g.valid) && hint != null) {
            drawBanner(canvas, c, hint, "先选定主角，再按提示移动", false);
        }
    }

    private void drawSubjectPoint(Canvas canvas, RectF c) {
        float x = c.left + subjectU * c.width();
        float y = c.top + subjectV * c.height();
        boxPaint.setColor(0xFFFFD166);
        boxPaint.setStrokeWidth(dp(1.6f));
        canvas.drawCircle(x, y, dp(11f), boxPaint);
        canvas.drawLine(x - dp(16f), y, x - dp(6f), y, boxPaint);
        canvas.drawLine(x + dp(6f), y, x + dp(16f), y, boxPaint);
        canvas.drawLine(x, y - dp(16f), x, y - dp(6f), boxPaint);
        canvas.drawLine(x, y + dp(6f), x, y + dp(16f), boxPaint);
        drawLabel(canvas, "主角", x - dp(14f), y - dp(30f), 0xFF8A5A00);
        boxPaint.setColor(CORAL);
        boxPaint.setStrokeWidth(dp(2f));
    }

    private void drawSubjectBox(Canvas canvas, RectF c, AiGuide g) {
        box.set(c.left + g.subjX * c.width(), c.top + g.subjY * c.height(),
                c.left + (g.subjX + g.subjW) * c.width(),
                c.top + (g.subjY + g.subjH) * c.height());
        canvas.drawRect(box, boxPaint);
        String label = g.label == null || g.label.isEmpty() ? "主体" : g.label;
        drawLabel(canvas, label, box.left, Math.max(c.top + dp(2f), box.top - dp(19f)), 0xFF7A1E2C);
    }

    private void drawTarget(Canvas canvas, RectF c, AiGuide g) {
        box.set(c.left + g.targetX * c.width(), c.top + g.targetY * c.height(),
                c.left + (g.targetX + g.targetW) * c.width(),
                c.top + (g.targetY + g.targetH) * c.height());
        targetPaint.setColor(g.aligned ? GREEN : CYAN);
        if (g.aligned) targetPaint.setPathEffect(null);
        else targetPaint.setPathEffect(new DashPathEffect(new float[]{dp(7f), dp(5f)}, 0f));
        canvas.drawRect(box, targetPaint);
        drawLabel(canvas, g.aligned ? "理想位置" : "最佳位置",
                box.left, Math.max(c.top + dp(2f), box.top - dp(19f)),
                g.aligned ? 0xFF175C35 : 0xFF134A52);
    }

    private void drawAligned(Canvas canvas, RectF c, AiGuide g) {
        // 四角加粗，给一个“对上了”的视觉反馈
        float len = Math.min(box.width(), box.height()) * 0.18f;
        len = Math.max(dp(14f), Math.min(len, dp(30f)));
        Paint p = targetPaint;
        p.setPathEffect(null);
        p.setStrokeWidth(dp(3f));
        p.setColor(GREEN);
        canvas.drawLine(box.left, box.top, box.left + len, box.top, p);
        canvas.drawLine(box.left, box.top, box.left, box.top + len, p);
        canvas.drawLine(box.right, box.top, box.right - len, box.top, p);
        canvas.drawLine(box.right, box.top, box.right, box.top + len, p);
        canvas.drawLine(box.left, box.bottom, box.left + len, box.bottom, p);
        canvas.drawLine(box.left, box.bottom, box.left, box.bottom - len, p);
        canvas.drawLine(box.right, box.bottom, box.right - len, box.bottom, p);
        canvas.drawLine(box.right, box.bottom, box.right, box.bottom - len, p);
        p.setStrokeWidth(dp(2f));

        drawBanner(canvas, c, "构图已就位 · 可以拍摄", null, true);
    }

    private void drawArrows(Canvas canvas, RectF c, AiGuide g) {
        float pad = dp(26f);
        if (g.moveX < 0) drawChevron(canvas, c.left + pad, c.centerY(), -1f, 0f);
        if (g.moveX > 0) drawChevron(canvas, c.right - pad, c.centerY(), 1f, 0f);
        if (g.moveY < 0) drawChevron(canvas, c.centerX(), c.top + pad, 0f, -1f);
        if (g.moveY > 0) drawChevron(canvas, c.centerX(), c.bottom - pad, 0f, 1f);
    }

    private void drawChevron(Canvas canvas, float x, float y, float dx, float dy) {
        float len = dp(18f);
        float half = dp(13f);
        path.reset();
        if (dx < 0) {
            path.moveTo(x - len, y);
            path.lineTo(x + len * 0.4f, y - half);
            path.lineTo(x + len * 0.4f, y + half);
        } else if (dx > 0) {
            path.moveTo(x + len, y);
            path.lineTo(x - len * 0.4f, y - half);
            path.lineTo(x - len * 0.4f, y + half);
        } else if (dy < 0) {
            path.moveTo(x, y - len);
            path.lineTo(x - half, y + len * 0.4f);
            path.lineTo(x + half, y + len * 0.4f);
        } else {
            path.moveTo(x, y + len);
            path.lineTo(x - half, y - len * 0.4f);
            path.lineTo(x + half, y - len * 0.4f);
        }
        path.close();
        arrowPaint.setColor(0xE6FF5C7A);
        canvas.drawPath(path, arrowPaint);
    }

    private void drawBanner(Canvas canvas, RectF c, String text, String advice, boolean ok) {
        if (text == null || text.isEmpty()) return;
        float maxW = Math.max(dp(140f), c.width() - dp(32f));
        titlePaint.setTextSize(sp(ok ? 14f : 13f));
        String title = fit(titlePaint, text, maxW - dp(28f));
        float tw = titlePaint.measureText(title);
        float bh = advice == null || advice.isEmpty() ? dp(38f) : dp(54f);
        float bw = Math.min(maxW, Math.max(dp(120f), tw + dp(34f)));
        float left = c.centerX() - bw / 2f;
        float top = c.bottom - bh - dp(16f);
        box.set(left, top, left + bw, top + bh);

        bannerPaint.setColor(ok ? 0xE61B5E3A : 0xE60B0B10);
        canvas.drawRoundRect(box, dp(19f), dp(19f), bannerPaint);
        if (ok) {
            bannerPaint.setStyle(Paint.Style.STROKE);
            bannerPaint.setStrokeWidth(dp(1.5f));
            bannerPaint.setColor(0xCC4CD07D);
            canvas.drawRoundRect(box, dp(19f), dp(19f), bannerPaint);
            bannerPaint.setStyle(Paint.Style.FILL);
        }
        titlePaint.setColor(ok ? 0xFFD8FFE6 : 0xFFFFFFFF);
        float ty = advice == null || advice.isEmpty()
                ? box.centerY() + titlePaint.getTextSize() * 0.35f
                : box.top + dp(22f);
        canvas.drawText(title, box.centerX(), ty, titlePaint);
        if (advice != null && !advice.isEmpty()) {
            String a = fit(bodyPaint, advice, bw - dp(20f));
            canvas.drawText(a, box.centerX(), box.top + dp(42f), bodyPaint);
        }
    }

    private void drawStatusChip(Canvas canvas, RectF c, String text, boolean error) {
        bodyPaint.setTextSize(sp(12f));
        float maxW = Math.max(dp(140f), c.width() - dp(40f));
        String t = fit(bodyPaint, text, maxW);
        float tw = bodyPaint.measureText(t);
        float bw = Math.min(maxW + dp(24f), Math.max(dp(120f), tw + dp(30f)));
        float bh = dp(34f);
        float left = c.centerX() - bw / 2f;
        float top = c.top + dp(12f);
        box.set(left, top, left + bw, top + bh);
        bannerPaint.setColor(error ? 0xE65A1B22 : 0xE60B0B10);
        canvas.drawRoundRect(box, dp(17f), dp(17f), bannerPaint);
        bodyPaint.setColor(error ? 0xFFFFD9DE : 0xFFF4F5FA);
        bodyPaint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(t, box.centerX(), box.centerY() + bodyPaint.getTextSize() * 0.35f, bodyPaint);
        bodyPaint.setTextSize(sp(10.5f));
    }

    private void drawLabel(Canvas canvas, String text, float x, float y, int bg) {
        if (text == null || text.isEmpty()) return;
        String t = text.length() > 10 ? text.substring(0, 10) : text;
        float tw = labelPaint.measureText(t);
        box.set(x, y, x + tw + dp(12f), y + dp(18f));
        labelBgPaint.setColor(bg);
        canvas.drawRoundRect(box, dp(5f), dp(5f), labelBgPaint);
        canvas.drawText(t, x + dp(6f), y + dp(13f), labelPaint);
    }

    private String pickAdvice(AiGuide g) {
        if (g.advice == null || g.advice.isEmpty()) return null;
        // 模型建议有时很长，横幅只留一行
        return g.advice.length() > 32 ? g.advice.substring(0, 32) : g.advice;
    }

    private String fit(Paint p, String text, float maxWidth) {
        if (text == null) return "";
        if (p.measureText(text) <= maxWidth) return text;
        String ell = "…";
        int lo = 0, hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (p.measureText(text.substring(0, mid) + ell) <= maxWidth) lo = mid;
            else hi = mid - 1;
        }
        return text.substring(0, lo) + ell;
    }

    private float dp(float v) {
        return v * density;
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }
}
