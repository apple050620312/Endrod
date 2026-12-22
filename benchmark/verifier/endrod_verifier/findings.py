"""檢查過程中發現的問題，附上足以找到現場的位置。"""

from __future__ import annotations

from collections import Counter

FAIL, INCONCLUSIVE, INFO = "fail", "inconclusive", "info"


class Findings:
    def __init__(self):
        self.rows: list[dict] = []

    def add(self, severity: str, category: str, code: str, message: str, place: dict | None = None, **details) -> None:
        row = {"severity": severity, "category": category, "code": code, "message": message, **(place or {}), **details}
        self.rows.append({k: v for k, v in row.items() if v is not None})

    def any(self, severity: str, category: str) -> bool:
        return any(r["severity"] == severity and r["category"] == category for r in self.rows)

    def text(self, limit: int = 20) -> list[str]:
        """每種問題最多列 limit 筆，完整內容在 --details 檔案。"""
        order = {FAIL: 0, INCONCLUSIVE: 1, INFO: 2}
        shown: Counter = Counter()
        lines = []
        for row in sorted(self.rows, key=lambda r: order[r["severity"]]):
            key = (row["severity"], row["category"], row["code"])
            shown[key] += 1
            if shown[key] <= limit:
                lines.append(f"[{row['severity']}] {row['category']}/{row['code']}：{describe(row)}")
        lines += [f"[{s}] {c}/{code}：另外還有 {n - limit} 筆" for (s, c, code), n in shown.items() if n > limit]
        return lines


def describe(row: dict) -> str:
    parts = []
    if "world" in row:
        parts.append(f"世界 {row['world']}")
    if "file" in row:
        parts.append(f"檔案 {row['file']}")
    if "chunk" in row:
        parts.append(f"區塊 ({row['chunk'][0]}, {row['chunk'][1]})")
    if "pos" in row:
        parts.append("座標 ({})".format(", ".join(f"{v:g}" for v in row["pos"])))
    if "path" in row:
        parts.append(f"欄位 {row['path']}")
    return row["message"] + (f"〔{'，'.join(parts)}〕" if parts else "")
