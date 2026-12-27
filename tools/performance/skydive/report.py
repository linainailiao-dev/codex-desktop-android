"""Render one offline, script-free Chinese report from a completed Skydive replay."""
import argparse
import csv
from pathlib import Path

SCENARIOS = {
    "tap": "普通点按", "scroll-short": "滚动 20 像素", "scroll-long": "长距离滚动",
    "fling": "快速甩动", "long-press": "长按", "pinch": "双指缩放",
    **{f"line-{n}": f"直线 · {n} 点" for n in (2, 64, 256, 512, 1024)},
    "timed-512": "指定 180 ms · 512 点", "endpoints": "给定起点和终点", "anchor": "只发起笔位置",
    "continuous": "每 10 ms 发一个点", "continued": "等待回执后续笔",
}
VERSIONS = ("1.0.0.53", "1.0.0.54")


def load(path):
    data = {case: {} for case in SCENARIOS}
    with path.open() as stream:
        for row in csv.DictReader(stream):
            case = row.pop("scenario")
            version = row.pop("version")
            assert version in VERSIONS and version not in data[case]
            data[case][version] = {k: int(v) for k, v in row.items()}
    for case, entries in data.items():
        assert set(entries) == set(VERSIONS), case
        assert entries[VERSIONS[0]]["receipts"] == entries[VERSIONS[1]]["receipts"]
    return data


