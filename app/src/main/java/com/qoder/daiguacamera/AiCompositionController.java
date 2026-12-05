package com.qoder.daiguacamera;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AI 构图引导的节拍器：
 * 每 4~7 秒抓一帧取景画面、压成 JPEG 发给大模型，把返回的主体框换算成
 * 「手机往哪边动 / 自动变焦到多少 / 是否已经到位」。
 *
 * 网络和 JPEG 都在后台线程，UI 回调都切回主线程。
 */
public class AiCompositionController {
    public interface Host {
        boolean aiActive();

        boolean aiReady();

        LlmConfig aiConfig();

        /** 用户点选的主角的坐标（画面归一化、左上原点）；没选返回 -1。 */
        float aiSubjectU();

        float aiSubjectV();

        String aiSubjectHint();

        float aiZoom();

        float aiMinZoom();

        float aiMaxZoom();

        void aiApplyZoom(float z);

        void aiShowAnalyzing(boolean on);

        void aiShowGuide(AiGuide g);

        void aiShowStatus(String message, boolean error);

        void aiAligned(AiGuide g);

        void aiRequestFrame(FrameCallback cb);
    }

    public interface FrameCallback {
        void onFrame(int[] argb, int width, int height);

        void onFailed();
    }

    public interface TestCallback {
        void onResult(String reply, String error);
    }

    private static final long INTERVAL_NORMAL_MS = 5_000;
    private static final long INTERVAL_ALIGNED_MS = 7_000;
    private static final long INTERVAL_ERROR_MS = 12_000;
    private static final long INTERVAL_NOT_READY_MS = 1_500;
    private static final long REQUEST_TIMEOUT_MS = 75_000;

    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Runnable tick = this::onTick;

    private boolean running;
    private boolean busy;
    private int generation;
    private boolean lastAligned;

    public AiCompositionController(Host host) {
        this.host = host;
    }

    public void start() {
        running = true;
        busy = false;
        lastAligned = false;
        generation++;   // 让上一轮还在路上的响应作废
        schedule(250);
    }

    public void stop() {
        running = false;
        busy = false;
        generation++;
        main.removeCallbacks(tick);
        lastAligned = false;
        try {
            host.aiShowAnalyzing(false);
        } catch (Throwable ignored) {
        }
    }

    /** 用户重新点选主角后，尽快分析一次（不等上一轮超时）。 */
    public void requestNow() {
        if (!running) start();
        generation++;
        busy = false;
        main.removeCallbacks(tick);
        main.postDelayed(tick, 180);
    }

    public void destroy() {
        stop();
        exec.shutdownNow();
    }

    /** 连通性测试：优先带一张真实画面，确认模型真的能看图；取不到画面时退回文字测试。 */
    public void testConfig(LlmConfig cfg, TestCallback cb) {
        final LlmConfig copy = cfg == null ? null : cfg.copy();
        if (copy == null) {
            main.post(() -> {
                if (cb != null) cb.onResult(null, "配置为空");
            });
            return;
        }
        if (busy) {
            runTextTest(copy, cb, "（AI 正在分析，仅验证了文字接口）");
            return;
        }
        host.aiRequestFrame(new FrameCallback() {
            @Override
            public void onFrame(int[] argb, int width, int height) {
                if (argb == null || width <= 0 || height <= 0) {
                    runTextTest(copy, cb, "（未取到画面，仅验证了文字接口）");
                    return;
                }
                final int[] frame = argb;
                final int fw = width, fh = height;
                exec.execute(() -> {
                    String reply = null, error = null;
                    try {
                        reply = LlmClient.test(copy, jpegOf(frame, fw, fh, null));
                    } catch (Throwable t) {
                        error = messageOf(t);
                    }
                    final String r = reply, e = error;
                    main.post(() -> {
                        if (cb != null) cb.onResult(r, e);
                    });
                });
            }

            @Override
            public void onFailed() {
                runTextTest(copy, cb, "（未取到画面，仅验证了文字接口）");
            }
        });
    }

    private void runTextTest(final LlmConfig cfg, final TestCallback cb, final String prefix) {
        exec.execute(() -> {
            String reply = null, error = null;
            try {
                reply = prefix + LlmClient.test(cfg);
            } catch (Throwable t) {
                error = messageOf(t);
            }
            final String r = reply, e = error;
            main.post(() -> {
                if (cb != null) cb.onResult(r, e);
            });
        });
    }

    private void schedule(long delayMs) {
        main.removeCallbacks(tick);
        if (running) main.postDelayed(tick, delayMs);
    }

