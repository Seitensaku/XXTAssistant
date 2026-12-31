"""Configuration management and AI model presets (pure Python, cross-platform)."""

from __future__ import annotations

import json
import random
import re
import threading
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .paths import CONFIG_FILE, DATA_DIR, SIGN_HISTORY_FILE, event_bus, log

DEEPSEEK_PRESET_MODELS = [
    "deepseek-chat",
    "deepseek-reasoner",
    "deepseek-flash",
    "deepseek-v4-pro",
]

QWEN_PRESET_MODELS = [
    "qwen-plus",
    "qwen-max",
    "qwen-turbo",
    "qwen-flash",
    "qwen-vl-max",
    "qwen-vl-plus",
    "qwq-plus",
    "qwen3-max",
    "qwen3-vl-plus",
]

ZHIPU_PRESET_MODELS = [
    "glm-4.5-flash",
    "glm-4.5-air",
    "glm-4.5",
    "glm-4.5v",
    "glm-4-flash",
    "glm-4-air",
    "glm-4-plus",
    "glm-4v-plus",
    "glm-z1-flash",
    "glm-z1-air",
]

DOUBAO_PRESET_MODELS = [
    "doubao-seed-1-6-flash-250615",
    "doubao-seed-1-6-250615",
    "doubao-seed-1-6-thinking-250615",
    "doubao-1-5-pro-32k-250115",
    "doubao-1-5-vision-pro-32k-250115",
    "doubao-1-5-thinking-pro-250415",
]

KIMI_PRESET_MODELS = [
    "kimi-k2.5",
    "kimi-k2-0905-preview",
    "kimi-k2-thinking",
    "moonshot-v1-auto",
    "moonshot-v1-8k-vision-preview",
    "moonshot-v1-32k-vision-preview",
]

MINIMAX_PRESET_MODELS = [
    "MiniMax-M4",
    "MiniMax-M4-Highspeed",
    "MiniMax-M3.1-Flash",
    "MiniMax-M3",
    "MiniMax-M2.7",
    "MiniMax-M2.7-highspeed",
    "MiniMax-M2.5",
    "MiniMax-M2.5-highspeed",
]

MINIMAX_REGION_OPTIONS = [
    ("国内版 (api.minimaxi.com)", "cn"),
    ("海外国际版 (api.minimax.io)", "intl"),
]

DEEPSEEK_EFFORT_OPTIONS = [
    ("关闭思考 (none)", "none"),
    ("开启思考 (enabled)", "enabled"),
    ("低 (low)", "low"),
    ("中 (medium)", "medium"),
    ("高 (high)", "high"),
    ("最高 (max)", "max"),
]

DEEPSEEK_VALID_EFFORTS = {
    "",
    "none",
    "enabled",
    "minimal",
    "low",
    "medium",
    "high",
    "xhigh",
    "max",
}

AGY_PRESET_MODELS = [
    ("gemini-4-neon-high", "Gemini 4 Neon (High)"),
    ("gemini-4-neon-xhigh", "Gemini 4 Neon (XHigh)"),
    ("gemini-4-neon-medium", "Gemini 4 Neon (Medium)"),
    ("gemini-4-neon-low", "Gemini 4 Neon (Low)"),
    ("gemini-4-argon-high", "Gemini 4 Argon (High)"),
    ("gemini-4-argon-medium", "Gemini 4 Argon (Medium)"),
    ("gemini-4-argon-low", "Gemini 4 Argon (Low)"),
    ("gemini-4-hydrogen-high", "Gemini 4 Hydrogen (High)"),
    ("gemini-4-hydrogen-xhigh", "Gemini 4 Hydrogen (XHigh)"),
    ("gemini-4-hydrogen-medium", "Gemini 4 Hydrogen (Medium)"),
    ("gemini-4-hydrogen-low", "Gemini 4 Hydrogen (Low)"),
    ("gemini-pro-orchestrator-neon", "Orchestrator (Neon)"),
    ("gemini-pro-orchestrator-g1-pro", "Orchestrator (Argon)"),
    ("gemini-3.8-flash-high", "Gemini 3.8 Flash (High)"),
    ("gemini-3.8-flash-medium", "Gemini 3.8 Flash (Medium)"),
    ("gemini-3.8-flash-low", "Gemini 3.8 Flash (Low)"),
    ("claude-opus-5-5-high", "Claude Opus 5.5 (High)"),
    ("claude-opus-5-5-medium", "Claude Opus 5.5 (Medium)"),
    ("claude-opus-5-5-low", "Claude Opus 5.5 (Low)"),
    ("claude-sonnet-5-5-high", "Claude Sonnet 5.5 (High)"),
    ("claude-sonnet-5-5-medium", "Claude Sonnet 5.5 (Medium)"),
    ("claude-sonnet-5-5-low", "Claude Sonnet 5.5 (Low)"),
    ("gpt-oss-120b-medium", "GPT-OSS 120B (Medium)"),
]

AGY_EFFORT_ORDER = ["low", "medium", "high", "xhigh", "max", "ultra"]
AGY_EFFORT_LABELS = {
    "low": "低 (Low)",
    "medium": "中 (Medium)",
    "high": "高 (High)",
    "xhigh": "极高 (XHigh)",
    "max": "最高 (Max)",
    "ultra": "极限 (Ultra)",
}

AGY_EFFORT_OPTIONS = [
    ("默认（跟随 agy 设置）", ""),
    ("低 (Low)", "low"),
    ("中 (Medium)", "medium"),
    ("高 (High)", "high"),
    ("极高 (XHigh)", "xhigh"),
    ("最高 (Max)", "max"),
]

CLAUDE_PRESET_MODELS = [
    ("", "默认（跟随 claude 设置）", ["", "low", "medium", "high", "max"]),
    ("sonnet", "Claude Sonnet", ["", "low", "medium", "high", "max"]),
    ("opus", "Claude Opus", ["", "low", "medium", "high", "max"]),
    ("haiku", "Claude Haiku", ["", "low", "medium", "high"]),
    ("best", "Best（自动最强）", ["", "low", "medium", "high", "max"]),
    ("opusplan", "OpusPlan（规划+执行）", ["", "low", "medium", "high", "max"]),
]

CODEX_PRESET_MODELS = [
    ("gpt-6-luna", "GPT-6-Luna", ["low", "medium", "high", "xhigh", "max"]),
    ("gpt-5.6-terra", "GPT-5.6-Terra", ["low", "medium", "high", "xhigh", "max", "ultra"]),
    ("gpt-5.6-luna", "GPT-5.6-Luna", ["low", "medium", "high", "xhigh", "max"]),
    ("gpt-5.4", "GPT-5.4", ["low", "medium", "high", "xhigh"]),
    ("gpt-5.3-codex", "GPT-5.3 Codex", ["low", "medium", "high", "xhigh"]),
    ("o3", "o3", ["low", "medium", "high"]),
    ("o4-mini", "o4-mini", ["low", "medium", "high"]),
]

