"""把比較結果畫成單一檔案、可離線開啟的 HTML。圖表是內嵌 SVG，不用任何指令碼。"""

from __future__ import annotations

from html import escape
from statistics import median

WIDTH = 360
STATE_TEXT = {"separated": "分離", "merged": "合併", "mixed": "混合", "nodata": "缺資料"}
STATUS_TEXT = {"valid": "有效", "invalid": "無效", "failed": "失敗", "unreadable": "讀不到",
               "planned": "未執行", "running": "執行中", "skipped": "略過"}
LEVEL_TEXT = {"aa": "A/A（同版本自我比較）", "smoke": "smoke（流程檢查）", "quick": "quick（快速看方向）",
              "full": "full（正式比較）", "sweep": "sweep（階梯掃描）"}
CHECK_TEXT = {"items": "物品數量", "entities": "生物", "clocks": "紅石時鐘", "hoppers": "漏斗",
              "churn": "合併分割次數"}
TONE_ICON = {"good": "✓", "bad": "✕", "warn": "!", "neutral": "–"}
VERDICT_TONE = {"improved": "good", "aa_ok": "good", "regressed": "bad", "aa_bias": "bad",
                "better_unconfirmed": "warn", "insufficient": "warn", "direction_only": "warn", "incomplete": "warn"}

CSS = """
:root{color-scheme:light dark;--page:#f9f9f9;--surface:#fff;--ink:#191919;--muted:#666;--grid:#e7e7e7;
--axis:#c2c2c2;--border:rgba(11,11,11,.12);--s1:#257de0;--s2:#f47230;--s3:#00b894;--s4:#f2a600;--s5:#ee7fac;
--s6:#008a17;--good:#0aac23;--warn:#fbb315;--bad:#dc3c3d;--neutral:#8a8a8a}
@media (prefers-color-scheme:dark){:root{--page:#0b0b0b;--surface:#191919;--ink:#efefef;--muted:#9c9c9c;
--grid:#303030;--axis:#474747;--border:rgba(255,255,255,.14);--s1:#338ced;--s2:#e76624;--s3:#00a888;
--s4:#d28e05;--s5:#e24d8b;--s6:#0aac23;--neutral:#767676}}
*{box-sizing:border-box}
body{margin:0;background:var(--page);color:var(--ink);font:15px/1.6 system-ui,-apple-system,"Segoe UI","Microsoft JhengHei",sans-serif;overflow-wrap:anywhere}
main{max-width:1120px;margin:0 auto;padding:20px 14px 48px}
h1{font-size:1.5rem;margin:0 0 4px;line-height:1.3}
h2{font-size:1.2rem;margin:32px 0 10px;border-bottom:1px solid var(--border);padding-bottom:4px}
h3{font-size:1rem;margin:18px 0 8px}
h4{font-size:.92rem;margin:0 0 4px}
p{margin:6px 0}
ul{margin:6px 0;padding-left:1.3em}
.muted{color:var(--muted);font-size:.86rem}
.card{background:var(--surface);border:1px solid var(--border);border-radius:8px;padding:12px 14px;margin:10px 0;min-width:0}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,320px),1fr));gap:10px;align-items:start}
.grid>.card{margin:0}
.note{display:flex;gap:10px;align-items:flex-start;background:var(--surface);border:1px solid var(--border);
border-left:5px solid var(--neutral);border-radius:6px;padding:9px 12px;margin:8px 0}
.note.good{border-left-color:var(--good)}.note.warn{border-left-color:var(--warn)}.note.bad{border-left-color:var(--bad)}
.note>b:first-child{flex:none;width:1.4em;text-align:center}
.headline{font-size:1.15rem;font-weight:600}
.banner{border:2px solid var(--bad);border-radius:6px;padding:8px 12px;margin:12px 0;font-weight:700;text-align:center}
.scroll{overflow-x:auto;max-width:100%}
table{border-collapse:collapse;width:100%;font-size:.86rem;font-variant-numeric:tabular-nums}
th,td{text-align:left;padding:5px 10px 5px 0;border-bottom:1px solid var(--grid);vertical-align:top}
th{color:var(--muted);font-weight:600;white-space:nowrap}
td{overflow-wrap:normal}
td.wide{min-width:11em}
.key{display:inline-block;width:10px;height:10px;border-radius:2px;margin-right:5px}
.legend{display:flex;flex-wrap:wrap;gap:4px 16px;font-size:.86rem;margin:4px 0}
svg{display:block;width:100%;max-width:520px;height:auto;overflow:visible}
svg text{fill:var(--muted);font-size:12px;font-family:inherit}
svg text.ink{fill:var(--ink)}
.grid-line{stroke:var(--grid);stroke-width:1}
.axis-line{stroke:var(--axis);stroke-width:1}
.ref-line{stroke:var(--muted);stroke-width:1.5;stroke-dasharray:6 4}
.mark{stroke:var(--surface);stroke-width:1.5}
.median-line{stroke:var(--ink);stroke-width:2}
dl{margin:0}
dt{color:var(--muted);font-size:.86rem;margin-top:6px}
dd{margin:0;font-weight:600}
@media (max-width:640px){
table.stack thead{display:none}
table.stack tr{display:block;border-bottom:1px solid var(--axis);padding:6px 0}
table.stack td,table.stack td.wide{display:flex;gap:6px;justify-content:flex-end;align-items:center;text-align:right;border:0;padding:1px 0;min-width:0}
table.stack td::before{content:attr(data-label);color:var(--muted);flex:none;margin-right:auto}
table.stack .key{flex:none;margin:0}
}
details{margin:8px 0}
summary{cursor:pointer;font-weight:600}
"""


