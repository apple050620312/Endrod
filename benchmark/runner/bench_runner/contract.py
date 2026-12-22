"""讀取契約資料夾裡的 schema 與狀態機。只讀資料檔，不呼叫契約的程式碼。"""

from __future__ import annotations

import json
from functools import lru_cache
from pathlib import Path

from jsonschema import Draft202012Validator
from referencing import Registry, Resource

CONTRACT_DIR = Path(__file__).resolve().parents[2] / "contract"
SCHEMA_VERSION = 1


def strict_loads(text: str):
    def reject(token):
        raise ValueError(f"JSON 不允許 {token}")

    return json.loads(text, parse_constant=reject)


def load_json(path: Path):
    return strict_loads(Path(path).read_text(encoding="utf-8"))


@lru_cache(maxsize=None)
def _schemas():
    documents = {
        p.name.removesuffix(".schema.json"): load_json(p)
        for p in sorted((CONTRACT_DIR / "schemas").glob("*.schema.json"))
    }
    registry = Registry().with_resources(
        (doc["$id"], Resource.from_contents(doc)) for doc in documents.values()
    )
    return documents, registry


@lru_cache(maxsize=None)
def _validator(name: str) -> Draft202012Validator:
    documents, registry = _schemas()
    return Draft202012Validator(documents[name], registry=registry)


def schema_errors(name: str, instance) -> list[str]:
    found = []
    for error in _validator(name).iter_errors(instance):
        path = "/" + "/".join(str(p) for p in error.absolute_path)
        found.append(f"{path} [{error.validator}] {error.message[:200]}")
    return found


@lru_cache(maxsize=None)
def state_machine() -> dict:
    return load_json(CONTRACT_DIR / "protocol" / "state-machine.json")
