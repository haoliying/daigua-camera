package com.qoder.daiguacamera;

/**
 * 滤镜推荐器：对一帧降采样的取景画面做轻量统计（亮度、饱和、色温、反差、
 * 肤色/绿色占比），给出一个最合适的相机滤镜和一句推荐理由。
 *
 * 全部是传统图像统计，不联网、不依赖模型，任何机型都能跑。
 */
public final class FilterAdvisor {

    /** 一次推荐结果。 */
    public static final class Result {
        public final CameraFilter filter;
        public final String reason;
        public final float confidence;

        Result(CameraFilter filter, String reason, float confidence) {
            this.filter = filter;
            this.reason = reason;
            this.confidence = confidence;
        }
    }

    private FilterAdvisor() {
    }

    /**
     * @param px      ARGB 像素，行序从上到下
     * @param faces   当前画面里检测到的人脸数量（没有就传 0）
     * @param current 当前已选的滤镜；如果推荐结果就是它，则返回 null
     * @return 推荐结果；画面没有明显倾向时返回 null
     */
    public static Result recommend(int[] px, int w, int h, int faces, CameraFilter current) {
        if (px == null || w < 16 || h < 16) return null;
        try {
            return new Engine(px, w, h, faces, current).run();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class Engine {
        final int[] px;
        final int w, h;
        final int faces;
        final CameraFilter current;

        float meanLuma, contrast, sat, warmth, skin, green, bright;

        Engine(int[] px, int w, int h, int faces, CameraFilter current) {
            this.px = px;
            this.w = w;
            this.h = h;
            this.faces = faces;
            this.current = current;
        }

        Result run() {
            sample();
            CameraFilter pick = null;
            String reason = null;
            float conf = 0f;

            if (meanLuma < 0.20f) {
                pick = CameraFilter.byId("film");
                reason = "画面偏暗，胶片更有氛围";
                conf = 0.70f;
            } else if (faces > 0 || skin > 0.055f) {
                pick = CameraFilter.byId("soft");
                reason = "有人像，柔和更衬肤色";
                conf = 0.78f;
            } else if (green > 0.34f) {
                pick = CameraFilter.byId("vivid");
                reason = "草木占画面多，鲜明更通透";
                conf = 0.66f;
            } else if (sat < 0.20f) {
                pick = CameraFilter.byId("vivid");
                reason = "色彩偏淡，鲜明更出彩";
                conf = 0.62f;
            } else if (meanLuma > 0.55f && contrast < 0.13f) {
                pick = CameraFilter.byId("film");
                reason = "光线平淡，胶片增加层次";
                conf = 0.58f;
            } else if (warmth < -0.05f) {
                pick = CameraFilter.byId("warm");
                reason = "画面偏冷，暖阳更舒服";
                conf = 0.56f;
            } else if (sat > 0.48f) {
                pick = CameraFilter.byId("soft");
                reason = "色彩偏浓，柔和更自然";
                conf = 0.52f;
            }

            if (pick == null || conf < 0.5f) return null;
            if (current != null && pick.id.equals(current.id)) return null;
            return new Result(pick, reason, conf);
        }

        void sample() {
            int step = Math.max(1, w / 48);
            int n = 0;
            double sumL = 0, sumL2 = 0, sumS = 0, sumW = 0;
            int skinN = 0, greenN = 0;
            for (int y = step / 2; y < h; y += step) {
                for (int x = step / 2; x < w; x += step) {
                    int c = px[y * w + x];
                    float r = ((c >> 16) & 0xFF) / 255f;
                    float g = ((c >> 8) & 0xFF) / 255f;
                    float b = (c & 0xFF) / 255f;
                    float l = 0.299f * r + 0.587f * g + 0.114f * b;
                    float mx = Math.max(r, Math.max(g, b));
                    float mn = Math.min(r, Math.min(g, b));
                    float s = mx <= 0.001f ? 0f : (mx - mn) / mx;
                    sumL += l;
                    sumL2 += l * l;
                    sumS += s;
                    sumW += r - b;
                    if (r > 0.24f && r > g * 1.05f && g >= b * 0.90f && r - b > 0.04f) skinN++;
                    if (g > r * 1.06f && g > b * 1.06f) greenN++;
                    n++;
                }
            }
            if (n == 0) return;
            meanLuma = (float) (sumL / n);
            float var = (float) (sumL2 / n) - meanLuma * meanLuma;
            contrast = (float) Math.sqrt(Math.max(0f, var));
            sat = (float) (sumS / n);
            warmth = (float) (sumW / n);
            skin = skinN / (float) n;
            green = greenN / (float) n;
            bright = meanLuma;
        }
    }
}