    private void onTick() {
        if (!running) return;
        if (!host.aiActive()) {
            schedule(INTERVAL_NOT_READY_MS);
            return;
        }
        if (!host.aiReady()) {
            host.aiShowAnalyzing(false);
            schedule(INTERVAL_NOT_READY_MS);
            return;
        }
        if (busy) {
            schedule(700);
            return;
        }
        LlmConfig cfg = host.aiConfig();
        if (cfg == null || !cfg.ready()) {
            host.aiShowStatus("先在大模型设置里填好接口、密钥和模型", true);
            schedule(INTERVAL_ERROR_MS);
            return;
        }

        final int gen = ++generation;
        busy = true;
        host.aiShowAnalyzing(true);
        showProgress(gen);

        host.aiRequestFrame(new FrameCallback() {
            @Override
            public void onFrame(int[] argb, int width, int height) {
                if (gen != generation || !running) return;
                if (argb == null || width <= 0 || height <= 0) {
                    main.post(() -> fail(gen, "取景画面为空", INTERVAL_NOT_READY_MS));
                    return;
                }
                final LlmConfig use = cfg.copy();
                exec.execute(() -> analyze(gen, use, argb, width, height));
            }

            @Override
            public void onFailed() {
                main.post(() -> fail(gen, "取景画面还没准备好，稍后重试", INTERVAL_NOT_READY_MS));
            }
        });

        main.postDelayed(() -> {
            if (gen == generation && busy) fail(gen, "分析超时", INTERVAL_ERROR_MS);
        }, REQUEST_TIMEOUT_MS);
    }

    /** 分析期间每秒刷新一次进度，避免长时间只有一句“正在分析”。 */
    private void showProgress(final int gen) {
        final long start = SystemClock.elapsedRealtime();
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!running || gen != generation || !busy) return;
                long sec = (SystemClock.elapsedRealtime() - start) / 1000;
                String msg;
                if (sec < 3) msg = "AI 正在分析…";
                else msg = "AI 分析中… " + sec + " 秒";
                if (sec >= 15) msg += "（仍在等待，可点画面重试）";
                host.aiShowStatus(msg, false);
                main.postDelayed(this, 1000);
            }
        });
    }

    private void analyze(int gen, LlmConfig cfg, int[] argb, int w, int h) {
        try {
            int[] dims = new int[2];
            byte[] jpeg = jpegOf(argb, w, h, dims);
            AiGuide g = LlmClient.analyze(cfg, jpeg, host.aiSubjectHint(),
                    host.aiSubjectU(), host.aiSubjectV(),
                    host.aiZoom(), host.aiMinZoom(), host.aiMaxZoom(),
                    dims[0], dims[1]);
            main.post(() -> {
                if (gen != generation || !running) return;
                busy = false;
                host.aiShowAnalyzing(false);
                host.aiShowStatus(null, false);
                host.aiShowGuide(g);
                if (g.zooming) host.aiApplyZoom(g.autoZoom);
                if (g.aligned) {
                    if (!lastAligned) host.aiAligned(g);
                    lastAligned = true;
                } else {
                    lastAligned = false;
                }
                schedule(g.aligned ? INTERVAL_ALIGNED_MS : INTERVAL_NORMAL_MS);
            });
        } catch (Throwable t) {
            main.post(() -> fail(gen, messageOf(t), INTERVAL_ERROR_MS));
        }
    }

    private void fail(int gen, String message, long nextDelay) {
        if (gen != generation || !running) return;
        busy = false;
        lastAligned = false;
        host.aiShowAnalyzing(false);
        host.aiShowStatus("分析失败：" + message, true);
        schedule(nextDelay);
    }

    private byte[] jpegOf(int[] argb, int w, int h, int[] dims) {
        Bitmap full = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888);
        int longSide = Math.max(w, h);
        int tw = w, th = h;
        if (longSide > 512) {
            float s = 512f / longSide;
            tw = Math.max(1, Math.round(w * s));
            th = Math.max(1, Math.round(h * s));
        }
        if (dims != null && dims.length >= 2) {
            dims[0] = tw;
            dims[1] = th;
        }
        Bitmap small = tw == w && th == h ? full : Bitmap.createScaledBitmap(full, tw, th, true);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 72, out);
            return out.toByteArray();
        } finally {
            if (small != full) small.recycle();
            full.recycle();
        }
    }

    private String messageOf(Throwable t) {
        String m = t == null ? null : t.getMessage();
        if (m == null || m.trim().isEmpty()) m = "网络或接口异常";
        m = m.replace('\n', ' ').trim();
        return m.length() > 90 ? m.substring(0, 90) : m;
    }
}