def fmt(value, unit: str, signed: bool = False) -> str:
    if value is None:
        return "—"
    sign = "+" if signed and value > 0 else ""
    if unit == "ratio":
        return f"{sign}{value * 100:.1f}{' 個百分點' if signed else '%'}"
    if unit in ("區塊", "隻", "個"):
        text = f"{value:,.0f}" if float(value).is_integer() else f"{value:,.1f}"
    elif unit in ("MB", "MB/s"):
        text = f"{value:,.0f}"
    elif unit == "ms":
        text = f"{value:,.1f}"
    else:
        text = f"{value:,.2f}"
    return f"{sign}{text}"


def with_unit(value, unit: str, signed: bool = False) -> str:
    text = fmt(value, unit, signed)
    return text if value is None or unit == "ratio" else f"{text} {unit}"


def fmt_p(value) -> str:
    if value is None:
        return "—"
    return "<0.001" if value < 0.001 else f"{value:.3f}"


def _short(text: str, limit: int = 22) -> str:
    return text if len(text) <= limit else text[: limit - 1] + "…"


def _scale(low, high, left, right):
    span = (high - low) or 1
    return lambda v: left + (v - low) / span * (right - left)


def _ticks(low, high, count=4):
    span = (high - low) or 1
    raw = span / count
    magnitude = 10 ** int(f"{raw:e}".split("e")[1])
    step = next(m * magnitude for m in (1, 2, 2.5, 5, 10) if m * magnitude >= raw)
    start = int(low / step) * step
    out, value = [], start
    while value <= high + step * 1e-9 and len(out) < 20:
        if value >= low - step * 1e-9:
            out.append(round(value, 10))
        value += step
    return out


def _domain(values):
    low, high = min(values), max(values)
    if low == high:
        pad = abs(low) * 0.05 or 1.0
    else:
        pad = (high - low) * 0.08
    return low - pad, high + pad


def _tick_text(value, unit):
    if unit == "ratio":
        return f"{value * 100:g}%"
    if abs(value) >= 10000:
        return f"{value / 1000:g}k"
    return f"{value:g}"


def _mark(slot: int, x: float, y: float, title: str, r: float = 4.5) -> str:
    """每個版本同時用顏色和形狀區分。"""
    fill = f'style="fill:var(--s{slot + 1})" class="mark"'
    tip = f"<title>{escape(title)}</title>"
    shape = slot % 4
    if shape == 0:
        return f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{r}" {fill}>{tip}</circle>'
    if shape == 1:
        return f'<rect x="{x - r:.1f}" y="{y - r:.1f}" width="{2 * r}" height="{2 * r}" {fill}>{tip}</rect>'
    d = r * 1.25
    if shape == 2:
        points = f"{x:.1f},{y - d:.1f} {x + d:.1f},{y + d * 0.8:.1f} {x - d:.1f},{y + d * 0.8:.1f}"
    else:
        points = f"{x:.1f},{y - d:.1f} {x + d:.1f},{y:.1f} {x:.1f},{y + d:.1f} {x - d:.1f},{y:.1f}"
    return f'<polygon points="{points}" {fill}>{tip}</polygon>'


