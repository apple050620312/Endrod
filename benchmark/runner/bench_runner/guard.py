"""啟動伺服器前的檢查：EULA 同意紀錄、伺服器設定、JVM 參數。

這裡只讀檔。同意紀錄一定要使用者自己建立，runner 不建立、不修改，也沒有代為同意的選項。
"""

from __future__ import annotations

import os
import re
from pathlib import Path

CONSENT_FILE = "eula.txt"
JAVA_OPTION_VARIABLES = ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")


class SetupError(Exception):
    """環境或設定不符合啟動條件。"""


def parse_properties(text: str) -> dict[str, str]:
    """Java properties 格式。後面的同名鍵會蓋掉前面的。"""
    values: dict[str, str] = {}
    escapes = {"t": "\t", "n": "\n", "r": "\r", "f": "\f"}

    def unescape(raw: str) -> str:
        def one(match):
            code = match[1]
            if len(code) == 5:
                return chr(int(code[1:], 16))
            return escapes.get(code, code)

        return re.sub(r"\\(u[0-9a-fA-F]{4}|.)", one, raw)

    logical = ""
    for physical in text.split("\n"):
        line = physical.rstrip("\r").lstrip(" \t\f")
        if not logical and line.startswith(("#", "!")):
            continue
        logical += line
        trailing = len(logical) - len(logical.rstrip("\\"))
        if trailing % 2:
            logical = logical[:-1]
            continue
        match = re.match(r"((?:\\.|[^\\=: \t\f])*)[ \t\f]*[=:]?[ \t\f]*(.*)", logical, re.DOTALL)
        if match and match[1]:
            values[unescape(match[1])] = unescape(match[2])
        logical = ""
    return values


def _read(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8-sig", errors="replace")
    except OSError as error:
        raise SetupError(f"讀不到 {path.name}：{error.strerror}") from error


def check_consent(server_dir: Path, name: str = CONSENT_FILE) -> None:
    path = Path(server_dir) / name
    hint = (
        f"啟動伺服器需要先同意 Minecraft EULA。請自行閱讀條款，同意的話由你本人在 {server_dir} "
        f"建立 {name}，內容為 eula=true。runner 不會代為建立或修改這個檔案。"
    )
    if not path.is_file():
        raise SetupError(f"找不到 {path}。{hint}")
    if parse_properties(_read(path)).get("eula", "").strip().lower() != "true":
        raise SetupError(f"{path} 沒有 eula=true。{hint}")


def check_server_config(config_dir: Path, distance: dict) -> int:
    """檢查 server.properties，回傳伺服器的 port。"""
    path = Path(config_dir) / "server.properties"
    if not path.is_file():
        raise SetupError(f"設定資料夾缺少 server.properties：{config_dir}")
    values = {k: v.strip() for k, v in parse_properties(_read(path)).items()}
    problems = []
    required = {
        "server-ip": "127.0.0.1",
        "online-mode": "false",
        "network-compression-threshold": "-1",
        "level-name": "world",
        "level-type": "minecraft:flat",
        "generate-structures": "false",
        "view-distance": str(distance["viewDistance"]),
        "simulation-distance": str(distance["simulationDistance"]),
        # 同步寫入會讓硬碟速度蓋過要比較的東西
        "sync-chunk-writes": "false",
    }
    for key, expected in required.items():
        if values.get(key) != expected:
            problems.append(f"{key} 必須是 {expected}，目前是 {values.get(key, '（未設定）')}")
    if values.get("generator-settings", "{}") not in ("", "{}"):
        problems.append("generator-settings 必須是預設值")
    for key in ("enable-rcon", "enable-query", "management-server-enabled"):
        if values.get(key, "false").lower() != "false":
            problems.append(f"{key} 必須關閉")
    port_text = values.get("server-port", "25565")
    if not port_text.isdigit() or not 0 < int(port_text) < 65536:
        problems.append(f"server-port 不是合法的 port：{port_text}")
    if problems:
        raise SetupError("server.properties 不符合要求：" + "；".join(problems))
    return int(port_text)


def _global_setting(config_dir: Path, section: str, key: str) -> str | None:
    """讀 paper-global.yml 裡 section 的直屬欄位；檔案或欄位不存在時回傳 None。"""
    path = Path(config_dir) / "config" / "paper-global.yml"
    if not path.is_file():
        return None
    found, inside, child_indent = None, False, None
    for line in _read(path).splitlines():
        text = re.sub(r"(^|\s)#.*", "", line).rstrip()
        if not text.strip():
            continue
        indent = len(text) - len(text.lstrip())
        if indent == 0:
            inside, child_indent = text == f"{section}:", None
            continue
        if not inside:
            continue
        child_indent = indent if child_indent is None else child_indent
        name, separator, value = text.strip().partition(":")
        if indent == child_indent and separator and name == key:
            found = value.strip()
    return found


def check_tick_threads(config_dir: Path, server_kind: str, tick_threads: int | None) -> None:
    """region 伺服器的 tick 執行緒數必須明確設定，而且和 run.json 記的一致。"""
    if server_kind == "paper":
        return
    found = _global_setting(config_dir, "threaded-regions", "threads")
    if found is None:
        if server_kind == "folia":
            raise SetupError("config/paper-global.yml 必須明確設定 threaded-regions.threads")
    elif found != str(tick_threads):
        raise SetupError(f"threaded-regions.threads 是 {found}，但 tickThreads 寫 {tick_threads}")


def check_spark(config_dir: Path) -> None:
    """內建的 spark 會在背景取樣，各伺服器支援的程度又不同，所以每個 arm 都要關閉。"""
    found = _global_setting(config_dir, "spark", "enabled")
    if found != "false":
        raise SetupError(
            f"config/paper-global.yml 的 spark.enabled 必須是 false，目前是 {found or '（未設定）'}"
        )


def check_jvm_args(args: list[str]) -> None:
    for arg in args:
        lowered = arg.lower()
        if "com.mojang.eula" in lowered:
            raise SetupError("JVM 參數不可以用來代為同意 EULA")
        if arg.startswith("@") or lowered.startswith(("-xx:vmoptionsfile", "-xx:flags=")):
            raise SetupError(f"不接受從檔案讀取的 JVM 參數：{arg}")
        if arg.startswith("-Dbench.") or arg in ("-jar", "-cp", "-classpath", "--class-path"):
            raise SetupError(f"這個 JVM 參數由 runner 決定：{arg}")


def child_environment() -> dict[str, str]:
    # 這些環境變數能在命令列之外塞 JVM 參數
    return {k: v for k, v in os.environ.items() if k.upper() not in JAVA_OPTION_VARIABLES}
