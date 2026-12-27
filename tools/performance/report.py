#!/usr/bin/env python3
"""Validate paired runs and create a shareable, standalone report."""
import argparse
import csv
import hashlib
import json
import math
import statistics
from collections import defaultdict
from html import escape
from pathlib import Path

HERE = Path(__file__).resolve().parent
FIELDS = ("wall_ns", "cpu_ns", "allocated_bytes")
GROUPS = {
    "engine": ("会话", "前台收包与列表更新", "行历史消息", "从收到 JSON 到生成会话状态和列表投影，包含前后状态比较。"),
    "background": ("会话", "后台收包与返回前台", "行历史消息", "后台照常应用事件，计入回到前台时生成最终可见列表的开销。"),
    "thinking": ("会话", "连续思考通知", "行历史消息", "检查重复通知能更新活动时间，保留正确的当前进度。"),
    "assistant": ("消息", "追加助手回复", "行历史消息", "追加不同的文本段，生成不可变消息快照并与上一帧比较。"),
    "command": ("消息", "追加终端输出", "行历史消息", "追加命令输出，比较前后快照。"),
    "mixed": ("消息", "含命令折叠的列表更新", "行历史消息", "每 8 行包含 4 条命令。计入消息快照、比较和命令分组，未创建 Android 视图。"),
    "images": ("消息", "合并相邻图片", "条图片记录", "一次合并同一轮中相邻的图片记录，不解码像素。"),
    "rename": ("会话", "修改会话标题", "个会话", "保留原有置顶顺序和时间排序，仅测历史列表的本地变更。"),
    "startup_identity": ("启动与文件", "读取运行环境标识", "清单字节", "从相同 APK 提取本地文件再计时。旧版读取完整清单并算摘要，新版读取签名包中的 274 字节标识。未计入窗口创建、CLI 启动和首次安装解包。"),
    "directory": ("启动与文件", "目录排序", "个目录项", "中英文混合名称，包含文件夹及数字。排除存储读取时间。"),
    "usage_scan": ("统计与传输", "扫描历史用量", "轮任务", "每次完整扫描含 5,120 条无关事件的合成日志，不读历史索引，不计 SQLite 写入。"),
    "usage_format": ("统计与传输", "格式化用量与时长", "次格式化", "包括 Token 数字分组和毫秒转换。"),
    "bps_lines": ("统计与传输", "BPS 流式事件分行", "条 SSE 事件", "每个事件包含多行 UTF-8 文本与 CRLF。排除网络和后续模型推理。"),
}


def rows(path):
    with path.open(encoding="utf-8", newline="") as source:
        return list(csv.DictReader(source))


def summarize(path, runtime):
    results = defaultdict(lambda: defaultdict(list))
    signatures = {}
    following = defaultdict(lambda: defaultdict(list))
    seen = set()
    for row in rows(path):
        case = (row["scenario"], int(row["size"]))
        variant = row["variant"]
        sample = variant, int(row["run"]), int(row["pass"])
        ops = int(row["ops"])
        signature = row["digest"], ops
        if (case, sample) in seen or row["runtime"] != runtime or variant not in ("before", "after"):
            raise ValueError(f"invalid sample {sample}")
        seen.add((case, sample))
        if ops < 1 or case[0] not in GROUPS or signatures.setdefault(case, signature) != signature:
            raise ValueError(f"mismatched output {case}")
        results[case][variant].append(tuple(int(row[name]) / ops for name in FIELDS))
        following[case][int(row["run"]), variant].append(int(row["wall_ns"]) / ops)
    if not seen:
        raise ValueError("no samples")
    expected = {sample for _, sample in seen}
    if len(seen) != len(expected) * len(results):
        raise ValueError("a case is missing measurements")
    for variant, run, index in expected:
        if ("before", run, index) not in expected or ("after", run, index) not in expected:
            raise ValueError("unpaired variants")
    stats = {}
    for case, pair in results.items():
        for variant in ("before", "after"):
            for field, values in zip(FIELDS, zip(*pair[variant])):
                ordered = sorted(values)
                if min(ordered) < 0 or (field != "allocated_bytes" and not min(ordered)):
                    raise ValueError(f"unsupported counter {case}/{field}")
                stats[case, variant, field] = (statistics.median(ordered), ordered[math.ceil(len(ordered) * .95) - 1])
    ranges = {}
    for key, series in following.items():
        speed = [statistics.median(series[run, "before"]) / statistics.median(series[run, "after"])
                 for run in sorted(set(x[0] for x in series))]
        ranges[key] = (min(speed), max(speed))
    return signatures, stats, len(expected) // 2, ranges


def amount(value, metric):
    if metric == 2:
        if value < 1024:
            return f"{value:,.0f} B"
        if value < 1048576:
            return f"{value / 1024:,.2f} KiB"
        return f"{value / 1048576:,.2f} MiB"
    if value < 1000:
        return f"{value:.0f} ns"
    if value < 1_000_000:
        return f"{value / 1000:,.2f} µs"
    return f"{value / 1_000_000:,.2f} ms"