CODEX_MODELS_CACHE_FILE = DATA_DIR / "codex_models_cache.json"
AGY_MODELS_CACHE_FILE = DATA_DIR / "agy_models_cache.json"
CLAUDE_MODELS_CACHE_FILE = DATA_DIR / "claude_models_cache.json"


_CODEX_ANSI_RE = re.compile(
    r"\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b(?:[@-Z\\-_]|\[[0-?]*[ -/]*[@-~])"
)


def _codex_extract_json(payload: Any) -> Any:
    """Extract the JSON document from Codex CLI stdout, tolerating logs/ANSI prefixes."""
    if isinstance(payload, (dict, list)):
        return payload
    if isinstance(payload, bytes):
        payload = payload.decode("utf-8", errors="replace")
    if not isinstance(payload, str):
        return None
    text = _CODEX_ANSI_RE.sub("", payload).lstrip("\ufeff").strip()
    if not text:
        return None
    try:
        return json.loads(text)
    except Exception:
        pass
    decoder = json.JSONDecoder()
    for idx, ch in enumerate(text):
        if ch not in "{[":
            continue
        try:
            obj, _ = decoder.raw_decode(text[idx:])
        except Exception:
            continue
        if isinstance(obj, dict) and isinstance(obj.get("models"), list):
            return obj
        if isinstance(obj, list) and any(
            isinstance(entry, dict) and (entry.get("slug") or entry.get("id") or entry.get("model"))
            for entry in obj
        ):
            return obj
    return None


def _codex_iso_timestamp(value: Any) -> float:
    """Best-effort parser for Codex's nanosecond ISO timestamps (e.g. 2026-12-15T17:05:11.504014300Z)."""
    if isinstance(value, (int, float)):
        return float(value)
    if not isinstance(value, str):
        return 0.0
    text = value.strip()
    if not text:
        return 0.0
    # Python's fromisoformat only accepts up to microsecond precision.
    text = re.sub(r"(\.\d{6})\d+", r"\1", text)
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        return datetime.fromisoformat(text).timestamp()
    except Exception:
        return 0.0


def _codex_parse_efforts(raw_effs: Any) -> list[str]:
    efforts: list[str] = []
    if isinstance(raw_effs, list):
        for entry in raw_effs:
            if isinstance(entry, dict):
                effort = (
                    entry.get("effort")
                    or entry.get("reasoningEffort")
                    or entry.get("reasoning_effort")
                    or entry.get("id")
                    or ""
                )
            else:
                effort = entry
            effort = str(effort or "").strip().lower()
            if effort and effort not in efforts:
                efforts.append(effort)
    return efforts


def read_codex_cli_defaults() -> tuple[str, str]:
    """Read (default_model, default_reasoning_effort) from ~/.codex/config.toml."""
    default_model = ""
    default_effort = ""
    cfg_toml = Path.home() / ".codex" / "config.toml"
    if cfg_toml.exists():
        try:
            text = cfg_toml.read_text(encoding="utf-8", errors="replace")
            m_model = re.search(r'^\s*model\s*=\s*"([^"]+)"', text, re.MULTILINE)
            if m_model:
                default_model = m_model.group(1).strip()
            m_eff = re.search(
                r'^\s*(?:model_reasoning_effort|reasoning_effort)\s*=\s*"([^"]+)"',
                text,
                re.MULTILINE,
            )
            if m_eff:
                default_effort = m_eff.group(1).strip().lower()
        except Exception:
            pass
    return default_model, default_effort


def get_codex_defaults() -> dict[str, str]:
    """Return Codex CLI configured defaults as a JSON-friendly dict."""
    model, effort = read_codex_cli_defaults()
    return {"model": model, "effort": effort}


def _codex_item_is_hidden(item: dict[str, Any]) -> bool:
    visibility = str(item.get("visibility") or "").strip().lower()
    if visibility in ("hide", "hidden"):
        return True
    hidden = item.get("hidden")
    if isinstance(hidden, str):
        hidden = hidden.strip().lower() in ("1", "true", "yes")
    if hidden:
        return True
    return item.get("visible") is False


def parse_codex_models_payload(
    payload: Any,
    *,
    default_model: str = "",
    include_hidden: bool = False,
) -> list[dict[str, Any]]:
    """Normalize Codex `debug models` / models_cache.json entries into UI presets.

    Handles both the CLI's snake_case cache schema (`slug`, `display_name`,
    `supported_reasoning_levels`) and the app-server style camelCase schema.
    """
    obj = _codex_extract_json(payload)
    if isinstance(obj, dict):
        raw_models = obj.get("models")
        if not isinstance(raw_models, list):
            return []
    elif isinstance(obj, list):
        raw_models = obj
    else:
        return []

    default_slug = (default_model or "").strip()
    result: list[dict[str, Any]] = []
    seen: set[str] = set()
    for item in raw_models:
        if not isinstance(item, dict):
            continue
        slug = ""
        for key in ("slug", "id", "model", "model_slug"):
            value = item.get(key)
            if isinstance(value, str) and value.strip():
                slug = value.strip()
                break
        if not slug or slug in seen:
            continue
        if _codex_item_is_hidden(item) and not include_hidden and slug != default_slug:
            continue
        label = ""
        for key in ("display_name", "displayName", "label", "name"):
            value = item.get(key)
            if isinstance(value, str) and value.strip():
                label = value.strip()
                break
        raw_efforts = (
            item.get("supported_reasoning_levels")
            or item.get("supportedReasoningEfforts")
            or item.get("reasoning_efforts")
            or item.get("supported_reasoning_efforts")
            or item.get("efforts")
            or []
        )
        efforts = _codex_parse_efforts(raw_efforts)
        default_eff = str(
            item.get("default_reasoning_level")
            or item.get("default_reasoning_effort")
            or item.get("defaultReasoningEffort")
            or item.get("default_effort")
            or ""
        ).strip().lower()
        if default_eff and efforts and default_eff not in efforts:
            efforts.append(default_eff)
        entry: dict[str, Any] = {
            "id": slug,
            "label": label or slug,
            "efforts": efforts,
        }
        if default_eff:
            entry["default_effort"] = default_eff
        result.append(entry)
        seen.add(slug)
    return result


def _load_codex_models_file(
    path: Path,
    *,
    default_model: str = "",
    include_hidden: bool = False,
) -> tuple[list[dict[str, Any]], float]:
    try:
        raw = json.loads(path.read_text(encoding="utf-8", errors="replace"))
        fetched_at = _codex_iso_timestamp(raw.get("fetched_at")) if isinstance(raw, dict) else 0.0
        models = parse_codex_models_payload(
            raw,
            default_model=default_model,
            include_hidden=include_hidden,
        )
        if fetched_at <= 0:
            try:
                fetched_at = path.stat().st_mtime
            except OSError:
                fetched_at = 0.0
        return models, fetched_at
    except Exception as e:
        log.warning(f"读取 Codex 模型缓存失败（{path}）: {e}")
        return [], 0.0


