# 呆瓜相机 · 项目上下文

> 这份文档是项目交接/上下文快照，记录当前状态、设计决策、构建发布流程和待办。
> 最近更新：2026-12-05（对应 v1.36，versionCode 37）。

---

## 1. 项目概况

- 仓库：<https://github.com/haoliying/daigua-camera>（公开）
- 包名：`com.qoder.daiguacamera`
- 最低系统：Android 7.0（API 24），targetSdk 34
- 构建方式：**免 Gradle**，直接用 Android SDK 的 aapt2 / javac / d8 / zipalign / apksigner
- 签名：仓库内 `debug.keystore`（debug 签名，仅供安装测试，不能上架）。注意：`*.keystore` 在 `.gitignore` 里，密钥不进仓库；换环境构建会生成新密钥，签名会变，需先卸载旧版
- 语言：Java + OpenGL ES 2.0（Camera2 预览/录像实时滤镜）

## 2. 技术架构

| 文件 | 职责 |
| --- | --- |
| `MainActivity.java` | 全部界面（代码构建，无 XML 布局）、模式/场景/风格状态、拍照与录像流程、相册与调色入口 |
| `CameraController.java` | Camera2 封装：预览会话、JPEG 拍照、手动参数、变焦、对焦、人脸、闪光灯、自动场景 |
| `CartoonRenderer.java` | EGL + GLES 渲染：相机纹理 → 风格着色器 → 预览/编码器 Surface，另含构图分析帧、小精灵、预览帧抓取 |
| `SpriteShaders.java` / `SpriteSystem.java` | 小精灵（可互动的卡通景物）着色器与粒子系统 |
| `CompositionAdvisor.java` / `CompositionOverlay.java` | 构图助手：网格、主体/人脸框、地平线、构图建议、逆光动作；叠加层按取景区域绘制 |
| `LlmConfig.java` | 大模型配置持久化：baseUrl / apiKey / model 存于 SharedPreferences `"llm"`，默认 `https://api.openai.com/v1` + `gpt-4o-mini`；`endpoint()` 自动补 `/chat/completions` |
| `LlmClient.java` | OpenAI 兼容 Chat Completions 视觉调用（HttpURLConnection，无第三方 SDK）：仅 https、10s 连接 / 40s 读、1MB 响应上限、data URL 传图；严格 JSON 解析；`test()` 最小连通性自检；错误映射不泄露密钥 |
| `AiCompositionGuide.java` | 纯逻辑构图计算：主体/目标归一化坐标、三分法兜底目标、头留白、位移方向（±1）、相位化自动变焦（0.85–1.20 步进）、对齐/变焦容差与中文状态串 |
| `AiCompositionController.java` | AI 分析循环（Handler + ExecutorService）：5s / 就位 7s / 错误 12s 间隔，ARGB→Bitmap→512px JPEG q72，调 `LlmClient`，代际计数丢弃过期结果，回调主线程 |
| `AiGuideOverlay.java` | AI 构图叠加层：主角框（珊瑚）/理想位置框（虚线青、就位转绿实线）、边缘方向箭头、底部指示条与建议、就位绿条、状态 chip、选点十字 |
| `ScenePreset.java` / `SceneStore.java` | 傻瓜模式 40 个内置场景 + 用户自定义场景的持久化 |
| `StylePreset.java` | 卡通风格参数表 |
| `CameraFilter.java` / `FilterAdvisor.java` | 相机滤镜 9 组参数（预览/录像 GLSL 与照片 CPU 共用）及基于画面统计的自动推荐 |
| `CaptureParams.java` / `MediaAdjust.java` / `NegativeParams.java` / `AdjustPreset.java` / `AdjustStore.java` | 拍摄参数、调色参数、底片参数及其持久化 |
| `GalleryProcessor.java` | 相册侧图片/视频处理：卡通化、调色、底片转正、EXIF 方向、软件变焦裁切、保存到系统相册 |
| `ZoomDial.java` | 圆形焦距控制盘（0.1×–100×，点刻度跳转） |

关键渲染细节：

