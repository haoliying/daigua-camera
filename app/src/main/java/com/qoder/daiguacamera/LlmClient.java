package com.qoder.daiguacamera;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 调用 OpenAI 兼容的视觉大模型：发一张缩略图，要回主体框和理想构图框。
 * 只依赖 HttpURLConnection，不引入第三方 SDK；接口地址必须是 https。
 */
public final class LlmClient {
    private static final int CONNECT_TIMEOUT_MS = 8_000;
    private static final int READ_TIMEOUT_MS = 45_000;
    private static final int MAX_RESPONSE_BYTES = 1 << 20;

    private LlmClient() {
    }

    public static AiGuide analyze(LlmConfig cfg, byte[] jpeg, String hint,
                                  float pointU, float pointV,
                                  float curZoom, float minZoom, float maxZoom,
                                  int imageWidth, int imageHeight) throws IOException {
        if (cfg == null || !cfg.ready()) throw new IOException("大模型还没配置好");
        if (jpeg == null || jpeg.length == 0) throw new IOException("没有取到画面");

        String image = "data:image/jpeg;base64,"
                + Base64.encodeToString(jpeg, Base64.NO_WRAP);
        String text = request(cfg, buildPrompt(hint, pointU, pointV), image, 360);
        return parseGuide(text, hint, pointU, pointV,
                curZoom, minZoom, maxZoom, imageWidth, imageHeight);
    }

    /** 解析模型回复；格式不合格但用户点选了主角时，退回本地构图建议。 */
    private static AiGuide parseGuide(String text, String hint,
                                      float pointU, float pointV,
                                      float curZoom, float minZoom, float maxZoom,
                                      int imageWidth, int imageHeight) throws IOException {
        JSONObject json = null;
        try {
            json = extractJson(text);
        } catch (IOException ignored) {
            // 交给下面的本地兜底
        }

        if (json != null) {
            JSONObject subject = json.optJSONObject("subject");
            float[] s = bbox(subject, imageWidth, imageHeight);
            JSONObject target = json.optJSONObject("target");
            float[] t = bbox(target, imageWidth, imageHeight);
            String label = subject == null ? null : subject.optString("label", null);
            if (label == null || label.trim().isEmpty()) label = json.optString("label", hint);
            float zoom = (float) json.optDouble("zoom", 1.0);
            String advice = json.optString("advice", json.optString("suggestion", ""));
            AiGuide g = AiCompositionGuide.build(label, s, t, zoom, advice,
                    curZoom, minZoom, maxZoom);
            if (g.valid) return g;
        }

        // 模型没给出可用框（没认出来 / 不按 JSON 回）：用用户点选的位置兜底，
        // 至少还能给方向和变焦建议，不用一直卡在“分析失败”
        if (pointU >= 0f && pointV >= 0f) {
            AiGuide g = localGuide(pointU, pointV, hint,
                    "AI 没返回可用结果，先用本地构图建议，可再点一次重试",
                    curZoom, minZoom, maxZoom);
            if (g.valid) return g;
        }
        throw new IOException(json == null
                ? "模型没有按 JSON 返回（回复：" + shortReply(text) + "）"
                : "模型返回的主体位置不完整（回复：" + shortReply(text) + "）");
    }

    /** 把模型回复压成一小段，放进错误提示里方便排查。 */
    private static String shortReply(String text) {
        if (text == null) return "空";
        String t = text.trim().replaceAll("\\s+", " ");
        if (t.isEmpty()) return "空";
        return t.length() > 120 ? t.substring(0, 120) + "…" : t;
    }