def load_codex_models(
    prefetched_models: list[dict[str, Any]] | None = None,
    *,
    include_presets_fallback: bool = False,
) -> list[dict[str, Any]]:
    """Return the freshest Codex catalog from the app snapshot or ~/.codex/models_cache.json."""
    codex_dir = Path.home() / ".codex"
    default_model, _ = read_codex_cli_defaults()

    sources: list[tuple[float, int, list[dict[str, Any]]]] = []
    for priority, source_path in (
        (0, codex_dir / "models_cache.json"),
        (1, CODEX_MODELS_CACHE_FILE),
    ):
        try:
            exists = source_path.is_file()
        except OSError:
            exists = False
        if not exists:
            continue
        models, fetched_at = _load_codex_models_file(source_path, default_model=default_model)
        if models:
            sources.append((fetched_at, priority, models))

    selected: list[dict[str, Any]] = []
    if prefetched_models:
        selected = prefetched_models
    elif sources:
        # Newest catalog wins; on identical timestamps prefer the app's online snapshot.
        sources.sort(key=lambda item: (item[0], item[1]))
        selected = sources[-1][2]

    if not selected and not include_presets_fallback:
        return []

    result: list[dict[str, Any]] = []
    seen: set[str] = set()

    for item in selected:
        if not isinstance(item, dict):
            continue
        model_id = str(item.get("id") or "").strip()
        if not model_id or model_id in seen:
            continue
        efforts: list[str] = []
        for ef in item.get("efforts") or []:
            ef_clean = str(ef or "").strip().lower()
            if ef_clean and ef_clean not in efforts:
                efforts.append(ef_clean)
        entry: dict[str, Any] = {
            "id": model_id,
            "label": str(item.get("label") or model_id).strip() or model_id,
            "efforts": efforts,
        }
        default_eff = str(item.get("default_effort") or "").strip().lower()
        if default_eff:
            entry["default_effort"] = default_eff
        result.append(entry)
        seen.add(model_id)

    if not result and include_presets_fallback:
        for mid, lbl, effs in CODEX_PRESET_MODELS:
            if mid and mid not in seen:
                result.append({"id": mid, "label": lbl, "efforts": [e for e in effs if e]})
                seen.add(mid)
    return result


def save_codex_models_snapshot(models: list[dict[str, Any]]) -> None:
    """Persist an online-fetched Codex catalog so it survives page reloads/app restarts."""
    cleaned: list[dict[str, Any]] = []
    for item in models or []:
        if not isinstance(item, dict):
            continue
        model_id = str(item.get("id") or "").strip()
        if not model_id:
            continue
        label = str(item.get("label") or model_id).strip() or model_id
        efforts: list[str] = []
        for effort in item.get("efforts") or []:
            ef_clean = str(effort or "").strip().lower()
            if ef_clean and ef_clean not in efforts:
                efforts.append(ef_clean)
        entry: dict[str, Any] = {"id": model_id, "label": label, "efforts": efforts}
        default_eff = str(item.get("default_effort") or "").strip().lower()
        if default_eff:
            entry["default_effort"] = default_eff
        cleaned.append(entry)
    if not cleaned:
        return
    payload = {
        "fetched_at": datetime.now(timezone.utc).isoformat(timespec="microseconds").replace("+00:00", "Z"),
        "source": "codex debug models",
        "models": cleaned,
    }
    try:
        CODEX_MODELS_CACHE_FILE.parent.mkdir(parents=True, exist_ok=True)
        tmp_file = CODEX_MODELS_CACHE_FILE.with_name(f".{CODEX_MODELS_CACHE_FILE.name}.tmp")
        tmp_file.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        tmp_file.replace(CODEX_MODELS_CACHE_FILE)
    except Exception as e:
        log.warning(f"写入 Codex 模型列表快照失败: {e}")


def parse_claude_models_payload(payload: Any) -> list[dict[str, Any]]:
    """Parse Claude Code stream-json control_response/initialize payload into live model list."""
    obj: Any = payload
    if isinstance(payload, bytes):
        payload = payload.decode("utf-8", errors="replace")
    if isinstance(payload, str):
        text = _CODEX_ANSI_RE.sub("", payload).strip()
        if not text:
            return []
        parsed_obj: Any = None
        for line in text.splitlines():
            ln = line.strip()
            if not ln or not (ln.startswith("{") or ln.startswith("[")):
                continue
            try:
                cand = json.loads(ln)
            except Exception:
                continue
            if isinstance(cand, dict):
                if cand.get("type") == "control_response" and isinstance(cand.get("response"), dict):
                    resp = cand["response"]
                    inner = resp.get("response") if isinstance(resp.get("response"), dict) else resp
                    if isinstance(inner, dict) and (
                        isinstance(inner.get("models"), list) or isinstance(inner.get("availableModels"), list)
                    ):
                        parsed_obj = inner
                        break
                if isinstance(cand.get("models"), list) or isinstance(cand.get("availableModels"), list):
                    parsed_obj = cand
                    break
            elif isinstance(cand, list):
                parsed_obj = cand
                break
        if parsed_obj is None:
            try:
                parsed_obj = json.loads(text)
            except Exception:
                return []
        obj = parsed_obj

    if isinstance(obj, dict):
        if obj.get("type") == "control_response" and isinstance(obj.get("response"), dict):
            resp = obj["response"]
            obj = resp.get("response") if isinstance(resp.get("response"), dict) else resp
        raw_models = obj.get("models") or obj.get("availableModels") or []
    elif isinstance(obj, list):
        raw_models = obj
    else:
        return []

    if not isinstance(raw_models, list):
        return []

    result: list[dict[str, Any]] = []
    seen: set[str] = set()
    for item in raw_models:
        if not isinstance(item, dict):
            continue
        model_id = ""
        for k in ("value", "id", "model", "slug"):
            v = item.get(k)
            if isinstance(v, str) and v.strip():
                model_id = v.strip()
                break
        if not model_id or model_id in seen:
            continue
        label = ""
        for k in ("displayName", "display_name", "label", "name"):
            v = item.get(k)
            if isinstance(v, str) and v.strip():
                label = v.strip()
                break

        supports_effort = item.get("supportsEffort")
        if supports_effort is None:
            supports_effort = item.get("supports_effort")

        efforts: list[str] = []
        if supports_effort is not False:
            raw_effs = (
                item.get("supportedEffortLevels")
                or item.get("supported_effort_levels")
                or item.get("efforts")
                or []
            )
            if isinstance(raw_effs, list):
                for entry in raw_effs:
                    ef = entry.get("effort") or entry.get("id") or "" if isinstance(entry, dict) else entry
                    ef_s = str(ef or "").strip().lower()
                    if ef_s and ef_s not in efforts:
                        efforts.append(ef_s)

        result.append(
            {
                "id": model_id,
                "label": label or model_id,
                "efforts": efforts,
            }
        )
        seen.add(model_id)
    return result


