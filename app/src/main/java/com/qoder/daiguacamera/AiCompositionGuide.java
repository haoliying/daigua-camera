package com.qoder.daiguacamera;

/**
 * 把「主体在哪、应该在哪」换算成可执行的引导：
 * 手机往哪边移动、要不要自动变焦、是否已经到位。
 *
 * 纯 Java，不依赖 Android，方便单独验证坐标和方向。
 */
public final class AiCompositionGuide {
    /** 位置容差（画面宽/高的比例）。 */
    public static final float TOL_X = 0.05f;
    public static final float TOL_Y = 0.06f;
    /** 主体大小容差。 */
    public static final float TOL_SIZE = 0.15f;
    /**
     * 最多调整几轮：之后的下一轮直接给出「已调整到位」，
     * 避免模型每次微调目标导致用户一直停不下来。
     */
    public static final int MAX_ADJUST_ROUNDS = 5;

    private AiCompositionGuide() {
    }

    public static AiGuide build(String label, float[] subject, float[] target,
                                float modelZoom, String advice,
                                float curZoom, float minZoom, float maxZoom) {
        return evaluate(label, subject, target, modelZoom, advice,
                curZoom, minZoom, maxZoom, 1f, false, false);
    }

    /**
     * 用「锁定的目标框」重新计算一次引导。
     * 同一轮拍摄里目标框保持不动，模型每次重新猜的目标不会再把用户支使得来回跑；
     * 随着调整轮次增加逐步放宽容差，到达上限后直接判定到位。
     *
     * @param round    已经给过几次“还需要调整”的引导（从 0 开始）
     * @param latched  上一轮已经到位；到位后要更宽容，避免轻微抖动就重新指挥
     * @param mirrored 前置摄像头镜像预览：左右方向要反过来
     */
    public static AiGuide refine(AiGuide raw, float[] lockedTarget, int round,
                                 boolean latched, boolean mirrored,
                                 float curZoom, float minZoom, float maxZoom) {
        if (raw == null || !raw.valid) return raw;
        float[] subject = new float[]{raw.subjX, raw.subjY, raw.subjW, raw.subjH};
        float[] target = lockedTarget != null ? lockedTarget
                : new float[]{raw.targetX, raw.targetY, raw.targetW, raw.targetH};
        float scale = 1f + Math.min(6, Math.max(0, round)) * 0.20f;
        if (latched) scale = Math.max(scale, 1.8f);
        boolean force = !latched && round >= MAX_ADJUST_ROUNDS;
        return evaluate(raw.label, subject, target, 1f, raw.advice,
                curZoom, minZoom, maxZoom, scale, force, mirrored);
    }