def render(data):
    def metric(case, key):
        return [data[case][v][key] for v in VERSIONS]

    def bar(case, key, label):
        before, after = metric(case, key)
        scale = max(before, after, 1)
        return f'''<article><h3>{label}</h3>
<div class="row"><span>旧版</span><div class="rail"><div style="width:{before/scale*100:.2f}%"></div></div><b>{before} ms</b></div>
<div class="row new"><span>新版</span><div class="rail"><div style="width:{after/scale*100:.2f}%"></div></div><b>{after} ms</b></div>
</article>'''

    def line(case):
        a, b = metric(case, "first_wait_ms")
        c, d = metric(case, "planned_duration_ms")
        e, f = metric(case, "receipts")
        assert e == f
        return f'<tr><th>{SCENARIOS[case]}</th><td>{a} → {b}</td><td>{c} → {d}</td><td>{e}</td></tr>'

    start = bar("line-512", "first_wait_ms", "完整拖动路径的合并等待")
    start += bar("continuous", "first_wait_ms", "连续收包到第一次提交")
    duration = bar("line-512", "planned_duration_ms", "360 像素直线，512 个采样点")
    duration += bar("timed-512", "planned_duration_ms", "同一条直线，指定 180 毫秒")
    duration += bar("scroll-short", "planned_duration_ms", "短距离滚动，20 像素")
    duration += bar("tap", "planned_duration_ms", "普通点按")
    rows = "\n".join(line(case) for case in SCENARIOS)
    return '''<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="color-scheme" content="light dark">
<title>Skydive · 1.0.0.54 操作回放</title>
<style>
:root{--bg:#f5f7f5;--tile:#fff;--ink:#172524;--text:#526461;--old:#98aaa8;--accent:#07775f;--line:#dde6e1;--rail:#eff2f0;--tip:#e0f3ed}
@media(prefers-color-scheme:dark){:root{--bg:#101716;--tile:#1b2624;--ink:#eff6f3;--text:#b3c5bf;--old:#7a938d;--accent:#74dbc0;--line:#364c45;--rail:#293a35;--tip:#183d32}}
*{box-sizing:border-box}body{margin:0;color:var(--ink);background:var(--bg);font:15px/1.68 system-ui,sans-serif;font-variant-numeric:tabular-nums}
main{max-width:850px;margin:auto;padding:24px clamp(14px,4vw,34px) calc(44px + env(safe-area-inset-bottom))}
header{display:flex;justify-content:space-between;align-items:center;font-size:13px;padding-bottom:15px;border-bottom:1px solid var(--line)}
h1{font-size:clamp(26px,4.9vw,38px);line-height:1.34;letter-spacing:-.035em;margin:23px 0 9px}
h2{font-size:20px;margin:27px 0 7px}h3{font-size:15px;margin:0 0 12px}p{margin:5px 0 14px;color:var(--text)}
small{font-size:13px;color:var(--text)}strong,.new b{color:var(--accent)}.grid{display:grid;grid-template-columns:1fr 1fr;gap:12px}
article,details{border:1px solid var(--line);border-radius:15px;background:var(--tile);padding:17px}
.row{display:flex;align-items:center;gap:12px;font-size:13px;color:var(--text)}.row+.row{margin-top:9px}.row b{text-align:right;min-width:64px}
.rail{flex:1;height:8px;background:var(--rail);border-radius:8px;overflow:hidden}.rail div{height:100%;border-radius:8px;background:var(--old)}.new .rail div{background:var(--accent)}
aside{margin:15px 0 20px;border-radius:14px;padding:15px 17px;background:var(--tip);font-size:14px}
details{margin-top:15px}summary{cursor:pointer;font-weight:650}details p{margin:9px 0;font-size:14px}
table{border-collapse:collapse;width:100%;font-size:13px;text-align:right}
th,td{border-bottom:1px solid var(--line);padding:10px 2px}td{white-space:nowrap}th:first-child{text-align:left}tbody th{font-weight:500}
footer{border-top:1px solid var(--line);padding-top:13px;margin-top:25px;color:var(--text);font-size:12px}
@media(max-width:630px){.grid{grid-template-columns:1fr;gap:9px}details{padding:13px}table{font-size:12px}th:first-child{width:31%}}
@media(max-width:380px){table{font-size:11px}details{padding:10px}th,td{padding:9px 1px}}
</style>
</head>
<body>
<main>
<header><strong>CODEX NATIVE</strong><span>1.0.0.53 → 1.0.0.54</span></header>
<h1>Skydive 操作回放</h1>
<p>同一组手势输入，比较手机端如何等待下一包坐标，以及怎样规划后续移动。每组条形按各自的最大值缩放。</p>
<aside>这是 Android ART 下的逻辑时钟回放。数值来自命令处理和手势规划，不包含网络、模型推理、窗口检查、系统派发或屏幕响应时间。</aside>
<h2>什么时候开始动</h2>
<p>完整路径直接提交。连续发点时，客户端先提交一小段，后续坐标按顺序接上。</p>
<div class="grid">''' + start + '''</div>
<h2>每个手势计划用多久</h2>
<p>新版按实际路径长度确定默认移动时长。同一条直线从 2 个采样点增加到 1,024 个点时，规划时长均为 324 毫秒。</p>
<div class="grid">''' + duration + '''</div>
<h2>连续输入的取舍</h2>
<p>每 10 毫秒收到一个点，共 21 个坐标和一次抬指。两版都返回 22 个回执，最终坐标一致。新版更早开始移动，但分段后计划时长之和从 140 增至 240 毫秒。不能用首段等待代表整个手势的速度。</p>
<p>等待回执后再发下一段时，新版会继续规划第二段笔画。Root 在同一窗口内最长保持触点 420 毫秒。无障碍通道仍按系统手势分段提交。</p>
<h2>画面与安全检查</h2>
<p>触控时采集上限临时提高到每秒 30 帧，结束约 0.9 秒后回到每秒 15 帧。画面停止变化时，补取最后一次被限帧的更新。实际发送帧率取决于设备、画面和网络。</p>
<p>窗口或画面尺寸变化后，等待新的发送回执。暂停、锁屏、密码窗口、应用限制和操作确认仍然有效。</p>
<details><summary>查看全部 16 组回放</summary>
<p>时间单位为毫秒。左侧是旧版，右侧是新版。回执数两版相同。</p>
<table><thead><tr><th>场景</th><th>首次等待</th><th>计划时长之和</th><th>回执</th></tr></thead>
<tbody>''' + rows + '''</tbody></table></details>
<footer>离线报告 · 逻辑窗口 480 × 1056 · 全部输入均为合成轨迹 · 未向设备注入触摸</footer>
</main>
</body>
</html>
'''


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("csv", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.write_text(render(load(args.csv)))
