# Skydive 输入回放

使用 1.0.0.53 和 1.0.0.54 的生产命令接收器与 Kotlin 轨迹规划器。在独立 Android ART 环境下运行，不需要系统录屏、无障碍、Root 或模型账号。工具不与实际输入服务绑定。

## 运行

使用 JDK 21、Python 3、API 37、D8 36.0.0 和 Kotlin 2.2.10。环境变量 sdk、standard、compiler、d8 与 [上一轮的依赖说明](../v53/README.md) 相同。TMPDIR 必须指向可写的私有临时目录，PREFIX 指向内嵌 Termux。设置 OLD 和 CURRENT 分别指向两版源码根目录。在本目录运行以下命令。

    work="$(mktemp -d "$TMPDIR/skydive-XXXXXX")"
    python3 -B run.py --old "$OLD" --current "$CURRENT" --out "$work/skydive.csv"
    python3 -B report.py "$work/skydive.csv" "$work/report.html"

临时构建仅替换 SkydiveCommands 的四项导入。SystemClock、Looper、Handler 使用可控的逻辑时钟和主线程定时器，SkydiveDevice 由被动接收端替代。接收端调用对应版本的 SkydiveTouch.plan，记录计划中的手势和回执。生产线程池、命令拆分、聚合、队列处理及结果生成仍参与运行。回放不等待触摸时长，不使用真实网络，也不发出触摸、输入或打开应用的操作。

## 数据定义

- first_wait_ms 为首条命令到首次分组定时器到期的逻辑时间。0 表示没有额外的合并等待。实际调度、窗口复核和系统派发时间另计。
- planned_duration_ms 为回放中生成的全部手势时长之和。规划不模拟实际派发时对其他工作的阻塞，不能将该列与首段等待简单相加得到端到端延迟。
- planned_points 和 planned_paths 是交给系统前的控制点与轨迹数。Root 实际采样时会在点间插值，不能据此推算屏幕帧数。
- receipts 是按命令 ID 统计的回执数。失败或重复回执会中断测试。
- continuous 在 0～200 毫秒每 10 毫秒发送一个点，最后发送抬指命令。continued 在收到前一段回执之后再发送移动和抬指，用于检查跨包续笔。该案例只验证命令层能否向规划器提供下一段路径，真实手势连续性还受手机通道影响。

独立单元测试另外覆盖授权撤销、窗口快速切换、待发帧、折返、超限、多指坐标及调度延迟。详见 [本轮结果](../../../docs/performance/1.0.0.54/README.md)。
