package com.qoder.daiguacamera;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 大模型接口配置（OpenAI 兼容的 chat/completions，支持视觉输入）。
 * 只保存在本机应用私有 SharedPreferences 里，不会写进日志或上传到别处。
 */
public class LlmConfig {
    private static final String PREFS = "llm";
    private static final String KEY_URL = "url";
    private static final String KEY_KEY = "key";
    private static final String KEY_MODEL = "model";
    private static final String KEY_FORCE = "force_vision";

    public static final String DEFAULT_URL = "https://api.openai.com/v1";
    public static final String DEFAULT_MODEL = "gpt-4o-mini";

    public String baseUrl = DEFAULT_URL;
    public String apiKey = "";
    public String model = DEFAULT_MODEL;
    /** 用户确认自己的服务对纯文本模型名也支持图片时，跳过能力拦截。 */
    public boolean forceVision;

    public static LlmConfig load(Context ctx) {
        LlmConfig c = new LlmConfig();
        if (ctx == null) return c;
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        c.baseUrl = p.getString(KEY_URL, DEFAULT_URL);
        c.apiKey = p.getString(KEY_KEY, "");
        c.model = p.getString(KEY_MODEL, DEFAULT_MODEL);
        c.forceVision = p.getBoolean(KEY_FORCE, false);
        return c;
    }

    public void save(Context ctx) {
        if (ctx == null) return;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_URL, baseUrl)
                .putString(KEY_KEY, apiKey)
                .putString(KEY_MODEL, model)
                .putBoolean(KEY_FORCE, forceVision)
                .apply();
    }

    public LlmConfig copy() {
        LlmConfig c = new LlmConfig();
        c.baseUrl = baseUrl;
        c.apiKey = apiKey;
        c.model = model;
        c.forceVision = forceVision;
        return c;
    }

    public boolean ready() {
        return baseUrl != null && !baseUrl.trim().isEmpty()
                && apiKey != null && !apiKey.trim().isEmpty()
                && model != null && !model.trim().isEmpty();
    }

    /** 用户可能填 https://host/v1，也可能直接贴完整的 /chat/completions。 */
    public String endpoint() {
        String u = baseUrl == null ? "" : baseUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (!u.endsWith("/chat/completions")) u += "/chat/completions";
        return u;
    }

    public String describe() {
        String m = model == null || model.trim().isEmpty() ? "未设置模型" : model.trim();
        return m;
    }
}
