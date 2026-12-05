package com.qoder.daiguacamera;

/**
 * 一次 AI 构图分析的结果。
 * 坐标全部是画面内归一化坐标（0~1，左上角为原点，y 向下）。
 * 这个类不依赖 Android，方便单独跑逻辑测试。
 */
public class AiGuide {
    public boolean valid;
    /** 主体是否已经落在理想位置、大小也合适。 */
    public boolean aligned;

    /** 主体名称，如「人」「猫」「花」。 */
    public String label = "主体";
    /** 模型给的一句构图建议（已截断，可直接显示）。 */
    public String advice = "";

    /** 主体当前外接框。 */
    public float subjX, subjY, subjW, subjH;
    /** 理想外接框（三分法 / 留白 / 大小）。 */
    public float targetX, targetY, targetW, targetH;

    /** 相机该往哪边动：-1 左/上，0 不动，1 右/下。 */
    public int moveX;
    public int moveY;

    /** 本轮自动变焦建议（显示倍率，已按机型范围限制）。 */
    public float autoZoom = 1f;
    /** 本轮是否需要真的动一下变焦。 */
    public boolean zooming;
    /** 理想倍率相对当前倍率的比值，用于文案。 */
    public float zoomRatio = 1f;

    /** 一行操作提示，如「向左移动手机 · 向上抬手机」。 */
    public String status = "";
}