def _swarm(positions):
    """讓位置太近的點上下錯開。回傳每個點的層級。"""
    levels = [0] * len(positions)
    placed: list = []
    for index in sorted(range(len(positions)), key=positions.__getitem__):
        for level in (s * n for n in range(len(positions)) for s in ((1,) if n == 0 else (-1, 1))):
            if all(lv != level or abs(positions[index] - x) >= 8 for x, lv in placed):
                levels[index] = level
                placed.append((positions[index], level))
                break
    return levels


def _svg(height, label, body) -> str:
    return (f'<svg viewBox="0 0 {WIDTH} {height:.0f}" role="img" aria-label="{escape(label)}">'
            + "".join(body) + "</svg>")


def _axis(body, scale, low, high, top, bottom, unit):
    for tick in _ticks(low, high):
        x = scale(tick)
        body.append(f'<line class="grid-line" x1="{x:.1f}" x2="{x:.1f}" y1="{top}" y2="{bottom}"/>')
        body.append(f'<text x="{x:.1f}" y="{bottom + 15}" text-anchor="middle">{_tick_text(tick, unit)}</text>')
    body.append(f'<line class="axis-line" x1="10" x2="{WIDTH - 10}" y1="{bottom}" y2="{bottom}"/>')


def strip_chart(entry: dict, slots: dict, names: dict) -> str:
    """每個版本一列，每個 run 一個點，直線是中位數。"""
    unit = entry["unit"]
    numbers = [v["value"] for rows in entry["values"].values() for v in rows if v["value"] is not None]
    if not numbers:
        return '<p class="muted">沒有可以畫的數值。</p>'
    low, high = _domain(numbers)
    scale = _scale(low, high, 22, WIDTH - 22)
    rows, y = [], 0
    for arm, values in entry["values"].items():
        known = [v for v in values if v["value"] is not None]
        xs = [scale(v["value"]) for v in known]
        levels = _swarm(xs)
        spread = max((abs(level) for level in levels), default=0)
        half = 8 + spread * 7
        rows.append((arm, values, known, xs, levels, y, half))
        y += 18 + 2 * half + 4
    bottom = y + 2
    body: list = []
    _axis(body, scale, low, high, 0, bottom, unit)
    for arm, values, known, xs, levels, top, half in rows:
        centre = top + 18 + half
        middle = median(v["value"] for v in known) if known else None
        outside = len(values) - len(known)
        summary = f"中位數 {fmt(middle, unit)}" + (f"，範圍外 {outside} 次" if outside else "")
        body.append(f'<text class="ink" x="10" y="{top + 12}">{escape(_short(names[arm]))}</text>')
        body.append(f'<text x="{WIDTH - 10}" y="{top + 12}" text-anchor="end">{summary}</text>')
        if middle is not None:
            x = scale(middle)
            body.append(f'<line class="median-line" x1="{x:.1f}" x2="{x:.1f}" y1="{centre - half}" y2="{centre + half}"/>')
        for value, x, level in zip(known, xs, levels):
            title = f"{value['runId']}：{with_unit(value['value'], unit)}"
            body.append(_mark(slots[arm], x, centre + level * 7, title))
    return _svg(bottom + 20, f"{entry['label']}各次數值", body)