def save_claude_models_snapshot(models: list[dict[str, Any]]) -> None:
    cleaned: list[dict[str, Any]] = []
    for item in models or []:
        if not isinstance(item, dict):
            continue
        model_id = str(item.get("id") or "").strip()
        if not model_id:
            continue
        label = str(item.get("label") or model_id).strip() or model_id
        efforts = [
            str(e or "").strip().lower()
            for e in (item.get("efforts") or [])
            if str(e or "").strip()
        ]
        cleaned.append({"id": model_id, "label": label, "efforts": efforts})
    if not cleaned:
        return
    payload = {
        "fetched_at": datetime.now(timezone.utc).isoformat(timespec="microseconds").replace("+00:00", "Z"),
        "source": "claude stream-json initialize",
        "models": cleaned,
    }
    try:
        CLAUDE_MODELS_CACHE_FILE.parent.mkdir(parents=True, exist_ok=True)
        tmp_file = CLAUDE_MODELS_CACHE_FILE.with_name(f".{CLAUDE_MODELS_CACHE_FILE.name}.tmp")
        tmp_file.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        tmp_file.replace(CLAUDE_MODELS_CACHE_FILE)
    except Exception as e:
        log.warning(f"写入 Claude 模型列表快照失败: {e}")


def load_claude_models(prefetched_models: list[dict[str, Any]] | None = None) -> list[dict[str, Any]]:
    if prefetched_models is not None:
        return list(prefetched_models)
    try:
        if not CLAUDE_MODELS_CACHE_FILE.is_file():
            return []
        raw = json.loads(CLAUDE_MODELS_CACHE_FILE.read_text(encoding="utf-8", errors="replace"))
        return parse_claude_models_payload(raw)
    except Exception as e:
        log.warning(f"读取 Claude 模型缓存失败: {e}")
        return []

AI_PROVIDERS = [
    "DeepSeek API",
    "Antigravity (Gemini)",
    "Codex (ChatGPT)",
    "千问 API",
    "智谱 API",
    "豆包 API",
    "Kimi API",
    "MiniMax API",
    "Claude Code (Claude)",
    "自定义 API",
]

# 每个 AI 模型接口的元数据（单点维护：未来在 AI_PROVIDERS 新增接口时，
# 即使不手动补写元数据，新手引导教程与设置页也会自动发现并展示新接口）
AI_PROVIDER_META: dict[str, dict[str, Any]] = {
    "DeepSeek API": {
        "id": "deepseek",
        "badge": "API 直连",
        "tagline": "官方直连接口，支持深度思考与高性价比批量作答",
        "auth_type": "api_key",
        "key_field": "deepseek_api_key",
        "key_label": "API Key",
        "key_placeholder": "sk-...",
        "model_field": "deepseek_model",
    },
    "Antigravity (Gemini)": {
        "id": "agy",
        "badge": "账号授权",
        "tagline": "支持 Gemini / Claude 旗舰模型，推理与手势识图表现强劲",
        "auth_type": "cli_auth",
        "cli_target": "agy",
    },
    "Codex (ChatGPT)": {
        "id": "codex",
        "badge": "账号授权",
        "tagline": "OpenAI ChatGPT / GPT / o3 系列，全学科综合正确率高",
        "auth_type": "cli_auth",
        "cli_target": "codex",
    },
    "千问 API": {
        "id": "qwen",
        "badge": "API 直连",
        "tagline": "阿里云百炼通义千问（Qwen / QwQ / VL），中文理解与视觉识图均衡",
        "auth_type": "api_key",
        "key_field": "qwen_api_key",
        "key_label": "API Key",
        "key_placeholder": "sk-...",
        "model_field": "qwen_model",
    },
    "智谱 API": {
        "id": "zhipu",
        "badge": "API 直连",
        "tagline": "智谱 BigModel GLM 系列（GLM-4.5 / 4V / Z1），支持识图与推理",
        "auth_type": "api_key",
        "key_field": "zhipu_api_key",
        "key_label": "API Key",
        "key_placeholder": "填写智谱 API Key",
        "model_field": "zhipu_model",
    },
    "豆包 API": {
        "id": "doubao",
        "badge": "API 直连",
        "tagline": "字节火山方舟豆包（Doubao Seed / Vision），高速高并发直连",
        "auth_type": "api_key",
        "key_field": "doubao_api_key",
        "key_label": "API Key",
        "key_placeholder": "填写火山方舟 API Key",
        "model_field": "doubao_model",
    },
    "Kimi API": {
        "id": "kimi",
        "badge": "API 直连",
        "tagline": "月之暗面 Moonshot Kimi（K2 / K2.5 / Vision），长题干与多模态出色",
        "auth_type": "api_key",
        "key_field": "kimi_api_key",
        "key_label": "API Key",
        "key_placeholder": "sk-...",
        "model_field": "kimi_model",
    },
    "MiniMax API": {
        "id": "minimax",
        "badge": "API 直连",
        "tagline": "MiniMax 官方接口（支持国内/海外节点切换，M2.5 / M2.7 / M3 / M4 系列）",
        "auth_type": "api_key",
        "key_field": "minimax_api_key",
        "key_label": "API Key",
        "key_placeholder": "填写 MiniMax API Key",
        "model_field": "minimax_model",
    },
    "Claude Code (Claude)": {
        "id": "claude",
        "badge": "账号授权",
        "tagline": "Anthropic Claude 系列，擅长复杂逻辑与长题干精准理解",
        "auth_type": "cli_auth",
        "cli_target": "claude",
    },
    "自定义 API": {
        "id": "custom",
        "badge": "OpenAI 兼容",
        "tagline": "自定义 OpenAI 兼容接口（Base URL / API Key / 模型名），适配中转站、OpenRouter、Ollama 等",
        "auth_type": "api_key",
        "key_field": "custom_api_key",
        "key_label": "API Key",
        "key_placeholder": "sk-...",
        "model_field": "custom_model",
    },
}

AI_PROVIDER_ALIASES = {
    "Antigravity (agy)": "Antigravity (Gemini)",
    "Claude Code (claude)": "Claude Code (Claude)",
    "Codex (codex)": "Codex (ChatGPT)",
    "Qwen API": "千问 API",
    "通义千问 API": "千问 API",
    "Zhipu API": "智谱 API",
    "智谱AI API": "智谱 API",
    "Doubao API": "豆包 API",
    "Moonshot API": "Kimi API",
    "MiniMax": "MiniMax API",
    "minimax": "MiniMax API",
    "MiniMaxAPI": "MiniMax API",
}

CLI_SOURCE_OPTIONS = [
    ("自动（优先系统，其次内置）", "auto"),
    ("系统已安装 CLI", "system"),
    ("软件内置 CLI (tools)", "portable"),
    ("自定义路径", "custom"),
]