- 预览流优先选 **4:3**（接近 1440×1080），和拍照尺寸一致，保证取景=成片。
- 取景画面按相机实际画幅等比缩放后放进窗口中间，四周留黑边（`CartoonRenderer.setContentRect` + `glViewport` + 全屏 `glClear`），**不裁切画面**。
- 触摸、对焦圈、构图叠加、小精灵都按同一块 `previewL/T/R/B` 区域换算；点在黑边上不触发对焦。
- 构图分析帧和分析用的相机画面保持同一视野（含软件变焦裁切），人脸框/对焦点坐标一致。
- 分析帧由 `CartoonRenderer` 的队列统一发放：构图助手、AI 构图、测试探测、滤镜推荐可同时请求，各自拿到同一帧，不再互相覆盖回调。
- 滤镜分两条通道：预览/录像在 `FS_PLAIN_OES` 与 `FS_FINAL` 里用 `uF*` uniform 调色；照片在 `GalleryProcessor` 渲染后由 `MediaAdjust.apply` 做同样的 CPU 调色。
- AI 构图收敛：`AiCompositionController` 在一次会话内锁定首个目标框（`targetLock`），后续用 `AiCompositionGuide.refine()` 按同一目标计算；容差随轮次放大，`MAX_ADJUST_ROUNDS=5` 后强制到位；到位后 `alignedLatch` 保持，连续两次明显偏离才恢复引导；前置镜像通过 `Host.aiMirrored()` 反转左右。

## 3. 当前版本状态（v1.37）

- 版本：`versionName 1.37` / `versionCode 38`
- 内置场景：**40 个**（含「日常」「自动场景」两个固定预设）；参数已按手机主摄（约 f/1.8）重校，兼容华为常见机型，LEGACY 机型自动降级为 AE+EV
- **新增 AI 能力**：`LlmConfig` + `LlmClient` + `AiCompositionGuide` + `AiCompositionController` + `AiGuideOverlay`，MainActivity 集成 AI 按钮、选点、开关、配置对话框；新增 `INTERNET` 权限
- **签名**：仓库内 `debug.keystore`（口令 `android`，仅调试用途）用于保持后续版本可覆盖升级
- APK SHA-256：`9458573a420b8f3c4fdf6c2439b25ba90724975192fc36d017615167cebf8ed2`
- 手册 PDF SHA-256：`9df7e3d5fbac1cd86d1bb24e30fd391f3c0cd94a7cfa1bdb37c6b7467206ae37`

## 4. 近期版本演进

- **v1.37** 修复 AI 构图“总是让调整、停不下来”：锁定目标框、轮次上限 5 轮后强制到位、到位后保持（连续两次偏出才重开）、前置镜像方向修正、变焦限位宽容；提示词要求 target 稳定。
- **v1.36** 新增相机滤镜：9 种手动滤镜（预览/录像/照片同参数），拍照时每 3.5 秒本地统计画面并推荐滤镜；分析帧改队列发放；`GalleryProcessor` 支持拍照与录像后处理套用滤镜。
- **v1.21** 构图助手（P1 网格/主体/人脸/地平线、P2 建议与逆光动作、P3 对称/引导线）
- **v1.22** 傻瓜模式新增 树叶、树（35 个场景）
- **v1.23** 拍照“所见即所得”：成片按取景框比例裁切；相册预览支持全屏查看
- **v1.24** 改为**不裁切**：取景框完整显示相机画面（四周留黑边），预览流切到 4:3，成片不再按预览比例裁切，录像画幅跟随取景框；叠加层/对焦/小精灵随取景区域对齐
- **v1.25** 傻瓜模式新增 清晨 / 中午 / 傍晚（38 个场景）
- **v1.26** 修复“上次停在傻瓜模式，重启 App 取景黑屏”：
  - 预览先用全自动参数起画面，收到第一帧再套用场景参数
  - 场景参数被机型拒收时退回全自动请求（以前这条路径只关旧请求、不恢复画面）
  - 手动曝光/白平衡逐项兜底，避免拼出「AE 自动 + 手动 ISO」这类整条被拒的请求
  - 预览看门狗：3.5 秒无画面先全自动重试，再不行重建预览会话
  - 手动曝光预览补 `SENSOR_FRAME_DURATION`