    private static AiGuide localGuide(float u, float v, String hint, String advice,
                                      float curZoom, float minZoom, float maxZoom) {
        float w = 0.20f, h = 0.28f;
        float x = clamp(u - w / 2f, 0f, 1f - w);
        float y = clamp(v - h / 2f, 0f, 1f - h);
        String label = hint == null || hint.trim().isEmpty() ? "主体" : hint.trim();
        return AiCompositionGuide.build(label, new float[]{x, y, w, h}, null, 1f, advice,
                curZoom, minZoom, maxZoom);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** 连接测试：只发一句话，确认地址、密钥、模型名和额度是否可用。 */
    public static String test(LlmConfig cfg) throws IOException {
        return test(cfg, null);
    }

    /** 带图连接测试：能真正验证模型是否支持图片输入。 */
    public static String test(LlmConfig cfg, byte[] jpeg) throws IOException {
        if (cfg == null || !cfg.ready()) throw new IOException("请先填完整接口、密钥和模型");
        String image = (jpeg == null || jpeg.length == 0) ? null
                : "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP);
        String text = request(cfg, "这是一次连接测试，请只回复：OK", image, 12);
        String t = text == null ? "" : text.trim();
        if (t.length() > 80) t = t.substring(0, 80);
        return t;
    }

    private static String buildPrompt(String hint, float u, float v) {
        String picked;
        if (u >= 0f && v >= 0f) {
            picked = String.format(java.util.Locale.US,
                    "用户在画面坐标 (%.2f, %.2f) 附近点选了这个主角，请以它为准。",
                    u, v);
        } else {
            picked = "用户没有点选，请自动选择画面中最主要的拍摄主体（优先人，其次动物、静物、景物）。";
        }
        String kind = hint == null || hint.trim().isEmpty() ? "" : "（用户描述：" + hint.trim() + "）";
        return "你是一名手机摄影构图教练，正在帮用户把画面调到最佳构图。\n"
                + "画面坐标归一化为 0~1，左上角是 (0,0)，右下角是 (1,1)，x 向右，y 向下。\n"
                + picked + kind + "\n"
                + "请完成三件事：\n"
                + "1. 给出主角在当前画面里的外接框 subject（要包含完整主体，不要圈住整个画面）。\n"
                + "2. 按经典摄影标准给出主角的理想外接框 target：优先三分法/黄金分割，人物头顶留 5%~12% 空间，"
                + "视线或运动方向多留空间，不要切掉手脚；人像高度约占画面 35%~65%，其他主体约占 25%~55%。\n"
                + "3. 估算达到理想大小时需要的相对变焦倍数 zoom（1 表示不变，大于 1 拉近）。\n"
                + "要求：target 只由画面内容和主体决定，多轮之间要保持稳定，不要这轮放左边、下轮放右边。\n"
                + "如果主体当前的位置和大小已经接近理想构图（偏差约 5% 以内），"
                + "请让 target 与 subject 基本重合，并把 aligned 设为 true，不要再要求微小调整。\n"
                + "只输出一个 JSON 对象，不要 Markdown、不要解释。格式：\n"
                + "{\"subject\":{\"label\":\"人\",\"x\":0.42,\"y\":0.30,\"w\":0.20,\"h\":0.45},"
                + "\"target\":{\"x\":0.30,\"y\":0.20,\"w\":0.26,\"h\":0.55},"
                + "\"zoom\":1.2,\"aligned\":false,\"advice\":\"主体偏右下，向左移动手机并稍微拉近\"}\n"
                + "所有数值用 0~1 的小数；没有把握时也要给出最接近的估计，不要留空。";
    }

    private static final class HttpError extends IOException {
        final int code;
        final String body;

        HttpError(int code, String body) {
            super("HTTP " + code);
            this.code = code;
            this.body = body;
        }
    }

    private static String request(LlmConfig cfg, String prompt, String imageDataUrl, int maxTokens)
            throws IOException {
        String endpoint = cfg.endpoint();
        URL url;
        try {
            url = new URL(endpoint);
        } catch (Exception e) {
            throw new IOException("接口地址格式不对");
        }
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IOException("接口地址必须以 https:// 开头");
        }

        // 先用最常见的 max_tokens；有些新模型只认 max_completion_tokens，
        // 或不允许改 temperature，命中 400 时自动换一种再试
        int tokenMode = 1;
        boolean withTemp = true;
        while (true) {
            try {
                return post(url, cfg, prompt, imageDataUrl, maxTokens, withTemp, tokenMode);
            } catch (HttpError e) {
                String low = e.body == null ? "" : e.body.toLowerCase(java.util.Locale.US);
                boolean tokenIssue = e.code == 400
                        && (low.contains("max_tokens") || low.contains("max_completion_tokens"));
                if (tokenIssue && tokenMode == 1) {
                    tokenMode = 2;
                    continue;
                }
                if (tokenIssue && tokenMode == 2) {
                    tokenMode = 0;
                    continue;
                }
                if (e.code == 400 && low.contains("temperature") && withTemp) {
                    withTemp = false;
                    continue;
                }
                throw new IOException(httpError(e.code, e.body));
            }
        }
    }