def difference_chart(entry: dict, slots: dict) -> str:
    """配對差、中位數與 95% 信賴區間，虛線是 0。"""
    pairs, unit = entry["pairs"], entry["unit"]
    if not pairs:
        return '<p class="muted">沒有可以相減的配對。</p>'
    differences = [p["value"] - p["baseline"] for p in pairs]
    ci = entry["ci95"] or []
    reach = max(map(abs, differences + ci)) * 1.12 or 1.0
    scale = _scale(-reach, reach, 22, WIDTH - 22)
    xs = [scale(d) for d in differences]
    levels = _swarm(xs)
    half = 8 + max(map(abs, levels)) * 7
    centre = half + 2
    ci_y = centre + half + 12
    bottom = ci_y + 12
    body: list = []
    _axis(body, scale, -reach, reach, 0, bottom, unit)
    zero = scale(0)
    body.append(f'<line class="ref-line" x1="{zero:.1f}" x2="{zero:.1f}" y1="0" y2="{bottom}"><title>沒有差異</title></line>')
    for pair, difference, x, level in zip(pairs, differences, xs, levels):
        title = f"第 {pair['pair'] + 1} 對：{with_unit(difference, unit, True)}"
        body.append(_mark(slots[entry["arm"]], x, centre + level * 7, title))
    if ci:
        left, right = scale(ci[0]), scale(ci[1])
        tip = f"95% 信賴區間 {fmt(ci[0], unit, True)} ～ {fmt(ci[1], unit, True)}"
        body.append(f'<g><title>{tip}</title><line class="median-line" x1="{left:.1f}" x2="{right:.1f}" y1="{ci_y}" y2="{ci_y}"/>'
                    f'<line class="median-line" x1="{left:.1f}" x2="{left:.1f}" y1="{ci_y - 5}" y2="{ci_y + 5}"/>'
                    f'<line class="median-line" x1="{right:.1f}" x2="{right:.1f}" y1="{ci_y - 5}" y2="{ci_y + 5}"/></g>')
    x = scale(entry["differenceMedian"])
    body.append(f'<circle cx="{x:.1f}" cy="{ci_y}" r="5" style="fill:var(--ink)" class="mark">'
                f'<title>中位數 {with_unit(entry["differenceMedian"], unit, True)}</title></circle>')
    return _svg(bottom + 20, f"{entry['label']}配對差", body)


def ladder_chart(sid: str, block: dict, slots: dict, names: dict) -> str:
    """S2、S3：橫軸是階梯各級，線是各版本的中位數，點是每一次的值。"""
    key = "entityCount" if sid == "S2" else "separationChunks"
    steps = sorted(block["ladder"], key=lambda s: s["params"][key])
    if len(steps) < 2:
        return ""
    left, right, top, bottom = 34, WIDTH - 34, 10, 210
    xs = [left + 8 + i * (right - left - 16) / (len(steps) - 1) for i in range(len(steps))]
    y = _scale(0, 20, bottom, top)
    body: list = []
    for tick in (0, 5, 10, 15, 20):
        body.append(f'<line class="grid-line" x1="{left}" x2="{right}" y1="{y(tick):.1f}" y2="{y(tick):.1f}"/>')
        body.append(f'<text x="{left - 6}" y="{y(tick) + 4:.1f}" text-anchor="end">{tick}</text>')
    body.append(f'<line class="axis-line" x1="{left}" x2="{right}" y1="{bottom}" y2="{bottom}"/>')
    for limit, shift in ((19.5, 2), (15, 4)) if sid == "S2" else ((19.5, 2),):
        body.append(f'<line class="ref-line" x1="{left}" x2="{right}" y1="{y(limit):.1f}" y2="{y(limit):.1f}"/>')
        body.append(f'<text x="{right + 4}" y="{y(limit) + shift:.1f}">{limit:g}</text>')
    unit_text = "實體數" if sid == "S2" else "鄰居距離（區塊）"
    for x, step in zip(xs, steps):
        body.append(f'<text x="{x:.1f}" y="{bottom + 15}" text-anchor="middle">{_tick_text(step["params"][key], "")}</text>')
    body.append(f'<text x="{(left + right) / 2}" y="{bottom + 32}" text-anchor="middle">{unit_text}</text>')
    arms = [cell["arm"] for cell in steps[0]["arms"]]
    for order, arm in enumerate(arms):
        offset = (order - (len(arms) - 1) / 2) * min(6.0, 18.0 / len(arms))
        segments, current = [], []
        for x, step in zip(xs, steps):
            values = next(c["values"] for c in step["arms"] if c["arm"] == arm)
            if not values:
                segments.append(current)
                current = []
                continue
            current.append((x + offset, y(median(values))))
        segments.append(current)
        for segment in segments:
            if len(segment) > 1:
                points = " ".join(f"{px:.1f},{py:.1f}" for px, py in segment)
                body.append(f'<polyline points="{points}" fill="none" stroke-width="2" stroke-linejoin="round" '
                            f'style="stroke:var(--s{slots[arm] + 1})"/>')
        for x, step in zip(xs, steps):
            for value in next(c["values"] for c in step["arms"] if c["arm"] == arm):
                title = f"{names[arm]}，{step['params'][key]:,}：{value:.2f} TPS"
                body.append(_mark(slots[arm], x + offset, y(value), title, 3.5))
    label = "熱點組體感 TPS" if sid == "S2" else "鄰居組體感 TPS 中位數"
    return _svg(bottom + 38, label, body)