- **v1.27** 重新校准 38 个场景曝光（按手机 f/1.8 EV 对齐），需要慢门/高速快门的场景才手动曝光，其余改为自动曝光 + EV；新增 LEGACY 机型降级与 AWB OFF 能力检测
- **v1.28** 新增 环形山·夜 / 环形山·晨 两个月面场景（40 个场景）
- **v1.35** 测试连接不再依赖相机：`TestSession` 发送内置 96×96 JPEG（`testJpeg()`），并行探测取景画面并在结果里注明；`testRunning` 防并发；分析帧走队列，多个消费者不再互相覆盖。
- **v1.34** 让 AI 测试与分析失败可见：
  - 删除 `looksTextOnly` 名字猜测与 `forceVision`（误伤 Kimi-K2.6 / GLM-4.1V 等视觉模型），是否支持图片交给接口返回判断
  - `AiCompositionController.TestSession`：取帧 3 秒超时、总超时 30 秒、独立线程，永远回调；`TestCallback.onProgress` 提示阶段
  - 测试结果窗口含接口 / 模型 / 原始返回，可复制；分析失败额外 Toast
  - `LlmClient`：HTTP 错误附原始返回，403 区分余额不足，识别 `finish_reason=length` 与 `reasoning_content`，图片放在文字前
  - 分析取帧 4 秒超时、总超时 50 秒；`READ_TIMEOUT_MS` 45 秒
  - 等待文案不再说“网络慢”；连接超时 8s，区分连接超时与回复超时；失败保留上一次构图框
- **v1.32** 提升 AI 分析反馈与可关闭性：
  - 分析期间 `showProgress` 每秒刷新「AI 分析中… N 秒」，≥15 秒追加「网络慢，可点画面重试」；成功即清空
  - 图片请求加 `detail: low`，`max_tokens` 降至 360，降低时延与费用
  - AI 设置窗开关移到最上面；关闭时**跳过配置校验**，避免填错导致关不掉；顶部 AI 改为点击开关、长按设置
- **v1.31** 修复「选定主角后提示分析失败」：
  - `AiCompositionGuide.sanitize` 不再拒绝 <2% 的小框，按中心补到 2%；超大比值夹到 8 倍继续引导拉近（之前 >8 会被当成 1 直接“已合适”）
  - `LlmClient.parseGuide`：模型回复不合格/没有主体时，用点选坐标生成本地兜底引导（`localGuide`），不再整次失败
  - `request()` 对 400 自动降级参数（max_tokens → max_completion_tokens → 不带 token 限制；去掉 temperature）
  - 连接 15s / 读取 60s / 总超时 75s；错误按 UnknownHost、Connect、Timeout、SSL、HTTP code 分别给出中文原因
- **v1.30** 修复 AI 构图开关不持久 + 上手引导：
  - 默认拍摄方式是录像，录像下启用会被 `setAiOn` 拒绝，提示又被「已保存」覆盖 → 开关从未写入；现在启用时自动切到拍照（录制中明确拒绝），`ai_on` 用 `commit()` 同步写，配置不完整时不再清除开关
  - 开启后取景框底部常驻「轻点画面选定主角」，第一次开启弹三步教程；未选主角不分析，点选后立即重开一轮（`requestNow` 会作废旧代际请求）
- **v1.29** 新增 AI 能力：
  - 大模型配置（兼容 OpenAI Chat Completions 的 baseUrl / apiKey / model，仅 https，Key 存本机私有空间，含「测试连接」）
  - AI 构图引导（拍照）：轻点选定主角 → 大模型分析 → 箭头指引手机移动 + 相位化自动变焦 → 就位震动提醒；与本地构图助手互斥；失败不打断拍摄
  - 新增 `INTERNET` 权限；因密钥丢失，改用新调试签名，须卸载旧版安装

## 5. 构建流程

```bash
./build.sh          # aapt2 → javac --release 11 → d8 → 打包 → zipalign -p 4 → apksigner
```

依赖：`/opt/android-sdk`（build-tools 35.0.0、platforms/android-34）。

校验：

```bash
/opt/android-sdk/build-tools/35.0.0/aapt2 dump badging daigua-camera.apk | head -1
/opt/android-sdk/build-tools/35.0.0/zipalign -c -p 4 daigua-camera-vX.Y.apk
/opt/android-sdk/build-tools/35.0.0/apksigner verify daigua-camera-vX.Y.apk
```