DEFAULT_CONFIG: dict[str, Any] = {
    "onboarding_completed": False,
    "browser_muted": True,
    "browser_muted_default_migrated": True,
    "cx_username": "",
    "cx_password": "",
    "saved_accounts": [],
    "last_login_username": "",
    "auto_login": True,
    "sign_locations": [],
    # Keep the existing Mica appearance until the user chooses Acrylic.
    "ui_material": "mica",
    # Desktop browser viewport adaptive zoom (Windows WebView2 / macOS WKWebView only)
    "browser_zoom_mode": "auto",
    "browser_zoom_percent": 100,
    "browser_viewport_preset": "standard",
    "wallpaper_enabled": False,
    "wallpaper_source": "we",
    "wallpaper_custom": "",
    "wallpaper_id": "",
    "wallpaper_fit": "cover",
    "wallpaper_scrim": 22,
    "wallpaper_blur": 0,
    "wallpaper_fps": 30,
    "wallpaper_pos_x": 50,
    "wallpaper_pos_y": 50,
    "wallpaper_pause_on_task": True,
    "ai_provider": "DeepSeek API",
    # DeepSeek API
    "deepseek_api_key": "",
    "deepseek_model": "deepseek-chat",
    "deepseek_reasoning_effort": "medium",
    # 千问 API (阿里云百炼 DashScope)
    "qwen_api_key": "",
    "qwen_model": "qwen-plus",
    "qwen_reasoning_effort": "medium",
    # 智谱 API (BigModel)
    "zhipu_api_key": "",
    "zhipu_model": "glm-4.5-flash",
    "zhipu_reasoning_effort": "medium",
    # 豆包 API (火山方舟 Ark)
    "doubao_api_key": "",
    "doubao_model": "doubao-seed-1-6-flash-250615",
    "doubao_reasoning_effort": "medium",
    # Kimi API (Moonshot AI)
    "kimi_api_key": "",
    "kimi_model": "kimi-k2.5",
    "kimi_reasoning_effort": "medium",
    # MiniMax API (国内 api.minimaxi.com / 海外国际版 api.minimax.io)
    "minimax_region": "cn",
    "minimax_api_key": "",
    "minimax_model": "MiniMax-M4",
    "minimax_reasoning_effort": "medium",
    # 自定义 OpenAI 兼容 API（OpenAI-Compatible 开源规范）
    "custom_base_url": "",
    "custom_api_key": "",
    "custom_model": "",
    "custom_reasoning_effort": "medium",
    "custom_vision": True,
    # 账号授权型 CLI 调用接口（不内置二进制，支持手动切换系统已安装/软件内置/自定义路径）
    "agy_source": "auto",
    "agy_path": "agy",
    "agy_model": "",
    "agy_effort": "high",
    "claude_source": "auto",
    "claude_path": "claude",
    "claude_model": "",
    "claude_effort": "",
    "codex_source": "auto",
    "codex_path": "codex",
    "codex_model": "",
    "codex_effort": "",
}

_cfg_lock = threading.RLock()
_cached_agy_models: list[tuple[str, str]] = []


def save_agy_models_snapshot(model_pairs: list[tuple[str, str]]) -> None:
    """Persist live-fetched Antigravity models so logged-in sessions survive restarts."""
    cleaned = [
        {"id": str(m).strip(), "label": str(lbl).strip() or str(m).strip()}
        for m, lbl in (model_pairs or [])
        if str(m).strip()
    ]
    if not cleaned:
        return
    payload = {
        "fetched_at": datetime.now(timezone.utc).isoformat(timespec="microseconds").replace("+00:00", "Z"),
        "source": "agy models",
        "models": cleaned,
    }
    try:
        AGY_MODELS_CACHE_FILE.parent.mkdir(parents=True, exist_ok=True)
        tmp_file = AGY_MODELS_CACHE_FILE.with_name(f".{AGY_MODELS_CACHE_FILE.name}.tmp")
        tmp_file.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        tmp_file.replace(AGY_MODELS_CACHE_FILE)
    except Exception as e:
        log.warning(f"写入 Antigravity 模型列表快照失败: {e}")


def load_agy_models_snapshot() -> list[tuple[str, str]]:
    try:
        if not AGY_MODELS_CACHE_FILE.is_file():
            return []
        raw = json.loads(AGY_MODELS_CACHE_FILE.read_text(encoding="utf-8", errors="replace"))
        items = raw.get("models") if isinstance(raw, dict) else []
        out: list[tuple[str, str]] = []
        for entry in items or []:
            if isinstance(entry, dict) and entry.get("id"):
                mid = str(entry["id"]).strip()
                lbl = str(entry.get("label") or mid).strip()
                if mid:
                    out.append((mid, lbl))
        return out
    except Exception as e:
        log.warning(f"读取 Antigravity 模型缓存失败: {e}")
        return []


def set_cached_agy_models(model_pairs: list[tuple[str, str]]) -> None:
    """Cache the latest live Antigravity model list."""
    global _cached_agy_models
    cleaned = [(str(m).strip(), str(lbl).strip()) for m, lbl in (model_pairs or []) if str(m).strip()]
    if cleaned:
        with _cfg_lock:
            _cached_agy_models = cleaned
        save_agy_models_snapshot(cleaned)


def get_cached_agy_models() -> list[tuple[str, str]]:
    global _cached_agy_models
    with _cfg_lock:
        if _cached_agy_models:
            return list(_cached_agy_models)
    loaded = load_agy_models_snapshot()
    if loaded:
        with _cfg_lock:
            _cached_agy_models = loaded
    return loaded


def pick_random_agy_gemini_model(
    exclude_model: str = "",
    preferred_effort: str = "",
    model_pairs: list[tuple[str, str]] | None = None,
) -> tuple[str, str]:
    """Randomly select a Gemini model (and effort) from available Antigravity models."""
    pairs = list(model_pairs) if model_pairs else get_cached_agy_models()
    order, groups = group_agy_models(pairs)

    def _is_gemini_base(bid: str) -> bool:
        lbl = str((groups.get(bid) or {}).get("label") or "")
        low_id = bid.lower()
        low_lbl = lbl.lower()
        return ("gemini" in low_id or "gemini" in low_lbl) and "orchestrator" not in low_id and "orchestrator" not in low_lbl

    gemini_bases = [bid for bid in order if _is_gemini_base(bid)]
    if not gemini_bases:
        gemini_bases = [bid for bid in order if "gemini" in bid.lower()]
    if not gemini_bases:
        gemini_bases = list(order)
    if not gemini_bases:
        return AGY_PRESET_MODELS[0][0], "high"

    cur_base, _, cur_emb_eff = split_agy_model_id(exclude_model)
    candidates = [b for b in gemini_bases if b != cur_base] if len(gemini_bases) > 1 else gemini_bases
    chosen_base = random.choice(candidates)
    efforts_map: dict[str, str] = dict((groups.get(chosen_base) or {}).get("efforts") or {})

    pref = (preferred_effort or cur_emb_eff or "").strip().lower()
    if pref and pref in efforts_map:
        return efforts_map[pref], pref
    for fb in ("high", "medium", "low"):
        if fb in efforts_map:
            return efforts_map[fb], fb
    if "" in efforts_map:
        return efforts_map[""], ""
    if efforts_map:
        first_ef = next(iter(efforts_map.keys()))
        return efforts_map[first_ef], first_ef
    return chosen_base, pref


