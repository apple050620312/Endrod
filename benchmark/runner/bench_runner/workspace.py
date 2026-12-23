"""測試伺服器資料夾：清掉上一次的內容、還原設定與黃金世界。"""

from __future__ import annotations

import os
import shutil
import zipfile
from pathlib import Path, PurePosixPath

from .guard import CONSENT_FILE, SetupError

MARKER = ".lightcone-bench-server"
# 伺服器下載與修補出來的檔案，重跑時不用再做一次
KEEP = ("libraries", "versions", "cache")


def claim(server_dir: Path, consent: str = CONSENT_FILE) -> None:
    """確認這是 runner 專用的資料夾。清空動作只能在有標記的資料夾裡做。"""
    server_dir = Path(server_dir)
    marker = server_dir / MARKER
    if marker.is_file():
        return
    others = [p.name for p in server_dir.iterdir() if p.name not in (consent, *KEEP)]
    if others:
        raise SetupError(
            f"{server_dir} 裡有其他檔案（例如 {others[0]}），不像測試專用資料夾。"
            "runner 每次測試都會清空它，請改用只放同意紀錄的新資料夾。"
        )
    marker.write_text("這個資料夾由 benchmark runner 管理，每次測試前會清空。\n", encoding="utf-8")


def ensure_outside(server_dir: Path, paths) -> None:
    """來源檔案不可以放在會被清掉的位置。"""
    root = Path(server_dir).resolve()
    for path in paths:
        resolved = Path(path).resolve()
        if resolved == root or root in resolved.parents:
            relative = resolved.relative_to(root).parts
            if not relative or relative[0] not in KEEP:
                raise SetupError(f"{path} 放在測試伺服器資料夾裡，清空時會被刪掉")


def clean(server_dir: Path, consent: str = CONSENT_FILE) -> None:
    server_dir = Path(server_dir)
    if not (server_dir / MARKER).is_file():
        raise SetupError(f"{server_dir} 沒有標記，不清空")
    keep = {consent.lower(), MARKER, *KEEP}
    for entry in server_dir.iterdir():
        if entry.name.lower() in keep:
            continue
        if entry.is_junction():
            os.rmdir(entry)
        elif entry.is_symlink() or not entry.is_dir():
            entry.unlink()
        else:
            shutil.rmtree(entry)


def check_config_source(config_dir: Path, consent: str = CONSENT_FILE) -> None:
    if not Path(config_dir).is_dir():
        raise SetupError(f"設定資料夾不存在：{config_dir}")
    forbidden = {consent.lower(), CONSENT_FILE, MARKER}
    for path in Path(config_dir).rglob("*"):
        if path.name.lower() in forbidden:
            raise SetupError(f"設定資料夾不可以包含 {path.name}")


def restore(server_dir: Path, config_dir: Path, world_archive: Path | None, plugins, consent: str = CONSENT_FILE) -> None:
    server_dir = Path(server_dir)
    check_config_source(config_dir, consent)
    clean(server_dir, consent)
    shutil.copytree(config_dir, server_dir, dirs_exist_ok=True)
    if world_archive is not None:
        extract_world(world_archive, server_dir, consent)
    (server_dir / "plugins").mkdir(exist_ok=True)
    for plugin in plugins:
        shutil.copy2(plugin, server_dir / "plugins" / Path(plugin).name)


def extract_world(archive: Path, server_dir: Path, consent: str = CONSENT_FILE) -> None:
    forbidden = {consent.lower(), CONSENT_FILE, MARKER}
    with zipfile.ZipFile(archive) as bundle:
        for name in bundle.namelist():
            parts = PurePosixPath(name.replace("\\", "/")).parts
            if (
                not parts
                or name.startswith(("/", "\\"))
                or not parts[0].startswith("world")
                or any(p == ".." or ":" in p or p.lower() in forbidden for p in parts)
            ):
                raise SetupError(f"世界壓縮檔裡有不允許的路徑：{name}")
        bundle.extractall(server_dir)


def pack_world(server_dir: Path, archive: Path) -> None:
    server_dir = Path(server_dir)
    files = [
        p
        for top in sorted(server_dir.glob("world*"))
        if top.is_dir()
        for p in sorted(top.rglob("*"))
        if p.is_file() and p.name != "session.lock"
    ]
    if not files:
        raise SetupError("伺服器資料夾裡沒有世界可以打包")
    temp = archive.with_name(archive.name + ".tmp")
    with zipfile.ZipFile(temp, "w", zipfile.ZIP_DEFLATED) as bundle:
        for path in files:
            bundle.write(path, path.relative_to(server_dir).as_posix())
    os.replace(temp, archive)


def copy_config(config_dir: Path, target: Path, sanitizer) -> None:
    """把實際使用的設定留一份在 run 目錄，文字檔裡的本機路徑先代換掉。"""
    for source in Path(config_dir).rglob("*"):
        if not source.is_file():
            continue
        destination = Path(target) / source.relative_to(config_dir)
        destination.parent.mkdir(parents=True, exist_ok=True)
        raw = source.read_bytes()
        try:
            raw = sanitizer.text(raw.decode("utf-8")).encode("utf-8")
        except UnicodeDecodeError:
            pass
        destination.write_bytes(raw)