def ratio(before, after, metric=0):
    if metric == 2:
        if not before:
            return "—"
        change = (after / before - 1) * 100
        return f"{change:+.2f}%" if change < -99.9 else f"{change:+.1f}%"
    return f"{before / after:.2f}×" if after else "—"


def read(folder):
    sig, art, samples, ranges = summarize(folder / "art.csv", "art")
    other, jvm, count, _ = summarize(folder / "jvm.csv", "jvm")
    if samples != count or set(sig) != set(other):
        raise ValueError("different sets of workloads")
    tests = {}
    for case in sorted(sig, key=lambda pair: (list(GROUPS).index(pair[0]), pair[1])):
        if sig[case][1] != other[case][1]:
            raise ValueError("inconsistent batch sizes")
        group, name, unit, desc = GROUPS[case[0]]
        load = f"{case[1]:,} {unit}" if case[0] != "startup_identity" else f"{case[1] / 1048576:.2f} MiB 清单"
        low, high = ranges[case]
        tests[case] = dict(group=group, name=name, load=load, desc=desc, ops=sig[case][1],
                           spread=f"{low:.2f}× – {high:.2f}×",
                           metrics=[tuple(source[case, variant, field] for variant in ("before", "after"))
                                    for source, field in zip((art, art, jvm), FIELDS)])
    idle = {r["variant"]: r for r in rows(folder / "idle.csv")}
    seconds = sum(int(row["elapsed_ms"]) for row in idle.values()) / 2000
    return tests, samples, [int(idle[v]["maintenance_callbacks"]) for v in ("before", "after")], seconds


def method(folder, samples):
    meta = folder / "verification.json"
    if not meta.exists():
        return f"本次复测每版每项记录了 {samples} 批。运行参数请以实际执行命令为准。"
    info = json.loads(meta.read_text(encoding="utf-8"))
    for key in ("art.csv", "jvm.csv", "idle.csv"):
        if info["sha256"][key] != hashlib.sha256((folder / key).read_bytes()).hexdigest():
            raise ValueError("Archived sample file changed: " + key)
    m, device = info["measurement"], info["device"]
    if m["runs"] * m["samples"] != samples:
        raise ValueError("Incorrect sample count in verification record")
    return (f'{device["platform"]}，{device["soc"]}，逻辑 CPU {device["cpu"]}。'
            f'每轮预热 {m["warmups"]} 批，记录 {m["samples"]} 批，{m["runs"]} 轮交替先后。'
            f'每版每项有 {samples} 个批次均值。')


def summary_csv(folder, tests):
    with (folder / "summary.csv").open("w", encoding="utf-8", newline="") as dest:
        out = csv.writer(dest)
        out.writerow(["scenario", "size", "batch_ops", "metric", "before_p50", "after_p50",
                      "before_p95", "after_p95", "before_div_after"])
        for (name, size), item in tests.items():
            for metric, ((b, bh), (a, ah)) in zip(("art_wall_ns", "art_cpu_ns", "jvm_allocated_bytes"), item["metrics"]):
                out.writerow([name, size, item["ops"], metric, *[round(x, 3) for x in (b, a, bh, ah)],
                              round(b / a, 4) if a else ""])