# ---------------------------------------------------------------- 版面


def _note(tone: str, text: str, big: bool = False) -> str:
    cls = ' class="headline"' if big else ""
    return f'<div class="note {tone}"><b aria-hidden="true">{TONE_ICON[tone]}</b><span{cls}>{escape(text)}</span></div>'


def _table(head: list, rows: list, stack: bool = False) -> str:
    """stack：窄螢幕時一列變一個區塊。"""
    cls = ' class="stack"' if stack else ""
    out = [f'<div class="scroll"><table{cls}><thead><tr>', *(f"<th>{h}</th>" for h in head), "</tr></thead><tbody>"]
    for row in rows:
        if stack:
            row = [cell.replace("<td", f'<td data-label="{name}"', 1) for name, cell in zip(head, row)]
        out.append("<tr>" + "".join(row) + "</tr>")
    out.append("</tbody></table></div>")
    return "".join(out)


def _td(text, wide: bool = False) -> str:
    return f'<td class="wide">{text}</td>' if wide else f"<td>{text}</td>"


def _key(slot: int) -> str:
    return f'<span class="key" style="background:var(--s{slot + 1})"></span>'


def _legend(slots, names) -> str:
    items = []
    for arm, slot in slots.items():
        icon = f'<svg viewBox="0 0 12 12" style="width:12px;display:inline-block;margin-right:5px" aria-hidden="true">{_mark(slot, 6, 6, arm)}</svg>'
        items.append(f"<span>{icon}{escape(names[arm])}</span>")
    return f'<div class="legend">{"".join(items)}</div>'


def _context(report: dict, entry: dict) -> str:
    parts = []
    if len(report["arms"]) > 2 and "arm" in entry:
        parts.append(f"{entry['arm']} 對 {entry['baseline']}")
    block = report["answers"][entry["variant"]]
    if len(report["answers"]) > 1:
        parts.append(f"位移 {block['offsetChunks']} 區塊")
    params = entry["stepParams"]
    if params and len(block["ladder"]) > 1:
        if "entityCount" in params:
            parts.append(f"{params['entityCount']:,} 隻")
        if "separationChunks" in params:
            parts.append(f"距離 {params['separationChunks']} 區塊")
        if "direction" in params:
            parts.append("靠近" if params["direction"] == "approach" else "遠離")
    return "、".join(parts)


def _test_line(entry: dict) -> str:
    unit = entry["unit"]
    a, b = entry["baseline"], entry["arm"]
    parts = [f"{a}：{with_unit(entry['medianBaseline'], unit)}", f"{b}：{with_unit(entry['median'], unit)}"]
    if entry["differenceMedian"] is not None:
        diff = f"配對差 {with_unit(entry['differenceMedian'], unit, True)}"
        if entry["percentChange"] is not None and unit != "ratio":
            diff += f"（{entry['percentChange']:+.1f}%）"
        parts.append(diff)
    if entry["ci95"]:
        parts.append(f"95% CI {fmt(entry['ci95'][0], unit, True)} ～ {fmt(entry['ci95'][1], unit, True)}")
    parts.append(f"{entry['n']} 對")
    if entry["pHolm"] is not None:
        parts.append(f"p={fmt_p(entry['p'])}，Holm 校正後 {fmt_p(entry['pHolm'])}")
    return escape("　·　".join(parts))


