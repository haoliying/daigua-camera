package com.qoder.daiguacamera;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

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

        /** 测试过程中的阶段提示，方便确认卡在哪一步。 */
        default void onProgress(String message) {
        }
    }

    private static final long INTERVAL_NORMAL_MS = 5_000;
    private static final long INTERVAL_ALIGNED_MS = 7_000;
    private static final long INTERVAL_ERROR_MS = 12_000;
    private static final long INTERVAL_NOT_READY_MS = 1_500;
    private static final long FRAME_TIMEOUT_MS = 4_000;
    private static final long REQUEST_TIMEOUT_MS = 50_000;
    private static final long TEST_TIMEOUT_MS = 30_000;
    private static final long TEST_FRAME_TIMEOUT_MS = 3_000;

    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final ExecutorService testExec = Executors.newCachedThreadPool();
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
        testExec.shutdownNow();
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
        new TestSession(copy, cb).begin();
    }

    /**
     * 一次连接测试。三个阶段都有超时和提示：
     * 取画面（3 秒）→ 请求模型（30 秒总超时），失败时把接口和模型名一起带回去。
     */
    private final class TestSession {
        private final LlmConfig cfg;
        private final TestCallback cb;
        private final AtomicBoolean done = new AtomicBoolean(false);
        private final AtomicBoolean frameSettled = new AtomicBoolean(false);
        private final Runnable watchdog;

        TestSession(LlmConfig cfg, TestCallback cb) {
            this.cfg = cfg;
            this.cb = cb;
            this.watchdog = () -> fail("测试超时（" + (TEST_TIMEOUT_MS / 1000) + " 秒没有响应）\n"
                    + "接口：" + cfg.endpoint() + "\n模型：" + cfg.model + "\n"
                    + "可能是手机网络到该地址不通，或模型排队太久。");
        }

        void begin() {
            main.postDelayed(watchdog, TEST_TIMEOUT_MS);
            progress("正在取一张取景画面…");
            main.postDelayed(() -> {
                if (frameSettled.compareAndSet(false, true) && !done.get()) {
                    textTest("（没等到取景画面，只验证了文字接口）");
                }
            }, TEST_FRAME_TIMEOUT_MS);
            host.aiRequestFrame(new FrameCallback() {
                @Override
                public void onFrame(int[] argb, int width, int height) {
                    if (!frameSettled.compareAndSet(false, true) || done.get()) return;
                    if (argb == null || width <= 0 || height <= 0) {
                        textTest("（取到的画面为空，只验证了文字接口）");
                        return;
                    }
                    imageTest(argb, width, height);
                }

                @Override
                public void onFailed() {
                    if (frameSettled.compareAndSet(false, true) && !done.get()) {
                        textTest("（没取到画面，只验证了文字接口）");
                    }
                }
            });
        }

        private void imageTest(final int[] argb, final int w, final int h) {
            progress("画面已取到，正在请求模型（含图片）…");
            testExec.execute(() -> {
                try {
                    ok(LlmClient.test(cfg, jpegOf(argb, w, h, null)));
                } catch (Throwable t) {
                    fail(messageOf(t));
                }
            });
        }

        private void textTest(final String prefix) {
            progress("正在请求文字接口…");
            testExec.execute(() -> {
                try {
                    ok(prefix + LlmClient.test(cfg));
                } catch (Throwable t) {
                    fail(messageOf(t));
                }
            });
        }

        private void progress(String msg) {
            if (done.get() || cb == null) return;
            main.post(() -> {
                if (!done.get()) cb.onProgress(msg);
            });
        }

        private void ok(String reply) {
            if (!done.compareAndSet(false, true)) return;
            main.removeCallbacks(watchdog);
            if (cb != null) main.post(() -> cb.onResult(reply, null));
        }

        private void fail(String error) {
            if (!done.compareAndSet(false, true)) return;
            main.removeCallbacks(watchdog);
            if (cb != null) main.post(() -> cb.onResult(null, error));
        }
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

        final AtomicBoolean frameSettled = new AtomicBoolean(false);
        main.postDelayed(() -> {
            if (gen == generation && busy && frameSettled.compareAndSet(false, true)) {
                fail(gen, "取景画面还没准备好，稍后重试", INTERVAL_NOT_READY_MS);
            }
        }, FRAME_TIMEOUT_MS);

        host.aiRequestFrame(new FrameCallback() {
            @Override
            public void onFrame(int[] argb, int width, int height) {
                if (gen != generation || !running || !busy) return;
                if (!frameSettled.compareAndSet(false, true)) return;
                if (argb == null || width <= 0 || height <= 0) {
                    main.post(() -> fail(gen, "取景画面为空", INTERVAL_NOT_READY_MS));
                    return;
                }
                final LlmConfig use = cfg.copy();
                exec.execute(() -> analyze(gen, use, argb, width, height));
            }

            @Override
            public void onFailed() {
                if (!frameSettled.compareAndSet(false, true)) return;
                main.post(() -> fail(gen, "取景画面还没准备好，稍后重试", INTERVAL_NOT_READY_MS));
            }
        });

        main.postDelayed(() -> {
            if (gen == generation && busy) fail(gen, "分析超时（" + (REQUEST_TIMEOUT_MS / 1000) + " 秒）", INTERVAL_ERROR_MS);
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
