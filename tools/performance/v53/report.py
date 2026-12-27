"""Build local benchmark tables and an offline, phone-friendly interactive report."""
import argparse
import csv
import html
import json
import statistics as stats
from collections import defaultdict
from pathlib import Path

CASES = {
    "chat-short": ("会话", "短回复", "120 字符起点，96 次增量"),
    "chat-medium": ("会话", "接近预览上限", "19,992 字符起点，192 次增量"),
    "chat-long": ("会话", "长回复", "98,304 字符起点，192 次增量"),
    "command-closed": ("会话", "折叠终端", "12,288 字符起点，192 次增量"),
    "command-open": ("会话", "展开终端", "12,288 字符起点，192 次增量"),
    "events-1200": ("对照", "读取网络事件", "1,200 个合成事件，Java 代码未变化"),
    "hidden-turn": ("后台", "后台完成一轮", "64 条命令，321 个事件"),
    "md-plain": ("排版", "纯文字回复", "480 行中文、英文和表情"),
    "md-mixed": ("排版", "混合 Markdown", "480 行正文，含标题、代码和链接"),
    "file-plain": ("文件", "准备普通文档", "30,000 行，无定位"),
    "file-moved": ("文件", "定位移动的改动", "30,000 行，96 处重复代码"),
    "file-fragments": ("文件", "定位命令替换", "30,000 行，48 段唯一内容"),
    "syntax-java": ("高亮", "源码语法高亮", "6,000 行 Java，基于已创建的 Sora 文档"),
    "syntax-terminal": ("高亮", "终端语法高亮", "200 行 Java，生成着色范围"),
    "mark-32": ("范围", "短改动背景", "32 行，额外核对 40 个可见行"),
    "mark-12000": ("范围", "长改动背景", "12,000 行，额外核对 40 个可见行"),
    "mark-60000": ("范围", "大段改动背景", "60,000 行，额外核对 40 个可见行"),
}
METRICS = ("cpu_ns", "wall_ns", "allocated_bytes")
PAIRED = list(CASES)[:6]


def read(path):
    groups = defaultdict(dict)
    hashes = {}
    with path.open() as stream:
        for record in csv.DictReader(stream):
            case, v = record["case"], record["variant"]
            key = (case, v, int(record["round"]))
            sample = int(record["sample"])
            if sample in groups[key] or hashes.setdefault(case, record["checksum"]) != record["checksum"]:
                raise ValueError("Duplicate or inconsistent sample in " + case)
            groups[key][sample] = {m: int(record[m]) / int(record["repeat"]) for m in METRICS}
    return groups, hashes


def aggregate(path):
    groups, hashes = read(path / "art.csv")
    rounds = sorted({r for _, _, r in groups})
    results = []
    for name, (section, title, size) in CASES.items():
        result = dict(case=name, section=section, title=title, size=size, rounds=len(rounds))
        for metric in METRICS:
            def series(v):
                return [stats.median(s[metric] for s in groups[name, v, r].values()) for r in rounds]
            old, new = series("52"), series("53")
            result["old_" + metric], result["new_" + metric] = stats.median(old), stats.median(new)
            if metric == "cpu_ns":
                ratios = [a / b for a, b in zip(old, new)]
                result["min_speedup"], result["max_speedup"] = min(ratios), max(ratios)
                result["speedup"] = stats.median(old) / stats.median(new)
        results.append(result)
    paired, other_hashes = read(path / "paired.csv")
    kt = []
    for name in PAIRED:
        if hashes[name] != other_hashes[name]:
            raise ValueError("Paired output differs for " + name)
        pairs = []
        for r in (0, 1):
            java, kotlin = paired[name, "53", r], paired[name, "kt", r]
            if java.keys() != kotlin.keys() or len(java) != 30:
                raise ValueError("Missing adjacent samples for " + name)
            pairs.extend((java[i], kotlin[i]) for i in range(30))
        deltas = [100 * (k["cpu_ns"] / j["cpu_ns"] - 1) for j, k in pairs]
        q1, median, q3 = stats.quantiles(deltas, n=4, method="inclusive")
        point = dict(case=name, title=CASES[name][1], pairs=len(pairs),
                     q1=q1, median=median, q3=q3,
                     kt_faster=sum(value < 0 for value in deltas))
        for metric in METRICS:
            point["java_" + metric] = stats.median(j[metric] for j, _ in pairs)
            point["kotlin_" + metric] = stats.median(k[metric] for _, k in pairs)
        kt.append(point)
    return results, kt