def markdown(folder, tests, samples, idle, seconds):
    lines = [
        "# Codex Native 1.0.0.52 性能对照", "",
        "基线为 1.0.0.51。下面比较同一部 ARM64 手机上的本地代码路径。每项都使用相同输入。同一运行时内，旧版与新版的结果摘要逐批一致。"
        "应用的整体启动时间、显示帧率和联网推理速度不在此次测量范围内。", "",
        "[打开离线交互报告](report.html) · [下载汇总 CSV](summary.csv)",
        "", "## 测量结果", "",
        "| 场景 | 负载 | 旧版耗时 | 新版耗时 | 加速比 | 各轮加速比范围 | 线程 CPU 用时变化 | JVM 分配量变化 |",
        "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for item in tests.values():
        ((b, _), (a, _)), ((bc, _), (ac, _)), ((bm, _), (am, _)) = item["metrics"]
        lines.append(f'| {item["name"]} | {item["load"]} | {amount(b, 0)} | {amount(a, 0)} | {ratio(b, a)} | {item["spread"]} '
                     f'| {(ac / bc - 1) * 100:+.1f}% | {ratio(bm, am, 2)} |')
    lines.extend([
        "", "## 功耗相关证据", "",
        f"在约 {seconds:.1f} 秒的独立空闲对照中，聊天维护回调从 {idle[0]} 次变为 {idle[1]} 次。"
        "等待 RPC、审批、停止、网络恢复和手机操控的状态仍有各自的处理逻辑。"
        "CPU 时间、分配量和定时工作量可以解释本地负载变化。未通过外部电表或整机放电对照测量瓦数、毫安时或续航。",
        "", "## 方法与限制", "",
        "- " + method(folder, samples),
        "- 同一运行时内部比较版本。两种运行时的图片记录哈希与语言排序结果可能不同，未跨运行时比较摘要或计算加速比。",
        "- 表中耗时是 ART 每批用时除以操作次数后的中位数。加速比为旧版除以新版。CPU 用时采用同一 ART 线程的计数。"
        "JVM 分配量取同机 HotSpot 当前线程计数，排除 ART 分块计数的影响。",
        "- 加速比范围取每轮旧版中位数与新版中位数的比值，反映先后顺序与系统负载的影响。",
        "- 启动项只测运行环境身份文件的读取、校验和解析。列表更新不包含视图绘制。图库只合并图片记录。"
        "后台项包含最后一次前台同步。所有输入均为合成数据或 APK 自带清单。",
        "- 结果不能外推至整机冷启动、模型推理、联网时延、界面帧率、实时音视频性能或电池续航。",
        "", "## 1.0.0.52 发布包的独立验证记录", "",
        "项目 JVM 套件中，原版 2,405 项有 25 项失败，新版 2,432 项有 13 项失败。"
        "余下 13 项都在创建硬链接时被当前 Android UID 拒绝，均能在基线中复现。"
        "新版修复了空文件改动保留旧审批的问题，并更新了权限切换、会话恢复和测试宿主工具路径的旧用例。"
        "本地模拟服务与内置 Codex CLI 的 11 项流程、5 项打包工具检查均通过。"
        "已核验 Release 签名、包名、完整资源和 16 KiB 对齐。未在宿主手机上覆盖安装或验证首次安装。",
        "", "[复现命令和场景说明](../../../tools/performance/README.md) · [架构](../../architecture.md) · "
        "[汇总表](summary.csv) · [ART 数据](art.csv) · [JVM 数据](jvm.csv) · [空闲对照](idle.csv)", "",
    ])
    (folder / "README.md").write_text("\n".join(lines), encoding="utf-8")


def markup(item):
    metrics = []
    for metric, ((b, bh), (a, ah)) in enumerate(item["metrics"]):
        labels = (amount(b, metric), amount(a, metric))
        width = max(b, a, 1)
        grade = "gain" if a < b else "loss" if a > b else "even"
        metrics.append(f'''<div class="pair m{metric}">
        <span class="old">{labels[0]}</span><span class="new">{labels[1]}</span>
        <b class="{grade}">{ratio(b, a, metric)}</b>
        <div class="rails"><i style="width:{100*b/width:.3f}%"></i><i style="width:{100*a/width:.3f}%"></i></div>
        </div>''')
    stats = "".join(f'<div><span>{label}</span><strong>{amount(b[1], i)} → {amount(a[1], i)}</strong></div>'
                    for i, (label, (b, a)) in enumerate(zip(("ART 耗时 P95", "ART CPU P95", "JVM 分配 P95"), item["metrics"])))
    return f'''<details data-group="{escape(item["group"])}"><summary><div class="scenario">
    <strong>{escape(item["name"])}</strong><small>{escape(item["load"])}</small></div>{"".join(metrics)}</summary>
    <section class="detail"><p>{escape(item["desc"])} 每批 {item["ops"]} 次操作。</p>
    <div><span>各轮耗时加速比</span><strong>{item["spread"]}</strong></div>{stats}</section></details>'''


def html(folder, tests, samples, idle, seconds):
    doc = (HERE / "report-template.html").read_text(encoding="utf-8")
    cards = []
    for case, caption in ((("engine", 4000), "4,000 行前台会话处理"), (("mixed", 4000), "4,000 行混合列表更新"),
                          (("startup_identity", 1453870), "运行环境标识读取"), (("background", 4000), "4,000 行后台收包")):
        if case not in tests:
            continue
        ((b, _), (a, _)) = tests[case]["metrics"][0]
        cards.append(f'<article><span>{caption}</span><b>{ratio(b,a)}</b><small>{amount(b,0)} → {amount(a,0)}</small></article>')
    for key, value in {
        "CARDS": "".join(cards), "ROWS": "".join(markup(item) for item in tests.values()),
        "METHOD": escape(method(folder, samples)), "SECONDS": f"{seconds:.1f}", "CASES": len(tests), "IDLE_OLD": idle[0], "IDLE_NEW": idle[1],
    }.items():
        doc = doc.replace("[[" + key + "]]", str(value))
    (folder / "report.html").write_text(doc, encoding="utf-8")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("folder", type=Path)
    arg = cli.parse_args()
    entries, n, counts, elapsed = read(arg.folder)
    method(arg.folder, n)
    summary_csv(arg.folder, entries)
    markdown(arg.folder, entries, n, counts, elapsed)
    html(arg.folder, entries, n, counts, elapsed)
    print(f"Processed {len(entries)} cases, {n} batches per variant and runtime")