    private static AiGuide evaluate(String label, float[] subject, float[] target,
                                    float modelZoom, String advice,
                                    float curZoom, float minZoom, float maxZoom,
                                    float tolScale, boolean forceAligned, boolean mirrored) {
        AiGuide g = new AiGuide();
        float[] s = sanitize(subject);
        if (s == null) return g;

        String name = cleanLabel(label);
        float[] t = sanitizeTarget(target);
        if (t == null) t = fallbackTarget(s, name, modelZoom);

        g.valid = true;
        g.label = name;
        g.advice = cleanAdvice(advice);
        g.subjX = s[0];
        g.subjY = s[1];
        g.subjW = s[2];
        g.subjH = s[3];
        g.targetX = t[0];
        g.targetY = t[1];
        g.targetW = t[2];
        g.targetH = t[3];

        float scx = s[0] + s[2] / 2f;
        float scy = s[1] + s[3] / 2f;
        float tcx = t[0] + t[2] / 2f;
        float tcy = t[1] + t[3] / 2f;
        float ex = tcx - scx;
        float ey = tcy - scy;

        float ratioW = t[2] / Math.max(0.01f, s[2]);
        float ratioH = t[3] / Math.max(0.01f, s[3]);
        float ratio = (float) Math.sqrt(Math.max(0.0001f, ratioW * ratioH));
        if (!Float.isFinite(ratio) || ratio <= 0f) ratio = 1f;
        // 远处的小主体会算出很大的比值：夹到 8 倍继续引导拉近，而不是当成“已经合适”
        ratio = clamp(ratio, 0.2f, 8f);

        curZoom = Math.max(0.05f, curZoom);
        minZoom = Math.max(0.05f, Math.min(minZoom, curZoom));
        maxZoom = Math.max(minZoom, maxZoom);

        float tolX = TOL_X * tolScale;
        float tolY = TOL_Y * tolScale;
        float tolSize = TOL_SIZE * tolScale;
        boolean posOk = Math.abs(ex) <= tolX && Math.abs(ey) <= tolY;
        // 变焦已经到头时，大小只差一点就不算问题，避免一直提示“靠近一点”
        boolean zoomBlocked = ratio > 1f
                ? curZoom >= maxZoom - 0.001f
                : curZoom <= minZoom + 0.001f;
        boolean sizeOk = Math.abs(ratio - 1f) <= tolSize
                || (posOk && zoomBlocked && Math.abs(ratio - 1f) <= 0.30f);
        g.aligned = posOk && sizeOk;

        // 把主体往右推 = 手机往左移；把主体往下推 = 手机上抬。
        g.moveX = ex > tolX ? -1 : (ex < -tolX ? 1 : 0);
        g.moveY = ey > tolY ? -1 : (ey < -tolY ? 1 : 0);
        // 前置镜像预览里，左右方向与实际移动手机的方向相反
        if (mirrored) g.moveX = -g.moveX;

        g.zoomRatio = ratio;

        // 位置差太多时先别变焦，否则一边追主体一边缩放容易来回摆。
        boolean canZoom = Math.abs(ex) <= 0.08f && Math.abs(ey) <= 0.10f;
        // 每轮最多变 12%，接近目标时不容易冲过头
        float step = clamp((float) Math.pow(ratio, 0.7), 0.88f, 1.12f);
        boolean wantZoom = !g.aligned && !zoomBlocked && Math.abs(ratio - 1f) > 0.12f;
        float want = (canZoom && wantZoom) ? curZoom * step : curZoom;
        g.autoZoom = clamp(want, minZoom, maxZoom);
        g.zooming = !forceAligned
                && Math.abs(g.autoZoom - curZoom) > Math.max(0.01f, curZoom * 0.01f);

        if (forceAligned) {
            // 已经给过足够多轮引导：不再要求调整，直接收尾
            g.aligned = true;
            g.moveX = 0;
            g.moveY = 0;
            g.zooming = false;
            g.autoZoom = curZoom;
        }

        g.status = forceAligned ? "已经调整到位，可以拍摄"
                : statusText(g, canZoom, sizeOk);
        return g;
    }

    private static String statusText(AiGuide g, boolean canZoom, boolean sizeOk) {
        if (g.aligned) return "构图已就位，可以拍摄";
        StringBuilder sb = new StringBuilder();
        if (g.moveX < 0) sb.append("向左移动手机");
        else if (g.moveX > 0) sb.append("向右移动手机");
        if (g.moveY < 0) append(sb, "向上抬手机");
        else if (g.moveY > 0) append(sb, "向下压手机");
        if (g.zooming) {
            append(sb, g.zoomRatio > 1f ? "自动拉近" : "自动拉远");
        } else if (!sizeOk && canZoom) {
            // 变焦已经到头：提示用脚靠近 / 后退
            append(sb, g.zoomRatio > 1f ? "已到变焦上限，靠近一点" : "已到最广角，退后一点");
        }
        if (sb.length() == 0) sb.append("构图不错，可以拍摄");
        return sb.toString();
    }

    private static void append(StringBuilder sb, String text) {
        if (sb.length() > 0) sb.append(" · ");
        sb.append(text);
    }