def rotate_agy_gemini_model_after_call(current_config: dict[str, Any]) -> dict[str, Any]:
    """Kept for backward compatibility; Gemini model is only randomized once on first setup, never rotated after calls."""
    return current_config


def split_agy_model_id(model_id: str, label: str = "") -> tuple[str, str, str]:
    """Split suffixed model ID (e.g. gemini-4-neon-high) into (base_id, base_label, effort)."""
    mid = (model_id or "").strip()
    lbl = (label or "").strip()
    m = re.match(r"^(.*?)-(low|medium|high|xhigh|max)$", mid, re.IGNORECASE)
    if m:
        base_id = m.group(1)
        effort = m.group(2).lower()
        if lbl:
            base_label = re.sub(
                r"\s*\((?:low|medium|high|xhigh|max)\)\s*$", "", lbl, flags=re.IGNORECASE
            ).strip()
        else:
            base_label = base_id
        return base_id, base_label or base_id, effort
    return mid, lbl or mid, ""


def group_agy_models(model_pairs: list[tuple[str, str]]) -> tuple[list[str], dict[str, dict[str, Any]]]:
    """Group agy model pairs by base model id."""
    order: list[str] = []
    groups: dict[str, dict[str, Any]] = {}
    for mid, label in model_pairs:
        mid = (mid or "").strip()
        if not mid:
            continue
        base_id, base_label, effort = split_agy_model_id(mid, label)
        if base_id not in groups:
            order.append(base_id)
            groups[base_id] = {"label": base_label, "efforts": {}}
        groups[base_id]["efforts"][effort] = mid

    for base_id in order:
        raw_efforts = groups[base_id]["efforts"]
        sorted_efforts: dict[str, str] = {}
        for ef in AGY_EFFORT_ORDER:
            if ef in raw_efforts:
                sorted_efforts[ef] = raw_efforts[ef]
        for ef, full_id in raw_efforts.items():
            if ef not in sorted_efforts:
                sorted_efforts[ef] = full_id
        groups[base_id]["efforts"] = sorted_efforts
    return order, groups


def _normalize_accounts_config(cfg: dict[str, Any]) -> dict[str, Any]:
    """Normalize saved_accounts list and migrate legacy cx_username/cx_password automatically."""
    raw_list = cfg.get("saved_accounts")
    accounts: list[dict[str, str]] = []
    seen: set[str] = set()
    if isinstance(raw_list, list):
        for item in raw_list:
            if not isinstance(item, dict):
                continue
            u = str(item.get("username") or "").strip()
            p = str(item.get("password") or "").strip()
            r = str(item.get("remark") or "").strip()
            if not u or u in seen:
                continue
            seen.add(u)
            accounts.append({"username": u, "password": p, "remark": r})

    legacy_u = str(cfg.get("cx_username") or "").strip()
    legacy_p = str(cfg.get("cx_password") or "").strip()
    if legacy_u and legacy_p and legacy_u not in seen:
        accounts.insert(0, {"username": legacy_u, "password": legacy_p, "remark": ""})
        seen.add(legacy_u)

    last_u = str(cfg.get("last_login_username") or "").strip()
    if not last_u and legacy_u:
        last_u = legacy_u
    if last_u and last_u not in seen and accounts:
        # Keep last_u if it's still stored in cx_username, otherwise leave empty
        if last_u != legacy_u:
            last_u = ""

    cfg["saved_accounts"] = accounts
    cfg["last_login_username"] = last_u
    return cfg


def get_auto_login_credentials(cfg: dict[str, Any]) -> tuple[str, str]:
    """Return (username, password) for auto-login, prioritizing last_login_username."""
    accounts = cfg.get("saved_accounts") or []
    last_u = str(cfg.get("last_login_username") or "").strip()
    if last_u:
        for item in accounts:
            if isinstance(item, dict) and str(item.get("username") or "").strip() == last_u:
                pwd = str(item.get("password") or "").strip()
                if pwd:
                    return last_u, pwd
    u = str(cfg.get("cx_username") or "").strip()
    p = str(cfg.get("cx_password") or "").strip()
    if u and p:
        return u, p
    for item in accounts:
        if isinstance(item, dict):
            iu = str(item.get("username") or "").strip()
            ip = str(item.get("password") or "").strip()
            if iu and ip:
                return iu, ip
    return "", ""


def _normalize_ai_provider(val: Any) -> str:
    p = str(val or "").strip()
    p = AI_PROVIDER_ALIASES.get(p, p)
    return p if p in AI_PROVIDERS else "DeepSeek API"


def _normalize_ai_defaults(cfg: dict[str, Any]) -> dict[str, Any]:
    """Preserve real configured effort values (including empty string when unsupported or unset)."""
    for eff_key in (
        "deepseek_reasoning_effort",
        "qwen_reasoning_effort",
        "zhipu_reasoning_effort",
        "doubao_reasoning_effort",
        "kimi_reasoning_effort",
        "minimax_reasoning_effort",
        "custom_reasoning_effort",
    ):
        ef = str(cfg.get(eff_key) or "").strip().lower()
        cfg[eff_key] = ef if ef in DEEPSEEK_VALID_EFFORTS else ""
    reg = str(cfg.get("minimax_region") or "cn").strip().lower()
    cfg["minimax_region"] = "intl" if reg in ("intl", "global", "overseas", "io") else "cn"
    return cfg


def _normalize_appearance_config(cfg: dict[str, Any]) -> dict[str, Any]:
    if cfg.get("ui_material") not in ("mica", "acrylic"):
        cfg["ui_material"] = "mica"
    if cfg.get("browser_zoom_mode") not in ("auto", "manual"):
        cfg["browser_zoom_mode"] = "auto"
    raw_vp_preset = str(cfg.get("browser_viewport_preset") or "standard").strip().lower()
    if raw_vp_preset in ("compact", "spacious"):
        cfg["browser_viewport_preset"] = "compact"
    else:
        cfg["browser_viewport_preset"] = "standard"
    try:
        cfg["browser_zoom_percent"] = max(50, min(150, int(round(float(cfg.get("browser_zoom_percent", 100))))))
    except (TypeError, ValueError, OverflowError):
        cfg["browser_zoom_percent"] = 100
    if cfg.get("wallpaper_source") not in ("we", "custom"):
        cfg["wallpaper_source"] = "we"
    if cfg.get("wallpaper_fit") not in ("cover", "contain", "stretch"):
        cfg["wallpaper_fit"] = "cover"
    for key, lo, hi in (
        ("wallpaper_scrim", 0, 90), ("wallpaper_blur", 0, 30),
        ("wallpaper_fps", 10, 60), ("wallpaper_pos_x", 0, 100),
        ("wallpaper_pos_y", 0, 100),
    ):
        try:
            cfg[key] = max(lo, min(hi, int(float(cfg[key]))))
        except (TypeError, ValueError, OverflowError):
            cfg[key] = DEFAULT_CONFIG[key]
    return cfg