def _extra_counts(entry: dict) -> str:
    notes = []
    for arm, count in entry["beyondRange"].items():
        notes.append(f"{arm} 有 {count} 對落在階梯範圍外，無法算差值")
    if entry["pairsMissingData"]:
        notes.append(f"{entry['pairsMissingData']} 對缺資料")
    if entry["pairsDropped"]:
        notes.append(f"{len(entry['pairsDropped'])} 對沒有兩邊都有效的 run")
    if entry["metric"] == "laggedPlayerRatio":
        for arm, values in entry["values"].items():
            lagged = sum(v["value"] > 0 for v in values)
            notes.append(f"{arm} 出現 TPS 過低 {lagged}／{len(values)} 次")
    return f'<p class="muted">{escape("；".join(notes))}</p>' if notes else ""


def _tests_section(report: dict, entries: list, title: str) -> str:
    if not entries:
        return ""
    out = [f"<h3>{title}</h3>"]
    many = len(entries) > 8
    if many:
        counts: dict = {}
        for entry in entries:
            counts[entry["verdictText"]] = counts.get(entry["verdictText"], 0) + 1
        out.append("<ul>" + "".join(f"<li>{escape(t)}：{n} 項</li>" for t, n in counts.items()) + "</ul>")
        out.append(f"<details><summary>逐項列出（{len(entries)} 項）</summary>")
    for entry in entries:
        context = _context(report, entry)
        name = entry["label"] + (f"（{context}）" if context else "")
        tone = VERDICT_TONE.get(entry["verdict"], "neutral")
        out.append(f'<div class="note {tone}"><b aria-hidden="true">{TONE_ICON[tone]}</b><div style="min-width:0">'
                   f'<h4>{escape(name)}</h4><div><b>{escape(entry["verdictText"])}</b></div>'
                   f'<div class="muted">{_test_line(entry)}</div>{_extra_counts(entry)}</div></div>')
    if many:
        out.append("</details>")
    return "".join(out)


def _answers_section(report: dict, slots: dict, names: dict) -> str:
    """每個版本一張卡片，窄螢幕也不用左右捲動。"""
    sid = report["scenario"]["id"]
    out = [f"<h3>{escape(report['scenario']['question'])}</h3>"]
    for block in report["answers"]:
        if len(report["answers"]) > 1:
            out.append(f"<p><b>位移 {escape(str(block['offsetChunks']))} 區塊</b></p>")
        cards = []
        for arm in block["arms"]:
            items = [(r["label"], r["text"]) for r in arm["results"]]
            if sid in ("S3", "S8"):
                check = arm["correctness"]
                text = check["text"]
                if check["failedChecks"]:
                    text += "；未通過：" + "、".join(CHECK_TEXT.get(c, c) for c in check["failedChecks"])
                if arm["rigFailedSteps"]:
                    text += f"；裝置計數不符的 step {arm['rigFailedSteps']} 個"
                if arm["rigDisagreements"]:
                    text += f"；verifier 判通過但本工具判不符：{'、'.join(arm['rigDisagreements'])}"
                items.append(("紅石、漏斗與正確性檢查", text))
            body = "".join(f"<dt>{escape(k)}</dt><dd>{escape(v)}</dd>" for k, v in items)
            cards.append(f'<div class="card"><h4>{_key(slots[arm["arm"]])}{escape(names[arm["arm"]])}</h4>'
                         f'<p class="muted">有效 {arm["validRuns"]} 次</p><dl>{body}</dl></div>')
        out.append(f'<div class="grid">{"".join(cards)}</div>')
    return "".join(out)