def table(path, rows):
    with path.open("w") as out:
        writer = csv.DictWriter(out, fieldnames=rows[0].keys(), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def duration(n):
    if n < 1000:
        return f"{n:.0f} ns"
    if n < 1e6:
        return f"{n / 1000:.2f} µs"
    return f"{n / 1e6:.2f} ms"


def memory(n):
    if n <= 0:
        return "低于统计粒度"
    if n < 1024:
        return f"{n:.0f} B"
    return f"{n / 1024:.1f} KiB" if n < 1048576 else f"{n / 1048576:.2f} MiB"


def percent(n):
    return f"{n:+.2f}%"


def markdown(path, rows, kt):
    lines = [
        "# 1.0.0.53 同机性能与 Kotlin 对照",
        "",
        "[离线交互报告](report.html) · [应用对照数据](summary.csv) · [语言对照数据](kotlin.csv) · [复现实验](../../../tools/performance/v53/README.md)",
        "",
        "比较同一部 Android 手机上运行的本地代码。应用仍采用 Java 和 Kotlin 混合实现。局部 Kotlin 对照只替换增量文本和网络事件读取两个类。",
        "",
        "## 1.0.0.52 与 1.0.0.53",
        "",
        "表内为完成整项负载的测试线程 CPU 时间。每批用时先除以重复数，每轮取各批中位数，最终取各轮中位数。倍率来自旧版用时除以新版用时。",
        "",
        "| 场景 | 工作量 | 旧版 CPU | 新版 CPU | 倍率 | 旧版分配 | 新版分配 |",
        "| --- | --- | ---: | ---: | ---: | ---: | ---: |",
    ]
    for row in rows:
        lines.append("| " + " | ".join([row["title"], row["size"], duration(row["old_cpu_ns"]),
                     duration(row["new_cpu_ns"]), ('局部操作' if row["speedup"] > 1000 else f'{row["speedup"]:,.2f}×'),
                     memory(row["old_allocated_bytes"]), memory(row["new_allocated_bytes"])]) + " |")
    lines += [
        "",
        "在后台场景中，321 个事件触发的状态发布请求从 257 次降到 1 次。两版均完成 64 条命令，输出、累计 Token、完成状态和任务结束后的一次历史刷新一致。此计数仅代表请求发布的次数。",
        "",
        "最后三项只计算背景范围准备和 40 行位置判断，未计入布局、滚动或绘制。文件定位数据含创建 Sora 文档，未计入读取、解码和语法着色。Java 版读取网络事件的算法在两版中相同，可用作运行波动的参照。",
        "",
        "## Java 与 Kotlin 使用相同算法",
        "",
        "同一进程内交替先后顺序，每个场景 60 对。分别展示各版本的独立中位数，以及逐对计算 Kotlin 相对 Java 的 CPU 时间变化。两种统计的计算顺序不同。变化为负代表 Kotlin 用时较少。四分位范围表示中间一半样本的波动。",
        "",
        "| 场景 | Java CPU | Kotlin CPU | 配对变化 | 四分位范围 |",
        "| --- | ---: | ---: | ---: | ---: |",
    ]
    for x in kt:
        lines.append(f'| {x["title"]} | {duration(x["java_cpu_ns"])} | {duration(x["kotlin_cpu_ns"])} | '
                     f'{percent(x["median"])} | {percent(x["q1"])} 至 {percent(x["q3"])} |')
    lines += [
        "",
        "这两处实现没有表现出跨场景一致的语言优势。架构与重复工作对本轮结果影响更大。该实验没有比较 Compose、协程框架或其他语言的整套应用。",
        "",
        "## 测量范围",
        "",
        f'- 同一部 ARM64 手机，Android ART 单独运行，逻辑核 3，D8 release 模式。主对照使用 {rows[0]["rounds"]} 轮排列。正式记录前先预热。输入为合成数据。',
        "- 1,000 组 Markdown、184 组语法颜色、320 组文件定位和 100 组分片事件在三组实现中产生相同输出摘要。",
        "- 分配量来自 ART 的进程级累计计数器。分配块粒度会影响微小数值。分配量不等同于常驻内存。",
        "- 测量范围不含网络推理、触控、GPU、整机帧率或实际电池电量。不能把单项倍率或状态发布次数换算成整机提速和续航增幅。",
        "",
        "[主对照原始记录](art.csv) · [同进程配对记录](paired.csv)",
    ]
    (path / "README.md").write_text("\n".join(lines) + "\n")


def kpis(rows):
    item = {x['case']: x for x in rows}
    pairs = [
        (f'{item["chat-long"]["speedup"]:.1f}×', "长回复处理", "192 次增量与一次读全文"),
        (f'{item["file-fragments"]["speedup"]:.1f}×', "文件定位", "3 万行，48 段替换"),
        ("257 → 1", "后台状态发布请求", "64 条命令，321 个事件"),
    ]
    return "".join(f'<div class="kpi"><strong>{value}</strong><p>{title}</p><small>{text}</small></div>'
                   for value, title, text in pairs)


def languages(rows):
    maximum = max(max(abs(x["q1"]), abs(x["q3"])) for x in rows)
    axis = max(5, (int(maximum // 5) + 1) * 5)
    def coord(value):
        return (1 + value / axis) * 50
    blocks = []
    for x in rows:
        a, b, m = (coord(x[field]) for field in ("q1", "q3", "median"))
        blocks.append(f'''<article>
<div class="rowhead"><h3>{x["title"]}</h3><span class="delta">{percent(x["median"])}</span></div>
<div class="axis" aria-hidden="true"><span class="spread" style="left:{a:.2f}%;width:{b-a:.2f}%"></span>
<span class="dot" style="left:{m:.2f}%"></span></div>
<div class="foot"><span>−{axis}%</span><span>0</span><span>+{axis}%</span></div>
<div class="pair"><p>Java<b>{duration(x["java_cpu_ns"])}</b></p>
<p>Kotlin<b>{duration(x["kotlin_cpu_ns"])}</b></p></div>
<small>中间 50%　{percent(x["q1"])} 到 {percent(x["q3"])}</small>
</article>''')
    return "\n".join(blocks)


def bars(row, field):
    previous, current = row["old_" + field], row["new_" + field]
    is_bytes = field == "allocated_bytes"
    highest = max(previous, current, 1)
    fmt = memory if is_bytes else duration
    def line(label, n):
        width = n / highest * 100
        return (f'<div class="bar"><span>{label}</span><div class="track">'
                f'<div class="fill" style="width:{width:.5f}%"></div></div>'
                f'<span class="value">{fmt(n)}</span></div>')
    if row["case"] == "events-1200":
        tag = '<b class="quiet">相同代码</b>'
    elif min(previous, current) <= 0:
        tag = '<b class="quiet">小量分配</b>'
    elif row["section"] == "范围" and previous / current > 1000:
        tag = '<b class="quiet">仅准备数据</b>'
    elif is_bytes:
        tag = f'<b class="quiet">{100 * (current / previous - 1):+.1f}%</b>'
    else:
        tag = f'<b>{previous / current:.2f}×</b>'
    return f'''<article class="measurement">
<div class="rowhead"><h3>{row["title"]}</h3>{tag}</div>
<small>{row["size"]}</small>
<div class="bars">{line("旧版", previous)}{line("新版", current)}</div></article>'''


def metrics(rows):
    groups = {
        "会话": "回复与命令输出", "后台": "后台运行", "排版": "消息排版", "文件": "创建文档和定位",
        "高亮": "生成着色范围", "对照": "测量波动参照", "范围": "改动行背景准备",
    }
    details = {
        "cpu": "测试线程处理一次完整负载所用的 CPU 时间，倍率为旧版用时除以新版用时。",
        "wall": "从开始处理到完成的时间，包含线程调度、等待和垃圾回收等波动。",
        "memory": "每次处理的进程分配量估计，受 ART 分配块粒度影响。正数表示分配量上升。",
    }
    parts = []
    for css, field in zip(details, METRICS):
        parts.append(f'<div class="metric {css}"><p class="note">{details[css]}</p>')
        for key, title in groups.items():
            rendered = "".join(bars(r, field) for r in rows if r["section"] == key)
            if key == "范围":
                parts.append(f'<details><summary>{title} · 局部操作</summary><p class="note">'
                             '仅准备范围并判断 40 个可见行，不含布局、实际绘制或滚动。'
                             '极短的操作按批量计时后折算，单次纳秒数只用于了解量级。</p>' + rendered + '</details>')
            else:
                parts.append(f'<div class="group">{title}</div><div class="panel">{rendered}</div>')
        parts.append('</div>')
    return "\n".join(parts)


def report(path, rows, kt):
    template = Path(__file__).with_name("report-template.html").read_text()
    delta = max(abs(r["median"]) for r in kt)
    crosses = sum(r["q1"] <= 0 <= r["q3"] for r in kt)
    note = (f'六项配对中位数的最大差距为 {delta:.2f}%。有 {crosses} 项的中间 50% 样本跨过零点。'
            'Java 和 Kotlin 各自的耗时是独立中位数，百分比先按相邻两次求变化，再取中位数。')
    fields = dict(KPI=kpis(rows), LANG=languages(kt), INTERPRETATION=html.escape(note),
                  ROUNDS=str(rows[0]["rounds"]), METRICS=metrics(rows))
    for field, value in fields.items():
        template = template.replace("{{" + field + "}}", value)
    if "{{" in template:
        raise ValueError("unfilled report field")
    (path / "report.html").write_text(template)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=Path)
    options = parser.parse_args()
    path = options.directory
    rows, kt = aggregate(path)
    table(path / "summary.csv", rows)
    table(path / "kotlin.csv", kt)
    markdown(path, rows, kt)
    report(path, rows, kt)