def load_config() -> dict[str, Any]:
    with _cfg_lock:
        if CONFIG_FILE.exists():
            try:
                cfg = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
                if isinstance(cfg, dict):
                    merged = {**DEFAULT_CONFIG, **{k: v for k, v in cfg.items() if k in DEFAULT_CONFIG}}
                    migrated_mute = False
                    if not cfg.get("browser_muted_default_migrated"):
                        merged["browser_muted"] = True
                        merged["browser_muted_default_migrated"] = True
                        migrated_mute = True
                    needs_persist_agy = False
                    merged["auto_login"] = True
                    merged["ai_provider"] = _normalize_ai_provider(merged.get("ai_provider"))
                    normalized = _normalize_appearance_config(_normalize_ai_defaults(_normalize_accounts_config(merged)))
                    if migrated_mute or needs_persist_agy:
                        try:
                            CONFIG_FILE.write_text(
                                json.dumps(normalized, indent=2, ensure_ascii=False), encoding="utf-8"
                            )
                        except Exception:
                            pass
                    return normalized
            except Exception as e:
                log.warning(f"读取 config.json 失败，已使用默认配置: {e}")
        normalized_default = _normalize_ai_defaults(_normalize_accounts_config(DEFAULT_CONFIG.copy()))
        try:
            CONFIG_FILE.write_text(
                json.dumps(normalized_default, indent=2, ensure_ascii=False), encoding="utf-8"
            )
        except Exception:
            pass
        return normalized_default


def save_config(cfg: dict[str, Any]) -> dict[str, Any]:
    filtered = {k: v for k, v in (cfg or {}).items() if k in DEFAULT_CONFIG}
    with _cfg_lock:
        # Appearance and AI settings save independently. Merge under one lock so
        # a partial update cannot reset accounts, API keys or another setting.
        merged = {**load_config(), **filtered}
        merged["auto_login"] = True
        merged["ai_provider"] = _normalize_ai_provider(merged.get("ai_provider"))
        merged = _normalize_appearance_config(_normalize_ai_defaults(_normalize_accounts_config(merged)))
        CONFIG_FILE.write_text(
            json.dumps(merged, indent=2, ensure_ascii=False), encoding="utf-8"
        )
    return merged


def upsert_saved_account(username: str, password: str, remark: str = "") -> dict[str, Any]:
    u = (username or "").strip()
    p = (password or "").strip()
    r = (remark or "").strip()
    if not u or not p:
        raise ValueError("账号和密码均不能为空")
    cfg = load_config()
    accounts: list[dict[str, str]] = list(cfg.get("saved_accounts") or [])
    updated = False
    for item in accounts:
        if item.get("username") == u:
            item["password"] = p
            item["remark"] = r
            updated = True
            break
    if not updated:
        accounts.append({"username": u, "password": p, "remark": r})
    cfg["saved_accounts"] = accounts
    if cfg.get("cx_username") == u:
        cfg["cx_password"] = p
    return save_config(cfg)


def delete_saved_account(username: str) -> dict[str, Any]:
    u = (username or "").strip()
    cfg = load_config()
    accounts = [a for a in (cfg.get("saved_accounts") or []) if a.get("username") != u]
    cfg["saved_accounts"] = accounts
    if cfg.get("last_login_username") == u:
        cfg["last_login_username"] = accounts[0]["username"] if accounts else ""
    if cfg.get("cx_username") == u:
        cfg["cx_username"] = accounts[0]["username"] if accounts else ""
        cfg["cx_password"] = accounts[0]["password"] if accounts else ""
    return save_config(cfg)


def set_last_login_account(username: str, password: str = "") -> dict[str, Any]:
    u = (username or "").strip()
    p = (password or "").strip()
    cfg = load_config()
    if u:
        cfg["last_login_username"] = u
        cfg["cx_username"] = u
        if p:
            cfg["cx_password"] = p
        else:
            for item in cfg.get("saved_accounts") or []:
                if item.get("username") == u and item.get("password"):
                    cfg["cx_password"] = item["password"]
                    break
    return save_config(cfg)


def _normalize_sign_locations(raw_list: Any) -> list[dict[str, str]]:
    out: list[dict[str, str]] = []
    seen_ids: set[str] = set()
    if isinstance(raw_list, list):
        for idx, item in enumerate(raw_list):
            if not isinstance(item, dict):
                continue
            remark = str(item.get("remark") or "").strip()
            name = str(item.get("name") or "").strip()
            coords = str(item.get("coords") or "").strip().replace("，", ",")
            if not (remark or name or coords):
                continue
            lid = str(item.get("id") or f"loc_{idx + 1}").strip()
            while lid in seen_ids:
                lid = f"{lid}_x"
            seen_ids.add(lid)
            out.append({"id": lid, "remark": remark, "name": name, "coords": coords})
    return out


def upsert_sign_location(loc_id: str, remark: str, name: str, coords: str) -> dict[str, Any]:
    import time as _time

    r = (remark or "").strip()
    n = (name or "").strip()
    c = (coords or "").strip().replace("，", ",").replace(" ", "")
    if not n:
        raise ValueError("请填写老师可见的「位置名称」")
    if not c or "," not in c:
        raise ValueError("请填写或通过百度地图选取「位置坐标」")
    cfg = load_config()
    locs = _normalize_sign_locations(cfg.get("sign_locations"))
    lid = (loc_id or "").strip()
    updated = False
    if lid:
        for item in locs:
            if item["id"] == lid:
                item["remark"] = r
                item["name"] = n
                item["coords"] = c
                updated = True
                break
    if not updated:
        lid = lid or f"loc_{int(_time.time() * 1000)}"
        locs.append({"id": lid, "remark": r, "name": n, "coords": c})
    cfg["sign_locations"] = locs
    return save_config(cfg)


def delete_sign_location(loc_id: str) -> dict[str, Any]:
    lid = (loc_id or "").strip()
    cfg = load_config()
    locs = [x for x in _normalize_sign_locations(cfg.get("sign_locations")) if x["id"] != lid]
    cfg["sign_locations"] = locs
    return save_config(cfg)


_sign_history_lock = threading.Lock()
SIGN_HISTORY_MAX_ITEMS = 500


def load_sign_history() -> list[dict[str, Any]]:
    """Load persisted sign-in history records (newest first)."""
    with _sign_history_lock:
        if not SIGN_HISTORY_FILE.exists():
            return []
        try:
            raw = json.loads(SIGN_HISTORY_FILE.read_text(encoding="utf-8"))
            if isinstance(raw, list):
                return [item for item in raw if isinstance(item, dict)]
        except Exception as e:
            log.warning(f"读取签到历史失败: {e}")
        return []