def _ladder_section(report: dict, slots: dict, names: dict) -> str:
    sid = report["scenario"]["id"]
    if sid == "S8":
        return ""
    out: list = []
    for block in report["answers"]:
        suffix = f"（位移 {escape(str(block['offsetChunks']))} 區塊）" if len(report["answers"]) > 1 else ""
        arms = [a["arm"] for a in block["arms"]]
        if sid == "S1b":
            rows = []
            for step in sorted(block["ladder"], key=lambda s: (s["params"]["direction"], -s["params"]["separationChunks"])):
                direction = "靠近" if step["params"]["direction"] == "approach" else "遠離"
                row = [_td(direction), _td(escape(str(step["params"]["separationChunks"])))]
                for cell in step["arms"]:
                    states = "、".join(f"{STATE_TEXT[k]} {v}" for k, v in cell["states"].items()) or "—"
                    row.append(_td(states))
                rows.append(row)
            head = ["方向", "距離（區塊）", *(_key(slots[a]) + escape(a) for a in arms)]
            out.append(f'<div class="card"><h4>各距離的分離狀態與次數{suffix}</h4>{_table(head, rows)}</div>')
            continue
        chart = ladder_chart(sid, block, slots, names)
        if not chart:
            continue
        title = ("熱點組體感 TPS 與實體數" if sid == "S2" else "鄰居組體感 TPS 與距離") + suffix
        key = "entityCount" if sid == "S2" else "separationChunks"
        head = ["實體數" if sid == "S2" else "距離", *(escape(a) for a in arms)]
        rows = []
        for step in sorted(block["ladder"], key=lambda s: s["params"][key]):
            row = [_td(f"{step['params'][key]:,}")]
            for cell in step["arms"]:
                text = fmt(median(cell["values"]), "TPS") if cell["values"] else "—"
                if sid == "S3":
                    text += f"<br><span class='muted'>裝置正確 {cell['rigsPass']}／{cell['runs']}</span>"
                row.append(_td(text))
            rows.append(row)
        out.append(f'<div class="card"><h4>{title}</h4>{_legend(slots, names)}{chart}'
                   f'<p class="muted">線是中位數，點是每一次的值，虛線是門檻。</p>'
                   f'<details><summary>表格</summary>{_table(head, rows)}</details></div>')
    return f'<h3>階梯結果</h3><div class="grid">{"".join(out)}</div>' if out else ""


def _charts_section(report: dict, slots: dict, names: dict) -> str:
    entries = [e for e in report["tests"] + report["reference"]
               if e["pairs"] or (e["verdict"] != "reference" and any(e["values"].values()))]
    if not entries:
        return ""
    cards = []
    for entry in entries:
        context = _context(report, entry)
        title = escape(entry["label"] + (f"（{context}）" if context else ""))
        unit = "" if entry["unit"] == "ratio" else f"，單位 {escape(entry['unit'])}"
        direction = "越高越好" if entry["better"] == "higher" else "越低越好"
        cards.append(
            f'<div class="card"><h4>{title}</h4><p class="muted">{direction}{unit}</p>'
            f'{strip_chart(entry, slots, names)}'
            f'<p class="muted">配對差（{escape(entry["arm"])} − {escape(entry["baseline"])}）：虛線是 0，下方線段是 95% 信賴區間</p>'
            f'{difference_chart(entry, slots)}</div>'
        )
    body = f'{_legend(slots, names)}<div class="grid">{"".join(cards)}</div>'
    if len(cards) > 8:
        body = f"<details><summary>展開 {len(cards)} 張分布圖</summary>{body}</details>"
    return "<h3>每一次的數值與配對差</h3>" + body


def _values_section(report: dict, names: dict) -> str:
    entries = [e for e in report["tests"] + report["reference"] if any(e["values"].values())]
    if not entries:
        return ""
    rows = []
    for entry in entries:
        context = _context(report, entry)
        for arm, values in entry["values"].items():
            text = "、".join("範圍外" if v["value"] is None else fmt(v["value"], entry["unit"]) for v in values)
            rows.append([_td(escape(entry["label"] + (f"（{context}）" if context else "")), True),
                         _td(escape(arm)), _td(text or "—", True)])
    return f'<details><summary>所有單次數值（表格）</summary>{_table(["指標", "版本", "依 run 順序的值"], rows)}</details>'


def _secondary_section(report: dict) -> str:
    arms = [a["arm"] for a in report["arms"]]
    out = []
    for block in report["secondary"]:
        context = _context(report, {"variant": block["variant"], "stepParams": block["params"]})
        rows = []
        for row in block["rows"]:
            if not any(c["n"] for c in row["arms"].values()):
                continue
            unit = "" if row["unit"] == "ratio" else f"（{row['unit']}）"
            rows.append([_td(escape(row["label"] + unit), True),
                         *(_td(fmt(row["arms"][a]["median"], row["unit"])) for a in arms)])
        if rows:
            title = f"<p><b>{escape(context)}</b></p>" if context else ""
            out.append(title + _table(["指標（各版本中位數）", *map(escape, arms)], rows))
    if not out:
        return ""
    return (f'<details><summary>次要指標（只描述，不做檢定）</summary>{"".join(out)}'
            '<p class="muted">沒有資料的指標不列出。</p></details>')