    /** 当前主体框：宽高至少 2%（太小的框按中心扩到 2%，不直接判失败），且必须落在画面内。 */
    public static float[] sanitize(float[] b) {
        if (b == null || b.length < 4) return null;
        float x = b[0], y = b[1], w = b[2], h = b[3];
        if (!Float.isFinite(x) || !Float.isFinite(y)
                || !Float.isFinite(w) || !Float.isFinite(h)) return null;
        if (w <= 0f || h <= 0f) return null;
        // 远处的小主体，模型常给出不到 2% 的框；按中心补到下限，继续给“拉近”的引导，
        // 而不是整次分析判失败
        if (w < 0.02f || h < 0.02f) {
            float cx = x + w / 2f;
            float cy = y + h / 2f;
            w = Math.max(w, 0.02f);
            h = Math.max(h, 0.02f);
            x = cx - w / 2f;
            y = cy - h / 2f;
        }
        w = Math.min(w, 0.98f);
        h = Math.min(h, 0.98f);
        x = clamp(x, 0f, 1f - w);
        y = clamp(y, 0f, 1f - h);
        return new float[]{x, y, w, h};
    }

    /** 模型给的目标框：限制在画面中段，避免贴边或大得离谱。 */
    public static float[] sanitizeTarget(float[] b) {
        float[] s = sanitize(b);
        if (s == null) return null;
        float w = clamp(s[2], 0.12f, 0.86f);
        float h = clamp(s[3], 0.12f, 0.84f);
        float cx = s[0] + s[2] / 2f;
        float cy = s[1] + s[3] / 2f;
        cx = clamp(cx, 0.18f, 0.82f);
        cy = clamp(cy, 0.18f, 0.80f);
        cx = clamp(cx, w / 2f + 0.02f, 1f - w / 2f - 0.02f);
        cy = clamp(cy, h / 2f + 0.03f, 1f - h / 2f - 0.03f);
        return new float[]{cx - w / 2f, cy - h / 2f, w, h};
    }

    /** 模型没给目标框时，按三分法 + 头顶留白算一个。 */
    public static float[] fallbackTarget(float[] s, String label, float modelZoom) {
        boolean person = isPerson(label);
        float h;
        if (person) {
            h = 0.46f;
        } else {
            float z = (Float.isFinite(modelZoom) && modelZoom > 0.4f && modelZoom < 4f)
                    ? modelZoom : 1.15f;
            h = clamp(s[3] * z, 0.26f, 0.52f);
        }
        float w = clamp(s[2] * h / Math.max(0.02f, s[3]), 0.10f, 0.86f);
        float cx = (s[0] + s[2] / 2f) <= 0.5f ? 1f / 3f : 2f / 3f;
        float cy = clamp(0.44f, h / 2f + 0.06f, 0.94f - h / 2f);
        float x = clamp(cx - w / 2f, 0.02f, 0.98f - w);
        float y = clamp(cy - h / 2f, 0.02f, 0.98f - h);
        return new float[]{x, y, w, h};
    }

    public static boolean isPerson(String label) {
        if (label == null) return false;
        String l = label.toLowerCase();
        return label.contains("人") || label.contains("脸")
                || label.contains("孩") || label.contains("女")
                || label.contains("男") || label.contains("自拍")
                || l.contains("person") || l.contains("people")
                || l.contains("portrait") || l.contains("face")
                || l.contains("selfie") || l.contains("man") || l.contains("woman");
    }

    private static String cleanLabel(String label) {
        if (label == null) return "主体";
        String s = label.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.isEmpty()) return "主体";
        return s.length() > 10 ? s.substring(0, 10) : s;
    }

    private static String cleanAdvice(String advice) {
        if (advice == null) return "";
        String s = advice.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.length() > 60) s = s.substring(0, 60);
        return s;
    }

    private static float clamp(float v, float lo, float hi) {
        if (hi < lo) return lo;
        return Math.max(lo, Math.min(hi, v));
    }
}