    private static String post(URL url, LlmConfig cfg, String prompt, String imageDataUrl,
                               int maxTokens, boolean withTemp, int tokenMode) throws IOException {
        JSONObject root = new JSONObject();
        try {
            root.put("model", cfg.model.trim());
            if (withTemp) root.put("temperature", 0.2);
            if (tokenMode == 1) root.put("max_tokens", maxTokens);
            else if (tokenMode == 2) root.put("max_completion_tokens", maxTokens);
            JSONArray content = new JSONArray();
            // 图片放在文字前：硅基流动的 InternVL 等模型要求这个顺序，Qwen/GLM 也兼容
            if (imageDataUrl != null) {
                content.put(new JSONObject().put("type", "image_url")
                        .put("image_url", new JSONObject().put("url", imageDataUrl)
                                // 构图判断不需要高分辨率，low 明显更快也更省
                                .put("detail", "low")));
            }
            content.put(new JSONObject().put("type", "text").put("text", prompt));
            JSONArray messages = new JSONArray();
            messages.put(new JSONObject().put("role", "user").put("content", content));
            root.put("messages", messages);
        } catch (Exception e) {
            throw new IOException("请求参数有误");
        }

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey.trim());
            byte[] body = root.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(body.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body);
            }

            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String text = in == null ? "" : readLimited(in, MAX_RESPONSE_BYTES);
            if (code < 200 || code >= 300) {
                throw new HttpError(code, text);
            }

            String content = contentOf(text);
            if (content == null || content.trim().isEmpty()) {
                throw new IOException("模型没有返回内容（请确认模型名支持图片输入）");
            }
            return content;
        } catch (java.net.UnknownHostException e) {
            throw new IOException("域名解析失败：检查网络，或换一个能访问的接口地址");
        } catch (java.net.ConnectException e) {
            throw new IOException("连不上接口服务器：检查网络或代理");
        } catch (java.net.SocketTimeoutException e) {
            String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(java.util.Locale.US);
            if (m.contains("connect")) {
                throw new IOException("连接接口超时：该地址从手机网络不通（境外接口常需代理，建议换国内可访问的接口）");
            }
            throw new IOException("等待模型回复超时：模型排队或推理较慢，建议换更快的视觉模型");
        } catch (javax.net.ssl.SSLException e) {
            throw new IOException("HTTPS 握手失败：检查接口地址和系统时间");
        } catch (IOException e) {
            if (e instanceof HttpError) throw e;
            String m = e.getMessage();
            if (m == null || m.trim().isEmpty()) m = "网络异常";
            throw new IOException("网络请求失败：" + (m.length() > 80 ? m.substring(0, 80) : m));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String httpError(int code, String body) {
        String low = body == null ? "" : body.toLowerCase(java.util.Locale.US);
        String raw = body == null ? "" : body.trim().replaceAll("\\s+", " ");
        if (raw.length() > 240) raw = raw.substring(0, 240) + "…";
        String hint;
        if (code == 401) {
            hint = "鉴权失败（401）：API Key 不正确";
        } else if (code == 403) {
            boolean money = low.contains("balance") || low.contains("quota") || low.contains("credit")
                    || low.contains("insufficient") || raw.contains("余额") || raw.contains("额度");
            hint = money ? "账户余额不足或额度已用尽（403），请到服务商后台充值"
                    : "没有权限（403）：API Key 或该模型的权限不对";
        } else if (code == 404) {
            hint = "接口地址不对（404）：确认地址是否要带 /v1，或该模型是否已下线";
        } else if (code == 429) {
            hint = "请求太频繁或额度不足（429），稍后再试";
        } else if (code >= 500) {
            hint = "模型服务出错（" + code + "），稍后重试";
        } else if (code == 400
                && (low.contains("image") || low.contains("image_url"))
                && (low.contains("support") || low.contains("not") || low.contains("invalid"))) {
            hint = "当前模型不接受图片输入（400）：请换视觉模型";
        } else if (code == 400 && low.contains("model")
                && (low.contains("not found") || low.contains("does not exist")
                || low.contains("invalid") || low.contains("unknown"))) {
            hint = "模型名不对（400）：检查设置里填的模型 ID";
        } else if (code >= 200 && code < 300) {
            hint = "接口返回内容无法解析";
        } else {
            hint = "接口报错 HTTP " + code;
        }
        if (raw.isEmpty()) return hint;
        return hint + "\n接口返回：" + raw;
    }

    private static String contentOf(String text) throws IOException {
        try {
            JSONObject root = new JSONObject(text);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return null;
            JSONObject choice = choices.getJSONObject(0);
            JSONObject msg = choice.optJSONObject("message");
            if (msg == null) return null;
            String content = textOf(msg.opt("content"));
            String finish = choice.optString("finish_reason", "");
            if (content == null || content.trim().isEmpty()) {
                // 少数模型把内容只放在 reasoning_content 里
                content = textOf(msg.opt("reasoning_content"));
            }
            if (content == null || content.trim().isEmpty()) {
                if ("length".equals(finish)) {
                    throw new IOException("模型回复被截断（思考占满了 max_tokens）："
                            + "请换 Qwen3-VL-Instruct 这类非思考视觉模型");
                }
                return null;
            }
            if ("length".equals(finish)) {
                throw new IOException("模型回复被截断（max_tokens 不够）：请换非思考视觉模型或再试");
            }
            return content;
        } catch (Exception e) {
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("模型返回格式不对");
        }
    }

    private static String textOf(Object content) {
        if (content instanceof String) return (String) content;
        if (content instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            JSONArray arr = (JSONArray) content;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject part = arr.optJSONObject(i);
                if (part != null) sb.append(part.optString("text", ""));
            }
            return sb.toString();
        }
        return null;
    }

    private static JSONObject extractJson(String text) throws IOException {
        if (text == null) throw new IOException("模型返回为空");
        int a = text.indexOf('{');
        int b = text.lastIndexOf('}');
        if (a < 0 || b <= a) throw new IOException("模型没有按 JSON 返回，请重试");
        try {
            return new JSONObject(text.substring(a, b + 1));
        } catch (Exception e) {
            throw new IOException("模型返回的 JSON 解析失败，请重试");
        }
    }

    private static float[] bbox(JSONObject o, int imgW, int imgH) {
        if (o == null) return null;
        double x = pick3(o, "x", "left", "x1");
        double y = pick3(o, "y", "top", "y1");
        double w = pick(o, "w", "width");
        double h = pick(o, "h", "height");
        double x2 = pick(o, "x2", "right");
        double y2 = pick(o, "y2", "bottom");
        if (Double.isNaN(x) || Double.isNaN(y)) return null;
        if (Double.isNaN(w) && !Double.isNaN(x2)) w = x2 - x;
        if (Double.isNaN(h) && !Double.isNaN(y2)) h = y2 - y;
        if (Double.isNaN(w) || Double.isNaN(h)) return null;

        // 有的模型会直接返回像素坐标；明显超过 1 就按图片尺寸归一化
        boolean pixels = Math.abs(x) > 1.01 || Math.abs(y) > 1.01
                || Math.abs(w) > 1.01 || Math.abs(h) > 1.01
                || Math.abs(x2) > 1.01 || Math.abs(y2) > 1.01;
        if (pixels && imgW > 0 && imgH > 0) {
            x /= imgW;
            y /= imgH;
            w /= imgW;
            h /= imgH;
        }
        return new float[]{(float) x, (float) y, (float) w, (float) h};
    }

    private static double pick(JSONObject o, String a, String b) {
        double v = o.optDouble(a, Double.NaN);
        if (Double.isNaN(v)) v = o.optDouble(b, Double.NaN);
        return v;
    }

    private static double pick3(JSONObject o, String a, String b, String c) {
        double v = pick(o, a, b);
        if (Double.isNaN(v)) v = o.optDouble(c, Double.NaN);
        return v;
    }

    private static String readLimited(InputStream in, int max) throws IOException {
        try (InputStream is = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > max) throw new IOException("模型返回内容过大");
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        }
    }
}