## 6. 文档与 PDF

- 内置文档：`python3 docs/build_apk_docs.py`（pandoc）把 `USER_GUIDE.md` / `CHANGELOG.md` 生成到 `app/src/main/assets/docs/`，随 APK 打包。
- 手册 PDF：pandoc gfm → html + `/tmp/manual.css` + wkhtmltopdf A4（Noto Sans CJK SC）。

```bash
pandoc USER_GUIDE.md -f gfm -t html5 --standalone \
  --metadata title="呆瓜相机 vX.YY 使用手册" --css /tmp/manual.css -o /tmp/manual.html
wkhtmltopdf --enable-local-file-access --page-size A4 \
  --margin-top 16mm --margin-bottom 16mm --margin-left 14mm --margin-right 14mm \
  /tmp/manual.html daigua-camera-manual-vX.YY.pdf
```

## 7. 发布流程

1. 改 `app/src/main/AndroidManifest.xml` 的 `versionCode` / `versionName`，同步 `build.sh` 的 `--version-code` / `--version-name`。
2. 更新 `CHANGELOG.md`、`USER_GUIDE.md` 版本号与相关说明、`README.md` 当前版本。
3. `python3 docs/build_apk_docs.py` 重新生成内置文档。
4. `./build.sh`；复制成 `daigua-camera-vX.YY.apk`；生成 PDF。
5. 校验（badging / zipalign / apksigner / 内置文档 md5 与源码一致）。
6. 提交并推送到 `main`。
7. 用 GitHub API 创建 release 并上传 APK + PDF，再重新下载核对 SHA-256。

> 推送与 release 需要 GitHub token，不要把 token 写进仓库或文档；用完及时撤销。

## 8. 已知风险 / 限制

- **所有版本都没有真机或模拟器实测**，只做了编译与静态校验。涉及相机 HAL 的行为（手动曝光、场景模式、编码器尺寸、预览尺寸）存在机型差异风险。
- 预览流若不是 4:3（少数机型），取景框会按照片画幅裁掉一点预览边缘，保证与成片一致。
- 录像尺寸由照片画幅推导（如 960×1280），个别机型编码器可能不接受，需要真机确认。
- 手动参数（ISO/快门/白平衡增益/AF 距离）在部分机型上会被拒收，v1.26 起有逐项兜底 + 全自动回退。
- 软件变焦（超过设备变焦上限）通过裁切实现，倍数越高画面越软。
- **AI 构图相关**：
  - API Key 以明文存于应用私有 SharedPreferences（未加密；root 或备份可能读取），只在本机、仅 https 传输，不写日志；建议使用可撤销、限额的 Key。
  - 开启 AI 构图后每 5–7 秒上传一张压缩画面到用户配置的服务，按服务商计费，**会产生费用**；用户可随时关闭停止联网。
  - 构图判断质量取决于所配模型，主体框/目标框可能偏差；已用兜底目标与 bbox 归一化降低异常输出影响。
  - 送分析的画面是降采样后的低分辨率帧（约 512px JPEG），仅用于判断构图，不影响成片。
  - 未做真机验证：网络请求、后台线程、Overlay 绘制、与本地构图助手互斥等只做了编译与 JVM 逻辑测试。

## 9. 待办 / 未决问题

- **拍摄参数调节“没有数字显示”**：用户反馈后给了三种可能，等确认：
  1. 「专业参数」对话框里滑块上方文字整块看不见（疑似机型强制浅色对话框，白字白底）；
  2. 希望取景画面常驻参数读数（ISO / 快门 / EV / 白平衡 / 焦距）——目前取景画面确实没有；
  3. 其他位置（相册调色、底片参数）没有数字。
- 建议后续补充：真机回归清单（拍照/录像/傻瓜/专业/底片/相册调色/构图助手/AI 构图与网络异常）。

## 10. 目录速览

```
app/src/main/java/com/qoder/daiguacamera/   源码
app/src/main/res/                           主题与字符串
app/src/main/assets/docs/                   APK 内置的离线手册（生成物）
docs/build_apk_docs.py                      Markdown → HTML
build.sh                                    免 Gradle 构建脚本
USER_GUIDE.md / CHANGELOG.md / README.md    对外文档
debug.keystore                              debug 签名
```
