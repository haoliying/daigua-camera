package com.qoder.daiguacamera;

/**
 * 相机滤镜：只做颜色与影调，不改变画面结构（与「风格」的卡通化叠加）。
 * 同一组参数同时用于 GL 预览/录像和照片的 CPU 成片，保证所见即所得。
 */
public final class CameraFilter {
    public final String id;
    public final String name;
    public final float bright;    // -0.2..0.2，加法亮度
    public final float contrast;  // 0.7..1.3
    public final float sat;       // 0..1.5
    public final float temp;      // -1 冷 .. 1 暖
    public final float vignette;  // 0..0.6
    public final float grain;     // 0..0.3

    private CameraFilter(String id, String name, float bright, float contrast, float sat,
                         float temp, float vignette, float grain) {
        this.id = id;
        this.name = name;
        this.bright = bright;
        this.contrast = contrast;
        this.sat = sat;
        this.temp = temp;
        this.vignette = vignette;
        this.grain = grain;
    }

    public static final CameraFilter[] ALL = {
            new CameraFilter("none", "原图", 0f, 1f, 1f, 0f, 0f, 0f),
            new CameraFilter("vivid", "鲜明", 0.02f, 1.10f, 1.28f, 0.04f, 0f, 0f),
            new CameraFilter("soft", "柔和", 0.04f, 0.94f, 0.90f, 0.08f, 0.04f, 0.02f),
            new CameraFilter("film", "胶片", 0.01f, 1.06f, 1.04f, 0.14f, 0.16f, 0.12f),
            new CameraFilter("retro", "复古", 0.02f, 0.96f, 0.84f, 0.30f, 0.26f, 0.10f),
            new CameraFilter("mono", "黑白", 0f, 1.12f, 0f, 0f, 0.10f, 0.05f),
            new CameraFilter("warm", "暖阳", 0.03f, 1.04f, 1.08f, 0.38f, 0f, 0f),
            new CameraFilter("cool", "冷调", 0f, 1.04f, 1.04f, -0.34f, 0f, 0f),
            new CameraFilter("teal", "青橙", 0.01f, 1.10f, 1.16f, 0.10f, 0.08f, 0.02f),
    };

    public static CameraFilter byId(String id) {
        for (CameraFilter f : ALL) {
            if (f.id.equals(id)) return f;
        }
        return ALL[0];
    }

    public boolean isNeutral() {
        return Math.abs(bright) < 0.001f && Math.abs(contrast - 1f) < 0.001f
                && Math.abs(sat - 1f) < 0.001f && Math.abs(temp) < 0.001f
                && vignette < 0.001f && grain < 0.001f;
    }

    /** 转成相册调色参数，照片成片用同一套算法。 */
    public AdjustPreset toAdjust() {
        return AdjustPreset.make("cam_" + id, name, false, bright, contrast, sat, temp,
                0f, 0f, vignette, grain, 0f);
    }
}
