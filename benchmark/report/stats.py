"""成對比較用的統計方法。一次伺服器啟動是一個樣本。"""

from __future__ import annotations

import random
from statistics import median

BOOTSTRAP_RESAMPLES = 10_000


def bootstrap_median_ci(differences, seed: str, resamples: int = BOOTSTRAP_RESAMPLES):
    """以「對」為單位重抽，回傳配對差中位數的 95% 百分位信賴區間。"""
    if len(differences) < 2:
        return None
    generator = random.Random(seed)
    size = len(differences)
    medians = sorted(median(generator.choices(differences, k=size)) for _ in range(resamples))
    return [medians[int(0.025 * resamples)], medians[min(resamples - 1, int(0.975 * resamples))]]


def wilcoxon_signed_rank(differences):
    """雙尾精確檢定。差為 0 的對丟掉，同名次取平均。沒有非零差時回傳 1。"""
    # 捨掉浮點尾數，避免理論上相同的差被當成不同名次
    values = [d for d in (round(x, 9) for x in differences) if d != 0]
    if not values:
        return 1.0
    ordered = sorted(values, key=abs)
    ranks = []  # 名次的兩倍，讓平均名次仍是整數
    start = 0
    while start < len(ordered):
        end = start
        while end + 1 < len(ordered) and abs(ordered[end + 1]) == abs(ordered[start]):
            end += 1
        ranks += [start + end + 2] * (end - start + 1)
        start = end + 1
    observed = sum(r for r, v in zip(ranks, ordered) if v > 0)
    counts = {0: 1}
    for rank in ranks:
        step = dict(counts)
        for total, number in counts.items():
            step[total + rank] = step.get(total + rank, 0) + number
        counts = step
    all_signs = 2 ** len(ranks)
    lower = sum(n for total, n in counts.items() if total <= observed)
    upper = sum(n for total, n in counts.items() if total >= observed)
    return min(1.0, 2 * min(lower, upper) / all_signs)


def holm(p_values):
    """回傳與輸入同順序的 Holm 校正後 p 值。"""
    order = sorted(range(len(p_values)), key=p_values.__getitem__)
    adjusted = [1.0] * len(p_values)
    running = 0.0
    for position, index in enumerate(order):
        running = max(running, min(1.0, (len(p_values) - position) * p_values[index]))
        adjusted[index] = running
    return adjusted


def censored_median(values, beyond: float):
    """values 中的 None 代表超出階梯範圍，排在 beyond（正或負無限大）的位置。

    回傳 (中位數或 None, 超出範圍的次數)。None 代表中位數本身就落在範圍外。
    """
    if not values:
        return None, 0
    filled = [beyond if v is None else v for v in values]
    middle = median(filled)
    if middle in (float("inf"), float("-inf")):
        middle = None
    return middle, sum(v is None for v in values)
