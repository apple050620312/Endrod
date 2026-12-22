"""作業系統相依的部分。兩個實作提供相同的介面：

spawn(argv, cwd, env, cpus)  啟動程序，回傳 ProcessTree（proc、cpu_seconds、kill、close）
topology()                   實體核心清單，每個元素是該核心的邏輯處理器編號
Probe()                      sample() 回傳整台機器的 CPU、記憶體、分頁與時脈
host_info()                  硬體與系統資訊
self_cpu_seconds()           runner 自己用掉的 CPU 秒數
cpu_accuracy_warning()       CPU 計量只能用較不準的方法時回傳說明，否則 None
pinned(cpus)                 暫時把目前程序限制在指定的邏輯處理器
"""

from __future__ import annotations

import os


def load():
    if os.name == "nt":
        from . import windows

        return windows
    from . import linux

    return linux