def _runs_section(report: dict) -> str:
    rows = []
    for run in report["runs"]:
        notes = run["reasons"] + run["problems"]
        rows.append([
            _td(escape(run["runId"])), _td(escape(run["arm"])), _td(run["pair"] + 1), _td(run["attempt"]),
            _td(STATUS_TEXT.get(run["status"], escape(run["status"]))), _td("是" if run["used"] else "否"),
            _td(escape("；".join(notes)) or "—", True),
        ])
    head = ["run", "版本", "對", "第幾次", "狀態", "納入統計", "原因與資料問題"]
    opened = " open" if any(r["status"] != "valid" or r["problems"] for r in report["runs"]) else ""
    return f"<details{opened}><summary>全部 run（{len(rows)}）</summary>{_table(head, rows, stack=True)}</details>"


def render(report: dict) -> str:
    arms = report["arms"]
    slots = {a["arm"]: i for i, a in enumerate(arms)}
    names = {a["arm"]: f"{a['arm']}：{a['label']}" for a in arms}
    sid = report["scenario"]["id"]
    s8_text = {"pass": "通過", "fail": "沒有通過", "unknown": "無法判定", None: "未提供"}
    title = f"LightCone benchmark：{sid} 比較報告"
    out = [
        '<!DOCTYPE html>\n<html lang="zh-Hant-TW"><head><meta charset="utf-8">',
        '<meta name="viewport" content="width=device-width,initial-scale=1">',
        # 報表不需要腳本，也不載入任何外部資源
        """<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">""",
        f"<title>{escape(title)}</title><style>{CSS}</style></head><body><main>",
        f"<h1>{escape(title)}</h1>",
        f'<p class="muted">{escape(report["comparisonId"])}　·　{LEVEL_TEXT.get(report["level"], "")}　·　'
        f'預定 {escape(str(report["pairsPlanned"]))} 對　·　情境版本 {escape(str(report["scenario"]["version"]))}</p>',
    ]
    if report["synthetic"]:
        out.append('<div class="banner">合成資料，不是量測結果</div>')
    out.append("<h2>結論</h2>")
    for headline in report["conclusion"]["headlines"]:
        out.append(_note(headline["tone"], headline["text"], big=True))
    for warning in report["conclusion"]["warnings"]:
        out.append(_note(warning["tone"], warning["text"]))
    out.append(_answers_section(report, slots, names))
    out.append(_tests_section(report, report["tests"], "主要指標"))
    out.append(_tests_section(report, report["reference"], "情境問題的統計（參考）"))
    out.append("<h2>數值</h2>")
    out.append(_ladder_section(report, slots, names))
    out.append(_charts_section(report, slots, names))
    out.append(_values_section(report, names))
    out.append(_secondary_section(report))
    out.append(_runs_section(report))
    version_rows = [
        [_td(_key(slots[a["arm"]]) + escape(names[a["arm"]])), _td(escape(a["serverKind"])),
         _td(escape(a["commit"][:12])), _td(escape(a["jarSha256"][:12])), _td(s8_text[a["s8"]])]
        for a in arms
    ]
    out.append("<h3>受測版本</h3>" + _table(["版本", "種類", "commit", "jar SHA-256", "S8"], version_rows, stack=True))
    out.append("<h2>限制</h2><ul>" + "".join(f"<li>{escape(t)}</li>" for t in report["limitations"]) + "</ul>")
    out.append(
        "<h2>判定方法</h2><ul>"
        "<li>一次伺服器啟動算一個樣本，同一對的兩個版本相減。</li>"
        f"<li>只有 full 級、至少 {report['minPairs']} 對才下結論；主要指標用雙尾 Wilcoxon signed-rank 精確檢定，"
        "再對本次所有主要指標檢定做 Holm 校正。</li>"
        "<li>信賴區間是配對差中位數的 95% bootstrap 百分位區間（重抽 10,000 次）。</li>"
        "<li>宣稱改善要同時符合：校正後 p &lt; 0.05、信賴區間不含 0、改變幅度大於 A/A 雜訊、同一個 jar 通過 S8；"
        "而且該版本沒有失敗的 run。</li></ul>"
    )
    out.append("</main></body></html>\n")
    return "".join(out)
