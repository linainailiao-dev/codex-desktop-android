# 在同一设备上复现性能对照

1.0.0.54 的 Skydive 命令分组、续笔与轨迹回放请看 [Skydive 实验说明](skydive/README.md)。

1.0.0.53 的长回复、文件查看、后台任务与 Kotlin 实验请看 [v53 独立说明](v53/README.md)。

## 1.0.0.51 至 1.0.0.52

这套工具独立编译两份源码。每批都创建新的输入，原版和新版读取相同的合成会话、模型响应、目录和日志。仅启动标识实验会读取 APK 中的两份公开运行环境元数据。测试不读取登录目录，不连接模型供应商。

## 准备

- 准备 1.0.0.51 和 1.0.0.52 两个源码目录。目录内应包含 `android/app/src/main/java`。本次随报告提供的复现实验包也包含编译基准所需的两份源码。
- 使用 JDK 21、Android 37 的 `android.jar` 和 Android Build Tools 36.0.0 的 `lib/d8.jar`。运行 JVM 对照时使用 `org.json:json:20260719`。
- 在 Android 上将 `TMPDIR` 指向应用可写的私有目录。`taskset` 选定同一个可用逻辑核。这里使用 CPU 3。如果指定核心不在本机允许的集合内，请统一修改两组命令。
- 运行时暂停其他构建和大文件操作，保持电源及温度条件接近。记录数据文件只允许新建，重复测量时请使用另一个输出目录。

## 执行

在本目录执行以下命令，提前把环境变量指向本机的基线目录、新版目录、新版 APK、Android SDK 和 JSON 库。

```sh
mkdir -p results
platform="$ANDROID_HOME/platforms/android-37.0/android.jar"
d8="$ANDROID_HOME/build-tools/36.0.0/lib/d8.jar"
python3 -B run.py --before "$BEFORE" --after "$AFTER" --apk "$APK" \
    --android-jar "$platform" --d8-jar "$d8" --runtime art \
    --dalvikvm ./art-termux.sh --cpu 3 --runs 4 --warmup 8 --samples 11 \
    --output results/art.csv
python3 -B run.py --before "$BEFORE" --after "$AFTER" --apk "$APK" \
    --android-jar "$platform" --json-jar "$JSON_JAR" --runtime jvm \
    --cpu 3 --runs 4 --warmup 8 --samples 11 --output results/jvm.csv
python3 -B idle.py --before "$BEFORE" --after "$AFTER" \
    --android-jar "$platform" --json-jar "$JSON_JAR" --millis 60500 >results/idle.csv
python3 -B report.py results
```

`art-termux.sh` 适用于当前嵌入式 Termux。它在进程缺少 ART 启动类路径时，读取系统提供的类路径描述文件，仅为本次测量补齐环境。其他设备可用自己的 `dalvikvm` 启动脚本。需要 JDK 线程分配计数的 JVM 实验也可单独在支持该指标的 HotSpot 环境运行。生成完整报告需要三份 CSV。

## 数据口径

`run.py` 调用相同的 `ChatWorkloads.java`。对于 1.0.0.51，从旧版实际源码提取 `MessageList.project`、`BpsStream.line`、运行环境清单解析和摘要计算，去除它们对 Android 窗口的依赖。其余变更仅适配 Java 包名及方法入口。新版直接调用拆分后的生产类。取样前构造测试输入，计时段执行实际更新和必要结果检查。每组都有结果摘要，前后不一致时停止。摘要是一致性检查，详细行为另由单元测试覆盖。

| 输入 | 计时内容 |
| --- | --- |
| `assistant`、`command` | 增量写入、消息快照和前后列表比较。每批 192 次追加 |
| `mixed` | 每 8 条历史行包含 4 条命令。追加助手回复、比较列表并重算或增量更新命令分组。每批 96 次 |
| `engine`、`background` | 真实 JSON 事件经会话分发、状态生成和比较。前台更新列表投影，后台计入返回前台的最后一次发布。每批 128 条，模拟间隔 50 毫秒 |
| `thinking` | 每批连续接收 256 条同一阶段的进度通知，校验最终标签 |
| `images` | 每批从尚未构建快照的连续图片记录生成一次图库，不解码图像文件 |
| `rename` | 每批修改 64 个会话标题并检查已发布快照和排序 |
| `directory` | 按系统语言排列目录项。只测排序，不测存储设备读写 |
| `usage_scan` | 强制扫描同一份 64 轮日志和 5,120 条无关事件，包含读取和解析，排除 SQLite 写入 |
| `usage_format` | 每批构造 1,000 条用量和时长文本 |
| `bps_lines` | 每批拆分 1,024 条带中英文、表情及 CRLF 的 SSE 事件，不含网络延迟 |
| `startup_identity` | 从 APK 预先提取相同清单和启动标识，计时段包含本地文件读取、解析和取出摘要。旧版还需重新计算清单摘要。排除解压 APK、创建窗口和 CLI 连接 |

每轮按旧版、新版或相反顺序执行，下一轮反向。`wall_ns` 和 `cpu_ns` 是整批纳秒数。每行分别除以 `ops`，再取中位数和第 95 百分位。后者描述批均值的高位波动，不代表逐帧 P95。Android 进程级分配计数存在分块粒度，小批次可能显示 0。报告中的分配量使用同一设备上 HotSpot 的当前线程计数。

`idle.py` 将旧版的周期调度原样放入独立测试进程，新版使用同一就绪状态的 `ChatWorkspace.nextDeadline` 与 `DeadlineAlarm`。两进程同时空闲，用执行器记录实际维护回调数。它不涉及系统待机、无线电、显示屏或电池电流。

## 验证应用

`:app:testDebugUnitTest` 运行工程 JVM 测试。Android 应用 UID 可能无法创建硬链接，涉及此操作的桌面安装兼容测试需要可创建硬链接的主机。`tools/termux/native-chat/probe.py` 使用内置 CLI、临时账号目录和本机模拟服务，覆盖真实的请求、批准、拒绝、中断和恢复流程。用户安装包走 `:app:assembleRelease`，签名后使用 `tools/termux/verify_apk.py --native-full --require-identity` 核验。

当前基准不包含屏幕绘制、触控、实时音视频、GPU 和联网推理。仍需在独立设备上按[真机验收](../../docs/native-chat.md#真机验收)对比首次安装、覆盖升级和交互体验。
