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

    private AiCompositionGuide() {
    }

    public static AiGuide build(String label, float[] subject, float[] target,
                                float modelZoom, String advice,
                                float curZoom, float minZoom, float maxZoom) {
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

        boolean posOk = Math.abs(ex) <= TOL_X && Math.abs(ey) <= TOL_Y;
        boolean sizeOk = Math.abs(ratio - 1f) <= TOL_SIZE;
        g.aligned = posOk && sizeOk;

        // 把主体往右推 = 手机往左移；把主体往下推 = 手机上抬。
        g.moveX = ex > TOL_X ? -1 : (ex < -TOL_X ? 1 : 0);
        g.moveY = ey > TOL_Y ? -1 : (ey < -TOL_Y ? 1 : 0);

        curZoom = Math.max(0.05f, curZoom);
        minZoom = Math.max(0.05f, Math.min(minZoom, curZoom));
        maxZoom = Math.max(minZoom, maxZoom);
        g.zoomRatio = ratio;

        // 位置差太多时先别变焦，否则一边追主体一边缩放容易来回摆。
        boolean canZoom = Math.abs(ex) <= 0.10f && Math.abs(ey) <= 0.12f;
        float step = clamp((float) Math.pow(ratio, 0.7), 0.85f, 1.20f);
        boolean wantZoom = !g.aligned && Math.abs(ratio - 1f) > 0.08f;
        float want = (canZoom && wantZoom) ? curZoom * step : curZoom;
        g.autoZoom = clamp(want, minZoom, maxZoom);
        g.zooming = Math.abs(g.autoZoom - curZoom) > Math.max(0.01f, curZoom * 0.01f);

        g.status = statusText(g, canZoom, sizeOk);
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
