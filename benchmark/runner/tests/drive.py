"""在獨立程序裡跑一次假的比較，給「runner 被強制結束」的測試用。"""

import os
import sys
from pathlib import Path

from helpers import Sandbox, compare, config

# 只需要 Sandbox 的 options()，不建立新的沙箱內容
box = Sandbox.__new__(Sandbox)
box.root, box.messages = Path(sys.argv[2]), []

(box.root / "pids" / "runner.tmp").write_text(str(os.getpid()))
os.replace(box.root / "pids" / "runner.tmp", box.root / "pids" / "runner.pid")

context = compare.build_context(config.load(Path(sys.argv[1])), box.options())
compare.run_comparison(context)
