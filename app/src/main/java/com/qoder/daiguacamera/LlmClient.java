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
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 40_000;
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
        String text = request(cfg, buildPrompt(hint, pointU, pointV), image, 520);
        JSONObject json = extractJson(text);
        JSONObject subject = json.optJSONObject("subject");
        float[] s = bbox(subject, imageWidth, imageHeight);
        if (s == null) throw new IOException("模型没找到主体，点一下要拍的人或物再试");
        JSONObject target = json.optJSONObject("target");
        float[] t = bbox(target, imageWidth, imageHeight);
        String label = subject == null ? null : subject.optString("label", null);
        if (label == null || label.trim().isEmpty()) label = json.optString("label", hint);
        float zoom = (float) json.optDouble("zoom", 1.0);
        String advice = json.optString("advice", json.optString("suggestion", ""));
        AiGuide g = AiCompositionGuide.build(label, s, t, zoom, advice,
                curZoom, minZoom, maxZoom);
        if (!g.valid) throw new IOException("模型返回的主体位置不完整，请重试");
        return g;
    }

    /** 连接测试：只发一句话，确认地址、密钥、模型名和额度是否可用。 */
    public static String test(LlmConfig cfg) throws IOException {
        if (cfg == null || !cfg.ready()) throw new IOException("请先填完整接口、密钥和模型");
        String text = request(cfg, "这是一次连接测试，请只回复：OK", null, 12);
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
                + "只输出一个 JSON 对象，不要 Markdown、不要解释。格式：\n"
                + "{\"subject\":{\"label\":\"人\",\"x\":0.42,\"y\":0.30,\"w\":0.20,\"h\":0.45},"
                + "\"target\":{\"x\":0.30,\"y\":0.20,\"w\":0.26,\"h\":0.55},"
                + "\"zoom\":1.2,\"aligned\":false,\"advice\":\"主体偏右下，向左移动手机并稍微拉近\"}\n"
                + "所有数值用 0~1 的小数；没有把握时也要给出最接近的估计，不要留空。";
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

        JSONObject root = new JSONObject();
        try {
            root.put("model", cfg.model.trim());
            root.put("temperature", 0.2);
            root.put("max_tokens", maxTokens);
            JSONArray content = new JSONArray();
            content.put(new JSONObject().put("type", "text").put("text", prompt));
            if (imageDataUrl != null) {
                content.put(new JSONObject().put("type", "image_url")
                        .put("image_url", new JSONObject().put("url", imageDataUrl)));
            }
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
                throw new IOException(httpError(code, text));
            }

            String content = contentOf(text);
            if (content == null || content.trim().isEmpty()) {
                throw new IOException("模型没有返回内容（请确认模型支持图片输入）");
            }
            return content;
        } catch (java.net.SocketTimeoutException e) {
            throw new IOException("请求超时，检查网络或换一个接口");
        } catch (javax.net.ssl.SSLException e) {
            throw new IOException("HTTPS 连接失败，检查接口地址");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String httpError(int code, String body) {
        if (code == 401 || code == 403) return "鉴权失败，请检查 API Key";
        if (code == 404) return "接口地址不对（404）";
        if (code == 429) return "请求太频繁或额度不足（429）";
        if (code >= 500) return "模型服务出错（" + code + "）";
        String msg = "";
        try {
            JSONObject o = new JSONObject(body);
            JSONObject err = o.optJSONObject("error");
            if (err != null) msg = err.optString("message", "");
        } catch (Throwable ignored) {
        }
        if (msg.isEmpty()) msg = body == null ? "" : body.trim();
        if (msg.length() > 120) msg = msg.substring(0, 120);
        return "HTTP " + code + (msg.isEmpty() ? "" : "：" + msg);
    }

    private static String contentOf(String text) throws IOException {
        try {
            JSONObject root = new JSONObject(text);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return null;
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg == null) return null;
            Object content = msg.opt("content");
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
        } catch (Exception e) {
            throw new IOException("模型返回格式不对");
        }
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