def append_sign_history(
    course_name: str,
    sign_type: str,
    sign_type_label: str,
    class_name: str = "",
    course_id: str = "",
    active_id: str = "",
    username: str = "",
    has_location: bool = False,
    location_remark: str = "",
    location_name: str = "",
    message: str = "",
) -> list[dict[str, Any]]:
    """Append a successful sign-in record (newest first), persist atomically, and return full list."""
    import time as _time

    now_ts = _time.time()
    rec: dict[str, Any] = {
        "id": f"sh_{int(now_ts * 1000)}",
        "courseName": (course_name or "").strip() or "未知科目",
        "className": (class_name or "").strip(),
        "courseId": (course_id or "").strip(),
        "activeId": (active_id or "").strip(),
        "username": (username or "").strip(),
        "signTime": _time.strftime("%Y-%m-%d %H:%M:%S", _time.localtime(now_ts)),
        "ts": now_ts,
        "signType": (sign_type or "").strip(),
        "signTypeLabel": (sign_type_label or "").strip() or "签到",
        "hasLocation": bool(has_location or (location_remark or "").strip() or (location_name or "").strip()),
        "locationRemark": (location_remark or "").strip(),
        "locationName": (location_name or "").strip(),
        "message": (message or "").strip(),
    }
    with _sign_history_lock:
        items: list[dict[str, Any]] = []
        if SIGN_HISTORY_FILE.exists():
            try:
                raw = json.loads(SIGN_HISTORY_FILE.read_text(encoding="utf-8"))
                if isinstance(raw, list):
                    items = [x for x in raw if isinstance(x, dict)]
            except Exception:
                items = []
        items.insert(0, rec)
        if len(items) > SIGN_HISTORY_MAX_ITEMS:
            items = items[:SIGN_HISTORY_MAX_ITEMS]
        try:
            SIGN_HISTORY_FILE.parent.mkdir(parents=True, exist_ok=True)
            tmp = SIGN_HISTORY_FILE.with_name(f".{SIGN_HISTORY_FILE.name}.tmp")
            tmp.write_text(json.dumps(items, ensure_ascii=False, indent=2), encoding="utf-8")
            tmp.replace(SIGN_HISTORY_FILE)
        except Exception as e:
            log.warning(f"写入签到历史失败: {e}")
        return items


def build_ai_provider_catalog(
    agy_order: list[str] | None = None,
    codex_models: list[dict[str, Any]] | None = None,
) -> list[dict[str, Any]]:
    """Build dynamic AI provider catalog strictly from AI_PROVIDERS so future additions auto-appear in onboarding."""
    agy_cnt = len(agy_order or [])
    codex_cnt = len([m for m in (codex_models or []) if isinstance(m, dict) and m.get("id")])
    claude_cnt = max(0, len(CLAUDE_PRESET_MODELS) - 1)
    ds_cnt = len(DEEPSEEK_PRESET_MODELS)
    count_map = {
        "deepseek": ds_cnt,
        "agy": agy_cnt,
        "codex": codex_cnt,
        "qwen": len(QWEN_PRESET_MODELS),
        "zhipu": len(ZHIPU_PRESET_MODELS),
        "doubao": len(DOUBAO_PRESET_MODELS),
        "kimi": len(KIMI_PRESET_MODELS),
        "minimax": len(MINIMAX_PRESET_MODELS),
        "claude": claude_cnt,
    }
    catalog: list[dict[str, Any]] = []
    for idx, prov_name in enumerate(AI_PROVIDERS):
        meta = AI_PROVIDER_META.get(prov_name)
        if meta:
            entry: dict[str, Any] = {"name": prov_name, **meta}
        else:
            slug = re.sub(r"[^a-z0-9]+", "_", prov_name.lower()).strip("_") or f"provider_{idx}"
            entry = {
                "name": prov_name,
                "id": slug,
                "badge": "AI 接口",
                "tagline": "新增模型接口，可在「账号与 AI 设置」中完成详细配置",
                "auth_type": "generic",
            }
        entry["model_count"] = count_map.get(entry.get("id", ""), 0)
        catalog.append(entry)
    return catalog


def get_presets_payload(cli_auth_hints: dict[str, dict[str, Any]] | None = None) -> dict[str, Any]:
    """Return UI preset options for the frontend without fabricating unlogged CLI models or fake API efforts."""
    hints = cli_auth_hints or {}
    agy_logged = bool((hints.get("agy") or {}).get("logged_in"))
    codex_logged = bool((hints.get("codex") or {}).get("logged_in"))
    claude_logged = bool((hints.get("claude") or {}).get("logged_in"))

    if agy_logged:
        agy_order, agy_groups = group_agy_models(get_cached_agy_models())
    else:
        agy_order, agy_groups = [], {}

    codex_models = load_codex_models() if codex_logged else []
    claude_models = load_claude_models() if claude_logged else []

    from .ai_engine import get_api_model_thinking_profile

    api_model_profiles: dict[str, dict[str, dict[str, Any]]] = {
        "deepseek": {m: get_api_model_thinking_profile("deepseek", m) for m in DEEPSEEK_PRESET_MODELS},
        "qwen": {m: get_api_model_thinking_profile("qwen", m) for m in QWEN_PRESET_MODELS},
        "zhipu": {m: get_api_model_thinking_profile("zhipu", m) for m in ZHIPU_PRESET_MODELS},
        "doubao": {m: get_api_model_thinking_profile("doubao", m) for m in DOUBAO_PRESET_MODELS},
        "kimi": {m: get_api_model_thinking_profile("kimi", m) for m in KIMI_PRESET_MODELS},
        "minimax": {m: get_api_model_thinking_profile("minimax", m) for m in MINIMAX_PRESET_MODELS},
        "custom": {},
    }

    return {
        "ai_providers": AI_PROVIDERS,
        "ai_provider_catalog": build_ai_provider_catalog(agy_order=agy_order, codex_models=codex_models),
        "cli_sources": [{"label": lbl, "value": val} for lbl, val in CLI_SOURCE_OPTIONS],
        "deepseek_models": DEEPSEEK_PRESET_MODELS,
        "deepseek_efforts": [{"label": lbl, "value": val} for lbl, val in DEEPSEEK_EFFORT_OPTIONS],
        "qwen_models": QWEN_PRESET_MODELS,
        "zhipu_models": ZHIPU_PRESET_MODELS,
        "doubao_models": DOUBAO_PRESET_MODELS,
        "kimi_models": KIMI_PRESET_MODELS,
        "minimax_models": MINIMAX_PRESET_MODELS,
        "minimax_regions": [{"label": lbl, "value": val} for lbl, val in MINIMAX_REGION_OPTIONS],
        "api_efforts": [{"label": lbl, "value": val} for lbl, val in DEEPSEEK_EFFORT_OPTIONS],
        "api_model_profiles": api_model_profiles,
        "agy_order": agy_order,
        "agy_groups": agy_groups,
        "agy_effort_labels": AGY_EFFORT_LABELS,
        "agy_efforts": [{"label": lbl, "value": val} for lbl, val in AGY_EFFORT_OPTIONS],
        "claude_models": claude_models,
        "codex_models": codex_models,
        "codex_defaults": get_codex_defaults() if codex_logged else {"model": "", "effort": ""},
    }
