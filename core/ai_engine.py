"""AI inference engines (pure Python standard library).

Supports:
- DeepSeek API (HTTP)
- Account-authorized CLI interfaces: Antigravity (Gemini), Claude Code (Claude), Codex (ChatGPT)
"""

from __future__ import annotations

import base64
import hashlib
import json
import math
import os
import re
import subprocess
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any, Callable

from . import cli_manager
from .cli_manager import hidden_subprocess_kwargs, invoke_cli_prompt, resolve_cli_binary
from .config import (
    AGY_EFFORT_LABELS,
    DEEPSEEK_PRESET_MODELS,
    DOUBAO_PRESET_MODELS,
    KIMI_PRESET_MODELS,
    MINIMAX_PRESET_MODELS,
    load_codex_models,
    parse_claude_models_payload,
    parse_codex_models_payload,
    QWEN_PRESET_MODELS,
    read_codex_cli_defaults,
    save_agy_models_snapshot,
    save_claude_models_snapshot,
    save_codex_models_snapshot,
    set_cached_agy_models,
    ZHIPU_PRESET_MODELS,
)
from .paths import API_THINKING_PROFILES_CACHE_FILE, QUESTION_CACHE_FILE

OPENAI_API_SPECS: dict[str, dict[str, Any]] = {
    "deepseek": {
        "provider_name": "DeepSeek API",
        "display_name": "DeepSeek API",
        "chat_url": "https://api.deepseek.com/chat/completions",
        "models_url": "https://api.deepseek.com/models",
        "key_field": "deepseek_api_key",
        "model_field": "deepseek_model",
        "effort_field": "deepseek_reasoning_effort",
        "default_model": "deepseek-chat",
        "thinking_mode": "deepseek",
        "presets": DEEPSEEK_PRESET_MODELS,
    },
    "qwen": {
        "provider_name": "千问 API",
        "display_name": "千问 API",
        "chat_url": "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
        "models_url": "https://dashscope.aliyuncs.com/compatible-mode/v1/models",
        "key_field": "qwen_api_key",
        "model_field": "qwen_model",
        "effort_field": "qwen_reasoning_effort",
        "default_model": "qwen-plus",
        "thinking_mode": "qwen",
        "presets": QWEN_PRESET_MODELS,
    },
    "zhipu": {
        "provider_name": "智谱 API",
        "display_name": "智谱 API",
        "chat_url": "https://open.bigmodel.cn/api/paas/v4/chat/completions",
        "models_url": "https://open.bigmodel.cn/api/paas/v4/models",
        "key_field": "zhipu_api_key",
        "model_field": "zhipu_model",
        "effort_field": "zhipu_reasoning_effort",
        "default_model": "glm-4.5-flash",
        "thinking_mode": "thinking_obj",
        "presets": ZHIPU_PRESET_MODELS,
    },
    "doubao": {
        "provider_name": "豆包 API",
        "display_name": "豆包 API",
        "chat_url": "https://ark.cn-beijing.volces.com/api/v3/chat/completions",
        "models_url": "https://ark.cn-beijing.volces.com/api/v3/models",
        "key_field": "doubao_api_key",
        "model_field": "doubao_model",
        "effort_field": "doubao_reasoning_effort",
        "default_model": "doubao-seed-1-6-flash-250615",
        "thinking_mode": "doubao",
        "presets": DOUBAO_PRESET_MODELS,
    },
    "kimi": {
        "provider_name": "Kimi API",
        "display_name": "Kimi API",
        "chat_url": "https://api.moonshot.cn/v1/chat/completions",
        "models_url": "https://api.moonshot.cn/v1/models",
        "key_field": "kimi_api_key",
        "model_field": "kimi_model",
        "effort_field": "kimi_reasoning_effort",
        "default_model": "kimi-k2.5",
        "thinking_mode": "thinking_obj",
        "presets": KIMI_PRESET_MODELS,
    },
    "minimax": {
        "provider_name": "MiniMax API",
        "display_name": "MiniMax API",
        "chat_url": "https://api.minimaxi.com/v1/chat/completions",
        "models_url": "https://api.minimaxi.com/v1/models",
        "region_urls": {
            "cn": (
                "https://api.minimaxi.com/v1/chat/completions",
                "https://api.minimaxi.com/v1/models",
            ),
            "intl": (
                "https://api.minimax.io/v1/chat/completions",
                "https://api.minimax.io/v1/models",
            ),
        },
        "region_field": "minimax_region",
        "default_region": "cn",
        "key_field": "minimax_api_key",
        "model_field": "minimax_model",
        "effort_field": "minimax_reasoning_effort",
        "default_model": "MiniMax-M4",
        "thinking_mode": "openai_compat",
        "presets": MINIMAX_PRESET_MODELS,
    },
    "custom": {
        "provider_name": "自定义 API",
        "display_name": "自定义 API",
        "chat_url": "",
        "models_url": "",
        "base_url_field": "custom_base_url",
        "key_field": "custom_api_key",
        "model_field": "custom_model",
        "effort_field": "custom_reasoning_effort",
        "default_model": "",
        "thinking_mode": "openai_compat",
        "presets": [],
    },
}

PROVIDER_TO_API_TARGET: dict[str, str] = {
    "DeepSeek API": "deepseek",
    "千问 API": "qwen",
    "Qwen API": "qwen",
    "通义千问 API": "qwen",
    "智谱 API": "zhipu",
    "Zhipu API": "zhipu",
    "智谱AI API": "zhipu",
    "豆包 API": "doubao",
    "Doubao API": "doubao",
    "Kimi API": "kimi",
    "Moonshot API": "kimi",
    "MiniMax API": "minimax",
    "MiniMax": "minimax",
    "自定义 API": "custom",
    "Custom API": "custom",
}


def _resolve_openai_api_urls(target: str, config: dict[str, Any]) -> tuple[str, str]:
    """Resolve (chat_url, models_url) for built-in or OpenAI-compatible custom providers."""
    spec = OPENAI_API_SPECS[target]
    region_urls = spec.get("region_urls")
    region_field = spec.get("region_field")
    if isinstance(region_urls, dict) and region_field:
        reg = str(config.get(region_field) or spec.get("default_region") or "cn").strip().lower()
        if reg in ("global", "overseas", "io"):
            reg = "intl"
        pair = region_urls.get(reg) or region_urls.get(spec.get("default_region") or "cn")
        if pair:
            return pair[0], pair[1]
    if target != "custom":
        return spec["chat_url"], spec["models_url"]
    raw_base = (config.get("custom_base_url") or "").strip().rstrip("/")
    if not raw_base:
        raise ValueError("未配置自定义 API 地址（Base URL），请先填写如 https://api.openai.com/v1")
    if not re.match(r"^https?://", raw_base, re.IGNORECASE):
        raw_base = "https://" + raw_base
    low = raw_base.lower()
    if low.endswith("/chat/completions"):
        chat_url = raw_base
        models_url = raw_base[: -len("/chat/completions")] + "/models"
        return chat_url, models_url
    parsed = urllib.parse.urlparse(raw_base)
    path = (parsed.path or "").rstrip("/")
    if not path:
        return f"{raw_base}/v1/chat/completions", f"{raw_base}/v1/models"
    return f"{raw_base}/chat/completions", f"{raw_base}/models"

_NON_CHAT_MODEL_MARKERS = (
    # Embedding / rerank
    "embedding",
    "embed-",
    "-embed",
    "bge-",
    "gte-",
    "rerank",
    "embo-",
    # Image / video generation & editing
    "wanx",
    "wan2",
    "wan-",
    "flux",
    "stable-diffusion",
    "sdxl",
    "sd3",
    "cogview",
    "cogvideo",
    "seedream",
    "seedance",
    "seededit",
    "pixeldance",
    "seaweed",
    "jimeng",
    "high-aes",
    "dall-e",
    "sora",
    "gpt-image",
    "qwen-image",
    "z-image",
    "image-01",
    "video-01",
    "hailuo",
    "image-generation",
    "text-to-image",
    "img2img",
    "wordart",
    "liveportrait",
    "animate",
    "facechain",
    "emoji",
    "video-generation",
    # Audio / speech / TTS / ASR / realtime
    "whisper",
    "tts",
    "t2a-",
    "music-",
    "asr",
    "paraformer",
    "cosyvoice",
    "sambert",
    "sensevoice",
    "fun-asr",
    "gummy",
    "qwen-audio",
    "qwen-tts",
    "qwen-asr",
    "qwen-voice",
    "qwen-livetranslate",
    "seed-asr",
    "seed-tts",
    "glm-4-voice",
    "glm-asr",
    "glm-realtime",
    "doubao-realtime",
    "gpt-audio",
    "gpt-realtime",
    "realtime",
    "transcribe",
    "speech",
    "audio-only",
    # Non-general utility / domain
    "moderation",
    "qwen-mt",
    "qwen-ocr",
    "qwen-character",
    "farui",
    "tongyi-intent",
    "ocr",
)

_NON_CHAT_MODEL_WORD_RE = re.compile(
    r"(?:^|[-_/.:])(?:babbage|davinci|curie|ada)(?:$|[-_/.:\d])",
    re.IGNORECASE,
)

_NON_CHAT_META_TYPES = (
    "embedding",
    "rerank",
    "image",
    "video",
    "audio",
    "tts",
    "asr",
    "speech",
    "realtime",
    "moderation",
    "ocr",
    "translation",
)

_EFFORT_DISPLAY_LABELS = {
    "none": "关闭思考",
    "off": "关闭思考 (Off)",
    "enabled": "开启思考",
    "minimal": "极低 (Minimal)",
    "low": "低 (Low)",
    "medium": "中 (Medium)",
    "high": "高 (High)",
    "xhigh": "极高 (XHigh)",
    "max": "最高 (Max)",
    "ultra": "极限 (Ultra)",
}

_CANONICAL_EFFORT_ORDER = (
    "none",
    "off",
    "minimal",
    "low",
    "medium",
    "high",
    "xhigh",
    "max",
    "ultra",
)
_KNOWN_REASONING_EFFORTS = set(_CANONICAL_EFFORT_ORDER) | {"disabled"}

_API_PROFILE_CACHE_LOCK = threading.Lock()
_API_PROFILE_CACHE_MEM: dict[str, dict[str, Any]] | None = None
_API_THINKING_PROFILE_TTL_SEC = 7 * 86400


def _parse_metadata_thinking_profile(raw_item: dict[str, Any] | None) -> dict[str, Any] | None:
    """Extract real thinking/effort capability from live /models metadata when available."""
    if not isinstance(raw_item, dict):
        return None

    for key in (
        "supported_reasoning_levels",
        "supported_reasoning_efforts",
        "supportedReasoningEfforts",
        "reasoning_efforts",
    ):
        raw_levels = raw_item.get(key)
        if isinstance(raw_levels, list) and raw_levels:
            parsed: list[dict[str, str]] = []
            seen: set[str] = set()
            for entry in raw_levels:
                val = (
                    entry.get("effort")
                    or entry.get("reasoningEffort")
                    or entry.get("reasoning_effort")
                    or entry.get("id")
                    or ""
                    if isinstance(entry, dict)
                    else entry
                )
                val_s = str(val or "").strip().lower()
                if val_s and val_s not in seen:
                    seen.add(val_s)
                    parsed.append({"value": val_s, "label": _EFFORT_DISPLAY_LABELS.get(val_s, val_s)})
            if parsed:
                default_val = "medium" if "medium" in seen else parsed[0]["value"]
                return {
                    "supported": True,
                    "configurable": len(parsed) >= 2,
                    "fixed_label": "" if len(parsed) >= 2 else parsed[0]["label"],
                    "efforts": parsed if len(parsed) >= 2 else [],
                    "default": default_val,
                }

    supported_params = raw_item.get("supported_parameters")
    if isinstance(supported_params, list):
        params_l = {str(p or "").strip().lower() for p in supported_params}
        if not (params_l & {"reasoning", "reasoning_effort", "include_reasoning", "thinking"}):
            return {
                "supported": False,
                "configurable": False,
                "fixed_label": "",
                "efforts": [],
                "default": "",
            }
    return None


def _profile_none(probed: bool = False, source: str = "heuristic") -> dict[str, Any]:
    return {
        "supported": False,
        "configurable": False,
        "fixed_label": "",
        "efforts": [],
        "default": "",
        "param_mode": "none",
        "probed": bool(probed),
        "source": source,
    }


def _profile_fixed_on(
    label: str = "固定开启思考",
    param_mode: str = "fixed_on",
    probed: bool = False,
    source: str = "heuristic",
) -> dict[str, Any]:
    return {
        "supported": True,
        "configurable": False,
        "fixed_label": label,
        "efforts": [],
        "default": "",
        "param_mode": param_mode,
        "probed": bool(probed),
        "source": source,
    }


def _profile_toggle(
    default: str = "none",
    param_mode: str = "thinking_obj",
    probed: bool = False,
    source: str = "heuristic",
) -> dict[str, Any]:
    return {
        "supported": True,
        "configurable": True,
        "fixed_label": "",
        "efforts": [
            {"value": "none", "label": "关闭思考"},
            {"value": "enabled", "label": "开启思考"},
        ],
        "default": default,
        "param_mode": param_mode,
        "probed": bool(probed),
        "source": source,
    }


def _profile_efforts(
    levels: list[str],
    default: str = "medium",
    param_mode: str = "reasoning_effort",
    probed: bool = False,
    source: str = "heuristic",
) -> dict[str, Any]:
    efforts = [{"value": lv, "label": _EFFORT_DISPLAY_LABELS.get(lv, lv)} for lv in levels]
    eff_default = default if default in levels else (levels[0] if levels else "")
    return {
        "supported": True,
        "configurable": len(efforts) >= 2,
        "fixed_label": "" if len(efforts) >= 2 else (efforts[0]["label"] if efforts else ""),
        "efforts": efforts if len(efforts) >= 2 else [],
        "default": eff_default,
        "param_mode": param_mode,
        "probed": bool(probed),
        "source": source,
    }


def _extract_error_message_text(err_body: str) -> str:
    text = (err_body or "").strip()
    if not text:
        return ""
    try:
        parsed = json.loads(text)
    except Exception:
        return text
    if isinstance(parsed, dict):
        err_obj = parsed.get("error")
        if isinstance(err_obj, dict) and err_obj.get("message"):
            return str(err_obj.get("message"))
        if parsed.get("message"):
            return str(parsed.get("message"))
    return text


def _parse_reasoning_effort_error(err_body: str) -> list[str]:
    """Extract allowed reasoning_effort enum values from HTTP 400/422 error payloads."""
    msg = _extract_error_message_text(err_body)
    if not msg:
        return []
    low = msg.lower()
    if "reasoning_effort" not in low and not ("unknown variant" in low and "__neo_probe__" in low):
        return []

    indicator = re.search(
        r"(?:expected\s+one\s+of|must\s+be\s+one\s+of|must\s+be\s+in|one\s+of\s*:?|allowed\s+values?\s*:?|supported\s+values?\s*:?|valid\s+values?\s*:?|allowed\s*:|supported\s*:|valid\s*:)",
        msg,
        re.IGNORECASE,
    )
    if not indicator:
        return []

    tail = msg[indicator.end() :]
    # Stop at closing parenthesis or common trailing metadata markers such as "at line 1" or "(request_id:"
    stop = re.search(r"\)|\bat\s+line\s+\d|\(request_id:", tail, re.IGNORECASE)
    if stop:
        tail = tail[: stop.start()]

    raw_tokens = re.findall(r"[`'\"]\s*([a-zA-Z0-9_-]+)\s*[`'\"]", tail)
    if not raw_tokens:
        raw_tokens = re.findall(r"[a-zA-Z0-9_-]+", tail)
    if not raw_tokens:
        return []

    seen: set[str] = set()
    for tok in raw_tokens:
        t = tok.strip().lower()
        if t == "disabled":
            t = "none"
        if t in _KNOWN_REASONING_EFFORTS:
            seen.add(t)

    if not seen:
        return []
    if "none" in seen and "off" in seen:
        seen.discard("off")

    return [lv for lv in _CANONICAL_EFFORT_ORDER if lv in seen]


def _load_api_profile_cache_unlocked() -> dict[str, dict[str, Any]]:
    global _API_PROFILE_CACHE_MEM
    if _API_PROFILE_CACHE_MEM is not None:
        return _API_PROFILE_CACHE_MEM
    data: dict[str, dict[str, Any]] = {}
    try:
        if API_THINKING_PROFILES_CACHE_FILE.is_file():
            raw = json.loads(API_THINKING_PROFILES_CACHE_FILE.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                data = {
                    str(k): v
                    for k, v in raw.items()
                    if isinstance(v, dict) and isinstance(v.get("profile"), dict)
                }
    except Exception:
        data = {}
    _API_PROFILE_CACHE_MEM = data
    return _API_PROFILE_CACHE_MEM


def _save_api_profile_cache_unlocked(cache: dict[str, dict[str, Any]]) -> None:
    try:
        API_THINKING_PROFILES_CACHE_FILE.parent.mkdir(parents=True, exist_ok=True)
        tmp = API_THINKING_PROFILES_CACHE_FILE.with_suffix(".tmp")
        tmp.write_text(json.dumps(cache, ensure_ascii=False, indent=2), encoding="utf-8")
        tmp.replace(API_THINKING_PROFILES_CACHE_FILE)
    except Exception:
        pass


def _api_profile_cache_key(target: str, chat_url: str, model_id: str) -> str:
    return f"{(target or '').strip().lower()}|{(chat_url or '').strip().rstrip('/')}|{(model_id or '').strip()}"


def get_cached_api_thinking_profile(target: str, chat_url: str, model_id: str) -> dict[str, Any] | None:
    if not model_id or not chat_url:
        return None
    key = _api_profile_cache_key(target, chat_url, model_id)
    now = time.time()
    with _API_PROFILE_CACHE_LOCK:
        cache = _load_api_profile_cache_unlocked()
        entry = cache.get(key)
        if not entry:
            return None
        ts = float(entry.get("ts") or 0)
        if (now - ts) > _API_THINKING_PROFILE_TTL_SEC:
            return None
        profile = entry.get("profile")
        if isinstance(profile, dict):
            return dict(profile)
    return None


def save_cached_api_thinking_profile(
    target: str,
    chat_url: str,
    model_id: str,
    profile: dict[str, Any],
) -> None:
    if not model_id or not chat_url or not isinstance(profile, dict):
        return
    key = _api_profile_cache_key(target, chat_url, model_id)
    with _API_PROFILE_CACHE_LOCK:
        cache = _load_api_profile_cache_unlocked()
        cache[key] = {"ts": time.time(), "profile": dict(profile)}
        _save_api_profile_cache_unlocked(cache)


def get_all_cached_api_profiles_by_target(config: dict[str, Any]) -> dict[str, dict[str, Any]]:
    """Return cached probed thinking profiles grouped by API target for current base URLs."""
    now = time.time()
    result: dict[str, dict[str, Any]] = {t: {} for t in OPENAI_API_SPECS}
    target_urls: dict[str, str] = {}
    for t in OPENAI_API_SPECS:
        try:
            chat_url, _ = _resolve_openai_api_urls(t, config)
            target_urls[t] = chat_url.strip().rstrip("/")
        except Exception:
            target_urls[t] = ""

    with _API_PROFILE_CACHE_LOCK:
        cache = _load_api_profile_cache_unlocked()
        for key, entry in cache.items():
            parts = key.split("|", 2)
            if len(parts) != 3:
                continue
            t, url, mid = parts
            if t not in result or not mid:
                continue
            if not target_urls.get(t) or target_urls[t] != url:
                continue
            ts = float(entry.get("ts") or 0)
            if (now - ts) > _API_THINKING_PROFILE_TTL_SEC:
                continue
            prof = entry.get("profile")
            if isinstance(prof, dict):
                result[t][mid] = dict(prof)
    return result


def _raw_probe_chat(
    chat_url: str,
    api_key: str,
    payload: dict[str, Any],
    timeout_sec: int = 10,
) -> tuple[int, str]:
    req = urllib.request.Request(
        chat_url,
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {api_key}",
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
            return int(getattr(resp, "status", 200)), resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as e:
        try:
            body = e.read().decode("utf-8", errors="replace")
        except Exception:
            body = ""
        return int(e.code), body
    except Exception as e:
        return -1, str(e)


def _response_has_reasoning_content(body: str) -> bool:
    try:
        data = json.loads(body)
    except Exception:
        return False
    choices = data.get("choices") if isinstance(data, dict) else None
    if not isinstance(choices, list) or not choices:
        return False
    msg = choices[0].get("message") if isinstance(choices[0], dict) else None
    if not isinstance(msg, dict):
        return False
    for k in ("reasoning_content", "reasoning"):
        val = msg.get(k)
        if isinstance(val, str) and val.strip():
            return True
    details = msg.get("reasoning_details")
    if (isinstance(details, list) and details) or (isinstance(details, str) and details.strip()):
        return True
    content = msg.get("content")
    if isinstance(content, str) and "<think>" in content.lower():
        return True
    return False


def _is_non_param_model_error(err_body: str) -> bool:
    low = _extract_error_message_text(err_body).lower()
    if any(
        hint in low
        for hint in (
            "model_not_found",
            "model not found",
            "does not exist",
            "access denied",
            "insufficient_quota",
            "quota",
            "arrearage",
            "rate limit",
        )
    ):
        return True
    return False


def probe_api_model_thinking_profile(
    target: str,
    model_id: str,
    config: dict[str, Any],
    raw_item: dict[str, Any] | None = None,
    force_refresh: bool = False,
    timeout_sec: int = 10,
) -> dict[str, Any]:
    """Automatically probe real supported thinking depths for an OpenAI-compatible API model."""
    t = (target or "").strip().lower()
    mid = (model_id or "").strip()
    if t not in OPENAI_API_SPECS or not mid:
        return _profile_none()

    spec = OPENAI_API_SPECS[t]
    api_key = (config.get(spec["key_field"]) or "").strip()
    if not api_key:
        return get_api_model_thinking_profile(t, mid, raw_item)
    try:
        chat_url, _ = _resolve_openai_api_urls(t, config)
    except Exception:
        return get_api_model_thinking_profile(t, mid, raw_item)

    if not force_refresh:
        cached = get_cached_api_thinking_profile(t, chat_url, mid)
        if cached is not None:
            return cached

    meta = _parse_metadata_thinking_profile(raw_item)
    if meta is not None and meta.get("efforts"):
        meta = {**meta, "param_mode": "reasoning_effort", "probed": True, "source": "metadata"}
        save_cached_api_thinking_profile(t, chat_url, mid, meta)
        return meta

    base_payload: dict[str, Any] = {
        "model": mid,
        "messages": [{"role": "user", "content": "hi"}],
        "max_tokens": 1,
    }

    # Step 1: Probe invalid reasoning_effort enum value
    step1_payload = {**base_payload, "reasoning_effort": "__neo_probe__"}
    code1, body1 = _raw_probe_chat(chat_url, api_key, step1_payload, timeout_sec=timeout_sec)

    if code1 in (400, 422):
        levels = _parse_reasoning_effort_error(body1)
        if levels:
            default_val = "medium" if "medium" in levels else ("low" if "low" in levels else levels[0])
            prof = _profile_efforts(
                levels,
                default=default_val,
                param_mode="reasoning_effort",
                probed=True,
                source="probe",
            )
            save_cached_api_thinking_profile(t, chat_url, mid, prof)
            return prof
        if _is_non_param_model_error(body1):
            return get_api_model_thinking_profile(t, mid, raw_item)
    elif code1 in (401, 403, 404, 429) or code1 >= 500 or code1 < 0:
        return get_api_model_thinking_profile(t, mid, raw_item)

    # Step 2: reasoning_effort was ignored (HTTP 200) or rejected as unsupported field (400/422)
    step1_has_reasoning = (code1 == 200) and _response_has_reasoning_content(body1)
    if t == "qwen" or "dashscope" in chat_url.lower():
        toggle_mode = "enable_thinking"
        enable_extra: dict[str, Any] = {"enable_thinking": True}
        disable_extra: dict[str, Any] = {"enable_thinking": False}
    else:
        toggle_mode = "thinking_obj"
        enable_extra = {"thinking": {"type": "enabled"}}
        disable_extra = {"thinking": {"type": "disabled"}}

    if step1_has_reasoning:
        code2, body2 = _raw_probe_chat(chat_url, api_key, {**base_payload, **disable_extra}, timeout_sec=timeout_sec)
        if code2 == 200 and not _response_has_reasoning_content(body2):
            prof = _profile_toggle("enabled", param_mode=toggle_mode, probed=True, source="probe")
            save_cached_api_thinking_profile(t, chat_url, mid, prof)
            return prof
        if code2 in (400, 422) or (code2 == 200 and _response_has_reasoning_content(body2)):
            prof = _profile_fixed_on("固定开启思考", param_mode="fixed_on", probed=True, source="probe")
            save_cached_api_thinking_profile(t, chat_url, mid, prof)
            return prof
        return get_api_model_thinking_profile(t, mid, raw_item)

    code2, body2 = _raw_probe_chat(chat_url, api_key, {**base_payload, **enable_extra}, timeout_sec=timeout_sec)
    if code2 == 200:
        if _response_has_reasoning_content(body2):
            if code1 != 200:
                code3, body3 = _raw_probe_chat(
                    chat_url, api_key, {**base_payload, **disable_extra}, timeout_sec=timeout_sec
                )
                if code3 in (400, 422) or (code3 == 200 and _response_has_reasoning_content(body3)):
                    prof = _profile_fixed_on("固定开启思考", param_mode="fixed_on", probed=True, source="probe")
                    save_cached_api_thinking_profile(t, chat_url, mid, prof)
                    return prof
            prof = _profile_toggle("enabled", param_mode=toggle_mode, probed=True, source="probe")
            save_cached_api_thinking_profile(t, chat_url, mid, prof)
            return prof
        prof = _profile_none(probed=True, source="probe")
        save_cached_api_thinking_profile(t, chat_url, mid, prof)
        return prof
    if code2 in (400, 422):
        low2 = _extract_error_message_text(body2).lower()
        if any(p in low2 for p in ("restricted to true", "must be enabled", "cannot be disabled")):
            prof = _profile_fixed_on("固定开启思考", param_mode="fixed_on", probed=True, source="probe")
        else:
            prof = _profile_none(probed=True, source="probe")
        save_cached_api_thinking_profile(t, chat_url, mid, prof)
        return prof
    return get_api_model_thinking_profile(t, mid, raw_item)


def get_api_model_thinking_profile(
    target: str,
    model_id: str,
    raw_item: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Return real documented thinking capability for an API model — never fabricate efforts."""
    meta_profile = _parse_metadata_thinking_profile(raw_item)
    if meta_profile is not None:
        return meta_profile

    t = (target or "").strip().lower()
    m = (model_id or "").strip().lower()
    if not m:
        return _profile_none()

    if t == "deepseek":
        if "reasoner" in m:
            return _profile_fixed_on()
        if m == "deepseek-chat" or m.startswith(("deepseek-v3", "deepseek-v4", "deepseek-flash")):
            return _profile_toggle("enabled")
        return _profile_none()

    if t == "qwen":
        if m.startswith("qwq") or "-thinking" in m or m.endswith("thinking"):
            return _profile_fixed_on()
        if "-instruct" in m:
            return _profile_none()
        if m.startswith(("qwen3", "qwen-plus", "qwen-flash", "qwen-turbo")):
            return _profile_toggle("enabled")
        return _profile_none()

    if t == "zhipu":
        if m.startswith("glm-z1") or "-thinking" in m:
            return _profile_fixed_on()
        if m.startswith(("glm-4.5", "glm-4.6", "glm-4.7", "glm-5")):
            return _profile_toggle("enabled")
        return _profile_none()

    if t == "doubao":
        if "thinking" in m:
            return _profile_fixed_on()
        if m.startswith((
            "doubao-seed-1-6",
            "doubao-seed-1.6",
            "doubao-seed-1-8",
            "doubao-seed-1.8",
            "doubao-seed-2",
        )):
            return _profile_efforts(["minimal", "low", "medium", "high"], default="medium")
        return _profile_none()

    if t == "kimi":
        if "thinking" in m:
            return _profile_fixed_on()
        if m.startswith("kimi-k2.5"):
            return _profile_toggle("enabled")
        return _profile_none()

    if t == "minimax":
        if m.startswith(("minimax-m4", "minimax-m3")):
            return _profile_efforts(["low", "medium", "high", "xhigh", "max"], default="medium")
        if m.startswith(("minimax-m2", "minimax-m1")) or "thinking" in m or "reasoner" in m:
            return _profile_toggle("enabled")
        return _profile_none()

    # custom (OpenAI-compatible)
    if re.match(r"^(?:openai/)?(?:o1|o3|o4-mini)(?:$|[-_])", m):
        return _profile_efforts(["low", "medium", "high"], default="medium")
    if re.match(r"^(?:openai/)?gpt-5(?:$|[-_.])", m):
        return _profile_efforts(["minimal", "low", "medium", "high"], default="medium")
    if re.search(r"(?:^|/)minimax-m[34]", m):
        return _profile_efforts(["low", "medium", "high", "xhigh", "max"], default="medium")
    if (
        "reasoner" in m
        or re.search(r"(?:^|/)qwq", m)
        or "-thinking" in m
        or re.search(r"(?:^|/)glm-z1", m)
    ):
        return _profile_fixed_on()
    if (
        re.search(r"(?:^|/)deepseek-chat", m)
        or re.search(r"(?:^|/)glm-4\.[567]", m)
        or re.search(r"(?:^|/)kimi-k2\.5", m)
        or re.search(r"(?:^|/)minimax-m[12]", m)
        or (re.search(r"(?:^|/)qwen3", m) and "-instruct" not in m)
    ):
        return _profile_toggle("enabled")
    return _profile_none()


def extract_json_object(content: str) -> dict[str, Any]:
    """Robustly extract a JSON object from model output without being fooled by math braces."""
    text = (content or "").strip()
    if not text:
        raise ValueError("模型返回内容为空")

    stripped = re.sub(r"<think>[\s\S]*?</think>", "", text, flags=re.IGNORECASE).strip()
    if stripped:
        text = stripped

    fence_match = re.search(r"```(?:json)?\s*([\s\S]*?)\s*```", text, re.IGNORECASE)
    if fence_match:
        candidate = fence_match.group(1).strip()
        try:
            obj = json.loads(candidate)
            if isinstance(obj, dict):
                return obj
        except json.JSONDecodeError:
            pass

    try:
        obj = json.loads(text)
        if isinstance(obj, dict):
            return obj
    except json.JSONDecodeError:
        pass

    decoder = json.JSONDecoder()
    candidates: list[dict[str, Any]] = []
    pos = 0
    while True:
        idx = text.find("{", pos)
        if idx == -1:
            break
        try:
            obj, end = decoder.raw_decode(text, idx)
            if isinstance(obj, dict) and obj:
                candidates.append(obj)
            pos = end
        except json.JSONDecodeError:
            pos = idx + 1

    if candidates:
        for obj in reversed(candidates):
            if any(str(k).isdigit() for k in obj.keys()):
                return obj
        return candidates[-1]

    raise ValueError(f"未能从模型输出中提取有效 JSON：\n{text[:300]}")


def _get_question_image_paths(q: dict[str, Any]) -> list[str]:
    paths: list[str] = []
    raw_list = q.get("images")
    if isinstance(raw_list, list):
        for p in raw_list:
            s = str(p or "").strip()
            if s and s not in paths:
                paths.append(s)
    single = str(q.get("image") or "").strip()
    if single and single not in paths:
        paths.insert(0, single)
    return paths


def _get_question_images_b64(q: dict[str, Any]) -> list[str]:
    out: list[str] = []
    raw_list = q.get("images_b64")
    if isinstance(raw_list, list):
        for item in raw_list:
            s = str(item or "").strip()
            if s and s not in out:
                out.append(s)
    single_b64 = str(q.get("image_b64") or "").strip()
    if single_b64 and single_b64 not in out:
        out.insert(0, single_b64)
    if not out:
        for img_path in _get_question_image_paths(q):
            p = Path(img_path)
            if p.exists():
                out.append(base64.b64encode(p.read_bytes()).decode("ascii"))
    return out


def build_text_prompt(questions: list[dict[str, Any]], include_local_images: bool = True) -> str:
    lines = [
        "请分析并解答以下练习条目，严格只输出一个纯 JSON 对象，不要包含 Markdown 代码块标记或多余解释。",
        '格式示例：{"1": ["A"], "2": ["A", "C"], "3": ["对"], "4": ["第一空答案", "第二空答案"], "5": ["解：详细推导步骤...最终结果"]}',
        "规则：1. 单选题数组放1个选项字母；2. 多选题必须将每个正确选项字母拆分为独立元素（如 [\"A\", \"C\"]，禁止合并写成 [\"AC\"] 或 \"AC\"）；3. 判断题放[\"对\"]或[\"错\"]；4. 填空题按空的顺序放对应数量的简洁最终答案（不要写“解：”或推导步骤，不要用 $ 符号或 LaTeX 命令包裹，分数写如 -4/9、幂写如 e^6、坐标写如 (1,0)、乘法尽量省略 * 如 2xsin(x^4)，直接输出最简标准文本形式）；5. 计算题/简答题数组内放完整推导步骤与答案字符串；6. 完型填空/阅读理解/材料分析等含多小题的复合题按小题顺序在数组中返回与小题数完全一致的元素数量（单选小题放单个字母如 \"A\"，多选小题将正确字母合并为一个元素如 \"ACD\"，判断小题放 \"对\"/\"错\"，填空或简答小题直接放答案文本）；7. 排序题按正确先后顺序返回单个字母组成的数组（如 [A,D,B,C]，不要用箭头连成一个字符串）；8. 选词填空优先返回选项字母（如 [C] 或按空顺序返回字母）；9. 连线题/匹配题按左列顺序返回配对数组（如 [\"1-B\", \"2-A\", \"3-C\"]）。",
        "条目列表如下：",
    ]
    for q in questions:
        block = f"第 {q['id']} 项（类型：{q['type']}）：\n"
        img_paths = _get_question_image_paths(q)
        if include_local_images and img_paths and q.get("hasFontSecret"):
            joined = ", ".join(img_paths)
            block += f"[本题页面启用了特殊显示字体，提取的文本已失真省略，请直接完整阅读本地题目截图作答: {joined}]"
        else:
            block += str(q["text"])
            if include_local_images and img_paths:
                joined = ", ".join(img_paths)
                block += f"\n[请读取本地图片文件获取完整题干与公式: {joined}]"
        lines.append(block)
    return "\n\n".join(lines)


def _build_deepseek_multimodal_content(questions: list[dict[str, Any]]) -> list[dict[str, Any]]:
    parts: list[dict[str, Any]] = [
        {
            "type": "text",
            "text": (
                "请分析并解答以下练习条目（包含附带的题目高清截图），严格只输出一个纯 JSON 对象，不要包含 Markdown 代码块标记或多余解释。\n"
                '格式示例：{"1": ["A"], "2": ["A", "C"], "3": ["对"], "4": ["第一空答案", "第二空答案"], "5": ["解：详细推导步骤...最终结果"]}\n'
                "规则：1. 单选题数组放1个选项字母；2. 多选题必须将每个正确选项字母拆分为独立元素（如 [\"A\", \"C\"]，禁止合并写成 [\"AC\"] 或 \"AC\"）；3. 判断题放[\"对\"]或[\"错\"]；4. 填空题按空的顺序放对应数量的简洁最终答案（不要写“解：”或推导步骤，不要用 $ 符号或 LaTeX 命令包裹，分数写如 -4/9、幂写如 e^6、坐标写如 (1,0)、乘法尽量省略 * 如 2xsin(x^4)，直接输出最简标准文本形式）；5. 计算题/简答题数组内放完整推导步骤与答案字符串；6. 完型填空/阅读理解/材料分析等含多小题的复合题按小题顺序在数组中返回与小题数完全一致的元素数量（单选小题放单个字母如 \"A\"，多选小题将正确字母合并为一个元素如 \"ACD\"，判断小题放 \"对\"/\"错\"，填空或简答小题直接放答案文本）；7. 排序题按正确先后顺序返回单个字母组成的数组（如 [A,D,B,C]，不要用箭头连成一个字符串）；8. 选词填空优先返回选项字母（如 [C] 或按空顺序返回字母）；9. 连线题/匹配题按左列顺序返回配对数组（如 [\"1-B\", \"2-A\", \"3-C\"]）。"
            ),
        }
    ]
    for q in questions:
        b64_list = _get_question_images_b64(q)

        if q.get("hasFontSecret") and b64_list:
            # 字体混淆题不附带乱码原文，避免干扰多模态视觉识别
            text_block = f"\n第 {q['id']} 项（类型：{q['type']}）：[本题文字经过网页字体混淆，请直接完整阅读下方题目截图中的题干与选项并作答]"
        else:
            text_block = f"\n第 {q['id']} 项（类型：{q['type']}）：\n{q['text']}"
            if len(b64_list) > 1:
                text_block += f"\n（本题内容较长，共附带 {len(b64_list)} 张自上而下的连续截图，请综合阅读）"
        parts.append({"type": "text", "text": text_block})

        for b64_data in b64_list:
            mime = "image/jpeg" if b64_data.startswith("/9j/") else "image/png"
            parts.append(
                {
                    "type": "image_url",
                    "image_url": {"url": f"data:{mime};base64,{b64_data}"},
                }
            )
    return parts


def _post_openai_chat(url: str, payload: dict[str, Any], api_key: str, timeout_sec: int) -> str:
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {api_key}",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
        data = json.loads(resp.read().decode("utf-8", errors="replace"))
        msg = (data.get("choices") or [{}])[0].get("message") or {}
        content = msg.get("content", "")
        if isinstance(content, list):
            parts = [
                str(p.get("text") or "")
                for p in content
                if isinstance(p, dict) and p.get("text")
            ]
            return "\n".join(parts)
        return str(content or "")


def _post_deepseek(payload: dict[str, Any], api_key: str, timeout_sec: int) -> str:
    return _post_openai_chat(OPENAI_API_SPECS["deepseek"]["chat_url"], payload, api_key, timeout_sec)


def _strip_optional_chat_params(payload: dict[str, Any]) -> dict[str, Any]:
    """Return a clean minimal OpenAI chat payload without optional thinking/response_format/temperature params."""
    stripped = dict(payload)
    for k in ("thinking", "reasoning_effort", "enable_thinking", "response_format", "temperature"):
        stripped.pop(k, None)
    return stripped


def _is_optional_param_http_error(code: int, err_body: str) -> bool:
    if code not in (400, 422):
        return False
    low = (err_body or "").lower()
    return any(
        k in low
        for k in (
            "thinking",
            "reasoning_effort",
            "enable_thinking",
            "response_format",
            "json_object",
            "temperature",
            "unsupported parameter",
            "unknown field",
            "extra_forbidden",
        )
    )


def _is_unsupported_vision_http_error(code: int, err_body: str) -> bool:
    if code not in (400, 422):
        return False
    low = (err_body or "").lower()
    return any(
        k in low
        for k in (
            "image_url",
            "multimodal",
            "vision",
            "unknown variant",
            "expected a string",
            "does not support image",
            "not support image",
            "不支持图片",
            "不支持图像",
            "content",
        )
    )


def _call_openai_api(
    target: str,
    questions: list[dict[str, Any]],
    config: dict[str, Any],
    on_log: Callable[[str], None] | None = None,
) -> str:
    spec = OPENAI_API_SPECS[target]
    disp = spec["display_name"]
    chat_url, _models_url = _resolve_openai_api_urls(target, config)
    api_key = (config.get(spec["key_field"]) or "").strip()
    if not api_key:
        raise ValueError(f"未配置 {disp} Key，请先在【账号与 AI 设置】中填写并保存。")
    model = (config.get(spec["model_field"]) or spec["default_model"]).strip()
    if not model:
        raise ValueError(f"未配置 {disp} 模型名称，请先在【账号与 AI 设置】中填写模型 ID。")
    effort = (config.get(spec["effort_field"]) or "").strip().lower()
    thinking_mode = spec["thinking_mode"]
    thinking_profile = (
        get_cached_api_thinking_profile(target, chat_url, model)
        or get_api_model_thinking_profile(target, model)
    )
    if not effort and thinking_profile.get("configurable"):
        # 未显式设置思考深度时，采用模型 profile 的默认档位（默认开启思考），与界面默认值保持一致；
        # 用户显式选择「关闭思考」(none / off) 时原样尊重，不走此回退。
        effort = str(thinking_profile.get("default") or "").strip().lower()
    allow_vision = bool(config.get("custom_vision", True)) if target == "custom" else True
    has_images = allow_vision and any(
        q.get("images_b64") or q.get("image_b64") or q.get("images") or q.get("image")
        for q in questions
    )

    def make_payload(user_content: Any) -> tuple[dict[str, Any], int]:
        payload: dict[str, Any] = {
            "model": model,
            "messages": [{"role": "user", "content": user_content}],
            "response_format": {"type": "json_object"},
        }
        model_low = model.lower()
        is_thinking_on = False
        param_mode = str(thinking_profile.get("param_mode") or "").strip().lower()
        profile_efforts = [
            str(e.get("value") or "").strip().lower()
            for e in (thinking_profile.get("efforts") or [])
            if isinstance(e, dict) and str(e.get("value") or "").strip()
        ]
        is_effort_list = param_mode == "reasoning_effort" or (
            effort in _KNOWN_REASONING_EFFORTS
            and bool(profile_efforts)
            and any(v not in ("none", "enabled") for v in profile_efforts)
        )
        if not thinking_profile.get("supported"):
            # Do not send thinking / reasoning_effort parameters to models that do not support them.
            pass
        elif not thinking_profile.get("configurable"):
            # Always-on reasoning model (e.g., deepseek-reasoner / qwq / kimi-k2-thinking / glm-z1)
            is_thinking_on = True
        elif is_effort_list and profile_efforts:
            eff = effort if effort in profile_efforts else (str(thinking_profile.get("default") or "").strip().lower() or profile_efforts[0])
            if target == "doubao" and eff == "minimal":
                payload["thinking"] = {"type": "disabled"}
                payload["reasoning_effort"] = "minimal"
                is_thinking_on = False
            else:
                payload["reasoning_effort"] = eff
                is_thinking_on = eff not in ("none", "off", "disabled")
        elif param_mode == "enable_thinking" or (not param_mode and thinking_mode == "qwen"):
            if effort == "none":
                payload["enable_thinking"] = False
            elif effort in _KNOWN_REASONING_EFFORTS or effort == "enabled":
                payload["enable_thinking"] = True
                is_thinking_on = True
        else:
            if effort == "none":
                payload["thinking"] = {"type": "disabled"}
            elif effort in _KNOWN_REASONING_EFFORTS or effort == "enabled":
                payload["thinking"] = {"type": "enabled"}
                is_thinking_on = True

        if not is_thinking_on and "kimi-k2.5" not in model_low:
            payload["temperature"] = 0.1
        return payload, (240 if is_thinking_on else 120)

    def _post_with_param_compat(payload: dict[str, Any], timeout_sec: int) -> str:
        try:
            return _post_openai_chat(chat_url, payload, api_key, timeout_sec)
        except urllib.error.HTTPError as e:
            err_body = e.read().decode("utf-8", errors="replace")
            if _is_optional_param_http_error(e.code, err_body) and not _is_unsupported_vision_http_error(e.code, err_body):
                minimal = _strip_optional_chat_params(payload)
                if minimal != payload:
                    try:
                        return _post_openai_chat(chat_url, minimal, api_key, timeout_sec)
                    except urllib.error.HTTPError as e2:
                        e2._neo_err_body = e2.read().decode("utf-8", errors="replace")  # type: ignore[attr-defined]
                        raise
            # Re-raise with captured error body attached for outer handler
            e._neo_err_body = err_body  # type: ignore[attr-defined]
            raise

    def _read_http_err(exc: urllib.error.HTTPError) -> str:
        cached = getattr(exc, "_neo_err_body", None)
        if isinstance(cached, str):
            return cached
        if isinstance(exc.__cause__, RuntimeError) and str(exc.__cause__):
            return str(exc.__cause__)
        try:
            return exc.read().decode("utf-8", errors="replace")
        except Exception:
            return str(exc)

    if has_images:
        mm_content = _build_deepseek_multimodal_content(questions)
        payload, timeout_sec = make_payload(mm_content)
        try:
            return _post_with_param_compat(payload, timeout_sec)
        except urllib.error.HTTPError as e:
            err_body = _read_http_err(e)
            if _is_unsupported_vision_http_error(e.code, err_body):
                if any(q.get("hasFontSecret") for q in questions):
                    raise RuntimeError(
                        f"当前模型 [{model}] 不支持识图，而本题包含字体混淆，纯文本读取为乱码，可能正确率极低。请切换支持多模态识图的模型后重试。"
                    ) from e
                if on_log:
                    on_log(f"[提示] 当前模型 [{model}] 不支持识图，可能正确率较低，已自动切换为纯文本推理。")
                text_payload, text_timeout = make_payload(build_text_prompt(questions, include_local_images=False))
                try:
                    return _post_with_param_compat(text_payload, text_timeout)
                except urllib.error.HTTPError as e2:
                    err2 = _read_http_err(e2)
                    raise RuntimeError(f"{disp} 请求失败 (HTTP {e2.code}): {err2[:400]}") from e2
            raise RuntimeError(f"{disp} 请求失败 (HTTP {e.code}): {err_body[:400]}") from e

    text_payload, text_timeout = make_payload(build_text_prompt(questions, include_local_images=False))
    try:
        return _post_with_param_compat(text_payload, text_timeout)
    except urllib.error.HTTPError as e:
        err_body = _read_http_err(e)
        raise RuntimeError(f"{disp} 请求失败 (HTTP {e.code}): {err_body[:400]}") from e


def _call_deepseek_api(
    questions: list[dict[str, Any]],
    config: dict[str, Any],
    on_log: Callable[[str], None] | None = None,
) -> str:
    return _call_openai_api("deepseek", questions, config, on_log=on_log)


def provider_needs_screenshots(config: dict[str, Any]) -> bool:
    if (config.get("ai_provider") or "").strip() == "自定义 API":
        return bool(config.get("custom_vision", True))
    return True


# 为避免多路并发触发上游限流或卡死，统一采用「全题本地缓存 + 严格逐批串行推理」：
# 第 1 批拿到答案并写入本地缓存后，再发送第 2 批，以此类推（整卷模式下仍支持边推边填）。
PROVIDER_CONCURRENCY_PROFILES: dict[str, dict[str, int]] = {
    "DeepSeek API": {"default": 1, "max": 1},
    "千问 API": {"default": 1, "max": 1},
    "智谱 API": {"default": 1, "max": 1},
    "豆包 API": {"default": 1, "max": 1},
    "Kimi API": {"default": 1, "max": 1},
    "MiniMax API": {"default": 1, "max": 1},
    "自定义 API": {"default": 1, "max": 1},
    "Antigravity (Gemini)": {"default": 1, "max": 1},
    "Antigravity (agy)": {"default": 1, "max": 1},
    "Claude Code (Claude)": {"default": 1, "max": 1},
    "Claude Code (claude)": {"default": 1, "max": 1},
    "Codex (ChatGPT)": {"default": 1, "max": 1},
    "Codex (codex)": {"default": 1, "max": 1},
}

_HEAVY_QTYPE_KEYWORDS = (
    "简答",
    "计算",
    "论述",
    "问答",
    "材料",
    "阅读",
    "编程",
    "证明",
    "案例",
    "主观",
    "分析",
    "作文",
    "综合",
    "翻译",
    "应用",
)


def get_provider_concurrency(provider: str, config: dict[str, Any] | None = None) -> int:
    """Sequential batching always keeps at most 1 AI request in flight."""
    return 1


def _sanitize_question_for_cache(q: dict[str, Any]) -> dict[str, Any]:
    """Strip bulky base64 payloads while preserving full question text, metadata, and screenshot paths."""
    return {
        "id": str(q.get("id", "")),
        "type": str(q.get("type") or ""),
        "text": str(q.get("text") or ""),
        "image": str(q.get("image") or ""),
        "hasImg": bool(q.get("hasImg")),
        "hasFontSecret": bool(q.get("hasFontSecret")),
        "sig": str(q.get("sig") or ""),
    }


def save_question_cache(
    questions: list[dict[str, Any]],
    batches: list[list[dict[str, Any]]],
    answers: dict[str, Any] | None = None,
    meta: dict[str, Any] | None = None,
    cache_path: Path | None = None,
) -> Path:
    """Atomically persist all extracted questions, batch plan, and accumulated answers to local cache."""
    target = Path(cache_path) if cache_path is not None else QUESTION_CACHE_FILE
    target.parent.mkdir(parents=True, exist_ok=True)
    sanitized = [_sanitize_question_for_cache(q) for q in questions]
    payload: dict[str, Any] = {
        "updated_at": time.strftime("%Y-%m-%d %H:%M:%S"),
        "meta": dict(meta or {}),
        "total_questions": len(sanitized),
        "total_batches": len(batches),
        "batch_ranges": [
            {
                "batch": idx + 1,
                "count": len(b),
                "range": _format_batch_range(b),
                "ids": [str(q.get("id", "")) for q in b],
            }
            for idx, b in enumerate(batches)
        ],
        "questions": sanitized,
        "answers": dict(answers or {}),
    }
    tmp = target.with_name(f".{target.name}.tmp")
    tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(tmp, target)
    return target


def load_question_cache(cache_path: Path | None = None) -> dict[str, Any]:
    """Read the most recent local question & answer cache if present."""
    target = Path(cache_path) if cache_path is not None else QUESTION_CACHE_FILE
    if not target.exists():
        return {}
    try:
        data = json.loads(target.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def _is_heavy_thinking_config(config: dict[str, Any]) -> bool:
    provider = config.get("ai_provider", "DeepSeek API")
    api_target = PROVIDER_TO_API_TARGET.get(provider)
    if api_target:
        spec = OPENAI_API_SPECS[api_target]
        model = (config.get(spec["model_field"]) or "").strip().lower()
        ef = (config.get(spec["effort_field"]) or "").strip().lower()
        return ef in ("enabled", "high", "xhigh", "max") or any(k in model for k in ("reasoner", "thinking", "qwq", "glm-z1"))
    if provider in ("Antigravity (Gemini)", "Antigravity (agy)"):
        ef = (config.get("agy_effort") or "").strip().lower()
        m = (config.get("agy_model") or "").strip().lower()
        return ef in ("high", "xhigh", "max", "ultra") or m.endswith(("-high", "-xhigh", "-max"))
    if provider in ("Claude Code (Claude)", "Claude Code (claude)"):
        ef = (config.get("claude_effort") or "").strip().lower()
        return ef in ("high", "max")
    if provider in ("Codex (ChatGPT)", "Codex (codex)"):
        ef = (config.get("codex_effort") or "").strip().lower()
        return ef in ("high", "xhigh", "max", "ultra")
    return False


def _estimate_question_weight(q: dict[str, Any]) -> float:
    """Estimate relative reasoning/token cost of a single question for smart batching."""
    qtype = str(q.get("type") or "").strip()
    if any(k in qtype for k in _HEAVY_QTYPE_KEYWORDS):
        w = 2.2
    elif "填空" in qtype:
        w = 1.3
    elif "多选" in qtype:
        w = 1.1
    elif "单选" in qtype or "判断" in qtype or "选词" in qtype:
        w = 1.0
    else:
        w = 1.2

    img_count = max(
        len(q.get("images_b64") or []) if isinstance(q.get("images_b64"), list) else 0,
        len(q.get("images") or []) if isinstance(q.get("images"), list) else 0,
        1 if (q.get("image_b64") or q.get("image")) else 0,
    )
    if img_count > 0:
        w += 0.8 * img_count

    text_len = len(str(q.get("text") or ""))
    if text_len > 500:
        w += min(1.8, ((text_len - 500) / 500.0) * 0.35)
    return w


def split_questions_into_batches(
    questions: list[dict[str, Any]],
    config: dict[str, Any],
) -> list[list[dict[str, Any]]]:
    """Split a large exam into larger, evenly balanced batches to minimize CLI cold-start overhead."""
    if not questions:
        return []
    heavy_thinking = _is_heavy_thinking_config(config)
    # 智能分批上限：
    # - 标准/低中思考：每批最多 35 题 / 权重 40 / 最多 16 张图
    # - 高深度思考（high / max / reasoner / thinking）：每批最多 20 题 / 权重 22 / 最多 8 张图
    #   （例如 12 张字体混淆高清图会自动均匀拆分为 6+6，既降低手机后台断连风险又能边推边填）
    max_weight = 22.0 if heavy_thinking else 40.0
    max_items = 20 if heavy_thinking else 35
    max_images = 8 if heavy_thinking else 16

    weights = [_estimate_question_weight(q) for q in questions]
    img_counts = [
        max(
            len(q.get("images_b64") or []) if isinstance(q.get("images_b64"), list) else 0,
            len(q.get("images") or []) if isinstance(q.get("images"), list) else 0,
            1 if (q.get("image_b64") or q.get("image")) else 0,
        )
        for q in questions
    ]
    total_w = sum(weights)
    total_imgs = sum(img_counts)
    if len(questions) <= max_items and total_w <= max_weight and total_imgs <= max_images:
        return [list(questions)]

    # 先按上限估算最少批次数 k，再将总权重/图片数均匀分配到 k 批，避免出现“8+1”的畸形尾批
    k = max(
        math.ceil(len(questions) / max_items),
        math.ceil(total_w / max_weight),
        math.ceil(total_imgs / max_images) if total_imgs > 0 else 1,
    )
    target_w = total_w / k

    batches: list[list[dict[str, Any]]] = []
    cur_batch: list[dict[str, Any]] = []
    cur_weight = 0.0
    cur_imgs = 0

    for idx, (q, qw, q_img_cnt) in enumerate(zip(questions, weights, img_counts)):
        remaining_items = len(questions) - idx
        remaining_slots = k - len(batches)
        if cur_batch and remaining_slots > 1:
            slot_target_n = math.ceil((remaining_items + len(cur_batch)) / remaining_slots)
            over_hard = (
                len(cur_batch) >= max_items
                or (cur_weight + qw > max_weight)
                or (q_img_cnt > 0 and cur_imgs + q_img_cnt > max_images)
            )
            over_balanced = len(cur_batch) >= slot_target_n or (cur_weight + qw > target_w * 1.12 and cur_weight >= target_w * 0.72)
            # 仅当剩余题目足够填满剩余批次时才切分
            if (over_hard or over_balanced) and remaining_items >= remaining_slots:
                batches.append(cur_batch)
                cur_batch = [q]
                cur_weight = qw
                cur_imgs = q_img_cnt
                continue
        cur_batch.append(q)
        cur_weight += qw
        cur_imgs += q_img_cnt

    if cur_batch:
        batches.append(cur_batch)
    return batches


def _is_fatal_ai_error(exc: BaseException) -> bool:
    """Detect permanent auth/config errors that should fail fast instead of retrying/splitting."""
    msg = str(exc or "").lower()
    if "未配置" in msg and "api" in msg and "key" in msg:
        return True
    fatal_markers = (
        "未配置 deepseek api key",
        "http 401",
        "http 402",
        "http 403",
        "invalid api key",
        "insufficient balance",
        "未检测到",
        "未知的 ai 引擎",
        "不支持识图，而本题包含字体混淆",
        "检测到错误程序",
    )
    return any(m in msg for m in fatal_markers)


def _is_rate_limit_error(exc: BaseException) -> bool:
    msg = str(exc or "").lower()
    return any(k in msg for k in ("http 429", "rate limit", "too many requests", "resource exhausted", "overloaded"))


def _is_transient_network_error(exc: BaseException) -> bool:
    """Detect mobile background/network drops (e.g. Errno 103, EOF, reset) worth retrying before splitting."""
    if isinstance(exc, urllib.error.HTTPError):
        return int(getattr(exc, "code", 0) or 0) in (502, 503, 504)
    if isinstance(
        exc,
        (
            ConnectionResetError,
            ConnectionAbortedError,
            BrokenPipeError,
            TimeoutError,
            urllib.error.URLError,
        ),
    ):
        return True
    msg = str(exc or "").lower()
    return any(
        k in msg
        for k in (
            "errno 103",
            "software caused connection abort",
            "connection reset",
            "unexpected_eof",
            "eof occurred",
            "remote end closed",
            "broken pipe",
            "timed out",
            "temporarily unavailable",
        )
    )


def _run_single_ai_call(
    questions: list[dict[str, Any]],
    config: dict[str, Any],
    on_log: Callable[[str], None] | None = None,
    should_stop: Callable[[], bool] | None = None,
) -> dict[str, Any]:
    """Execute one raw AI request for a single batch and parse its JSON response."""
    provider = config.get("ai_provider", "DeepSeek API")
    api_target = PROVIDER_TO_API_TARGET.get(provider)
    if api_target:
        content = _call_openai_api(api_target, questions, config, on_log=on_log)
    elif provider in ("Antigravity (Gemini)", "Antigravity (agy)"):
        prompt = build_text_prompt(questions, include_local_images=True)
        content = invoke_cli_prompt("agy", prompt, config, should_stop=should_stop)
    elif provider in ("Claude Code (Claude)", "Claude Code (claude)"):
        prompt = build_text_prompt(questions, include_local_images=True)
        content = invoke_cli_prompt("claude", prompt, config, should_stop=should_stop)
    elif provider in ("Codex (ChatGPT)", "Codex (codex)"):
        prompt = build_text_prompt(questions, include_local_images=True)
        img_paths: list[str] = []
        for q in questions:
            img_paths.extend(_get_question_image_paths(q))
        content = invoke_cli_prompt("codex", prompt, config, images=img_paths, should_stop=should_stop)
    else:
        raise ValueError(f"未知的 AI 引擎: {provider}")
    return extract_json_object(content)


def _format_batch_range(batch: list[dict[str, Any]]) -> str:
    if not batch:
        return ""
    first_id = str(batch[0].get("id", "?"))
    last_id = str(batch[-1].get("id", "?"))
    return f"第 {first_id} 题" if len(batch) == 1 else f"第 {first_id}~{last_id} 题"


def _run_batch_with_retry(
    batch: list[dict[str, Any]],
    config: dict[str, Any],
    batch_label: str,
    log_msg: Callable[[str], None],
    should_stop: Callable[[], bool] | None = None,
    depth: int = 0,
) -> dict[str, Any]:
    """Run one batch with 429 backoff, missing-ID补漏, and automatic binary-split fallback on timeout/error."""
    if should_stop and should_stop():
        return {}

    last_exc: BaseException | None = None
    max_attempts = 3
    for attempt in range(max_attempts):
        if should_stop and should_stop():
            return {}
        try:
            parsed = _run_single_ai_call(batch, config, on_log=log_msg, should_stop=should_stop)
            # 规范化 key 为字符串
            normalized: dict[str, Any] = {str(k): v for k, v in parsed.items()}

            # 补漏机制：若一批返回了部分答案但漏掉少数题号，自动只针对漏题补问 1 次
            if len(batch) > 1 and depth < 2 and not (should_stop and should_stop()):
                missing = [q for q in batch if str(q.get("id")) not in normalized]
                if 0 < len(missing) < len(batch):
                    log_msg(
                        f"  [补漏] {batch_label} 遗漏 {len(missing)} 题（{', '.join(str(m['id']) for m in missing)}），正在自动补问..."
                    )
                    try:
                        patch = _run_single_ai_call(missing, config, on_log=log_msg, should_stop=should_stop)
                        for k, v in patch.items():
                            normalized[str(k)] = v
                    except Exception as patch_err:
                        log_msg(f"  [补漏失败] {batch_label} 漏题补问未成功: {patch_err}")
            return normalized
        except Exception as exc:
            if should_stop and should_stop():
                return {}
            last_exc = exc
            if _is_fatal_ai_error(exc):
                raise
            if _is_rate_limit_error(exc) and attempt + 1 < max_attempts:
                wait_s = 2.5 * (attempt + 1)
                log_msg(f"  [限流退避] {batch_label} 触发频率限制，{wait_s:.1f}s 后重试...")
                if not _sleep_cancelable(wait_s, should_stop):
                    return {}
                continue
            if _is_transient_network_error(exc) and attempt + 1 < max_attempts:
                wait_s = 2.0 * (attempt + 1)
                log_msg(
                    f"  [网络重连] {batch_label} 遇到连接中断（{str(exc)[:80]}），{wait_s:.0f}s 后重试 ({attempt + 1}/{max_attempts - 1})..."
                )
                if not _sleep_cancelable(wait_s, should_stop):
                    return {}
                continue
            # JSON 截断或重试后仍异常 -> 跳出尝试二分降级
            break

    # 自动二分降级：把失败批次对半拆成两小批分别求解，彻底避免大题拖垮整批超时
    if len(batch) > 1 and depth < 4 and not (should_stop and should_stop()):
        mid = len(batch) // 2
        left, right = batch[:mid], batch[mid:]
        log_msg(
            f"  [降级拆分] {batch_label}（{_format_batch_range(batch)}）异常（{str(last_exc)[:90]}），"
            f"自动对半拆分为 {len(left)} + {len(right)} 题继续推理..."
        )
        merged: dict[str, Any] = {}
        merged.update(
            _run_batch_with_retry(
                left, config, f"{batch_label}-左半", log_msg, should_stop=should_stop, depth=depth + 1
            )
        )
        if not (should_stop and should_stop()):
            merged.update(
                _run_batch_with_retry(
                    right, config, f"{batch_label}-右半", log_msg, should_stop=should_stop, depth=depth + 1
                )
            )
        if merged:
            return merged

    if last_exc is not None:
        raise last_exc
    return {}


_RE_COMPACT_OPTION_LETTERS = re.compile(r"^[A-Ha-h]{2,8}$")
_RE_SEPARATED_OPTION_LETTERS = re.compile(
    r"^[A-Ha-h](?:\s*[,，、;；|/+\\\-→>＞\s]+\s*[A-Ha-h])+$"
)
_RE_SINGLE_OPTION_LETTER = re.compile(r"^[A-Ha-h]$")


def normalize_answer_for_question(q: dict[str, Any] | None, raw_val: Any) -> Any:
    """Deterministically normalize AI answers by question type (e.g., split 'ABCD' for multi-choice).

    Strictly skips composite questions (where one element like 'ACD' belongs to one sub-question)
    and fill-in-the-blank / subjective questions (where literal text like 'AB' may be a real answer).
    """
    if raw_val is None or not isinstance(q, dict):
        return raw_val
    qtype = str(q.get("type") or "").strip()
    if not qtype:
        return raw_val
    if any(k in qtype for k in ("完型", "完形", "阅读", "材料", "复合")):
        return raw_val
    is_multi = ("多选" in qtype) or ("不定项" in qtype)
    is_sort = "排序" in qtype
    if not (is_multi or is_sort):
        return raw_val

    if isinstance(raw_val, list):
        items = [str(x).strip() for x in raw_val if x is not None and str(x).strip()]
    elif isinstance(raw_val, str):
        s = raw_val.strip()
        items = [s] if s else []
    else:
        return raw_val
    if not items:
        return raw_val

    out: list[str] = []
    for item in items:
        if _RE_SINGLE_OPTION_LETTER.fullmatch(item):
            tokens = [item.upper()]
        elif _RE_COMPACT_OPTION_LETTERS.fullmatch(item):
            tokens = [ch.upper() for ch in item]
        elif _RE_SEPARATED_OPTION_LETTERS.fullmatch(item):
            tokens = [ch.upper() for ch in re.findall(r"[A-Ha-h]", item)]
        else:
            tokens = [item]
        for tok in tokens:
            if tok not in out:
                out.append(tok)
    return out if out else raw_val


def _order_answers_for_questions(
    questions: list[dict[str, Any]],
    raw_answers: dict[str, Any],
) -> dict[str, Any]:
    """Order answer dict strictly by original question sequence and normalize by question type."""
    ordered: dict[str, Any] = {}
    for q in questions:
        qid = str(q.get("id"))
        if qid in raw_answers:
            ordered[qid] = normalize_answer_for_question(q, raw_answers[qid])
    for k, v in raw_answers.items():
        ks = str(k)
        if ks not in ordered:
            ordered[ks] = v
    return ordered


def _sleep_cancelable(seconds: float, should_stop: Callable[[], bool] | None) -> bool:
    """Cancelable sleep helper; returns False if stop was requested."""
    if seconds <= 0:
        return not (should_stop and should_stop())
    end = time.time() + seconds
    while time.time() < end:
        if should_stop and should_stop():
            return False
        time.sleep(min(0.1, max(0.0, end - time.time())))
    return not (should_stop and should_stop())


def run_ai_inference(
    questions: list[dict[str, Any]],
    config: dict[str, Any],
    on_log: Callable[[str], None] | None = None,
    on_progress: Callable[[int, int, int, int], None] | None = None,
    should_stop: Callable[[], bool] | None = None,
    on_batch_ready: Callable[[int, int, list[dict[str, Any]], dict[str, Any]], None] | None = None,
    cache_meta: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Cache all questions locally first, then run strictly sequential batch-by-batch AI inference."""
    if not questions:
        return {}
    provider = config.get("ai_provider", "DeepSeek API")

    def log_msg(msg: str) -> None:
        if on_log:
            on_log(msg)

    api_target = PROVIDER_TO_API_TARGET.get(provider)

    img_cnt = sum(1 for q in questions if q.get("image_b64") or q.get("image"))
    img_part = f"，附图: {img_cnt} 张" if img_cnt > 0 else ""
    detail = ""
    if provider in ("Antigravity (Gemini)", "Antigravity (agy)"):
        m = (config.get("agy_model") or "").strip() or "默认"
        ef = (config.get("agy_effort") or "").strip() or "默认"
        detail = f"（模型: {m}，思考深度: {ef}{img_part}）"
    elif provider in ("Claude Code (Claude)", "Claude Code (claude)"):
        m = (config.get("claude_model") or "").strip() or "默认"
        ef = (config.get("claude_effort") or "").strip() or "默认"
        detail = f"（模型: {m}，思考深度: {ef}{img_part}）"
    elif provider in ("Codex (ChatGPT)", "Codex (codex)"):
        m = (config.get("codex_model") or "").strip() or "默认"
        ef = (config.get("codex_effort") or "").strip() or "默认"
        detail = f"（模型: {m}，思考深度: {ef}{img_part}）"
    elif api_target:
        spec = OPENAI_API_SPECS[api_target]
        m = (config.get(spec["model_field"]) or spec["default_model"]).strip()
        ef = (config.get(spec["effort_field"]) or "").strip() or "默认"
        detail = f"（模型: {m}，思考深度: {ef}{img_part}）"

    batches = split_questions_into_batches(questions, config)
    total_batches = len(batches)
    total_questions = len(questions)
    size_summary = "+".join(str(len(b)) for b in batches)
    cache_info: dict[str, Any] = {**(cache_meta or {}), "provider": provider}

    # 1. 开始推理前一次性将全部题目写入本地缓存（data/question_cache.json）
    try:
        cached_path = save_question_cache(questions, batches, answers={}, meta=cache_info)
        if total_batches > 1:
            log_msg(
                f"已将全部 {total_questions} 道题目写入本地缓存（{cached_path.name}），拆分为 {total_batches} 批（{size_summary}）按顺序逐批发送给 AI。"
            )
        else:
            log_msg(f"已将全部 {total_questions} 道题目写入本地缓存（{cached_path.name}）。")
    except Exception as cache_err:
        log_msg(f"[提示] 写入本地题目缓存失败（不影响继续作答）: {cache_err}")

    start_t = time.time()

    # 小中卷子（仅 1 批）：直接单次调用，完成后更新本地缓存答案
    if total_batches == 1:
        log_msg(f"正在调用 [{provider}]{detail} 进行分析，共 {total_questions} 题...")
        parsed = _run_batch_with_retry(
            batches[0], config, "第 1/1 批", log_msg, should_stop=should_stop, depth=0
        )
        ordered = _order_answers_for_questions(batches[0], parsed)
        if ordered:
            try:
                save_question_cache(questions, batches, answers=ordered, meta=cache_info)
            except Exception:
                pass
        if on_batch_ready and ordered and not (should_stop and should_stop()):
            on_batch_ready(0, 1, batches[0], ordered)
        if on_progress:
            on_progress(1, 1, len(ordered), total_questions)
        elapsed = time.time() - start_t
        log_msg(f"[{provider}] 推理完成，耗时 {elapsed:.1f}s")
        return ordered

    # 2. 多批大卷：严格逐批顺序发送（第 1 批返回答案并落盘后再发第 2 批，彻底避免并发限流与卡死）
    log_msg(
        f"开始逐批调用 [{provider}]{detail}：共 {total_questions} 题 → 分为 {total_batches} 批（{size_summary}，严格逐批串行，每批返回答案后再发下一批）..."
    )

    merged_answers: dict[str, Any] = {}
    batch_errors: list[tuple[str, BaseException]] = []
    done_batches = 0
    done_questions = 0

    for idx, batch in enumerate(batches):
        if should_stop and should_stop():
            break
        label = f"第 {idx + 1}/{total_batches} 批"
        rng = _format_batch_range(batch)
        log_msg(f"  [逐批发送] 正在发送 {label}（{rng}，共 {len(batch)} 题）给 [{provider}]...")
        bt0 = time.time()
        try:
            res = _run_batch_with_retry(
                batch, config, label, log_msg, should_stop=should_stop, depth=0
            )
            if should_stop and should_stop():
                break
            b_elapsed = time.time() - bt0
            part = _order_answers_for_questions(batch, res)
            merged_answers.update(part)
            done_batches += 1
            done_questions += len(batch)

            ordered_snapshot = _order_answers_for_questions(questions, merged_answers)
            try:
                save_question_cache(questions, batches, answers=ordered_snapshot, meta=cache_info)
            except Exception:
                pass

            if part:
                batch_ids = {str(q.get("id")) for q in batch}
                matched_cnt = sum(1 for k in part if str(k) in batch_ids)
                log_msg(
                    f"  [批次完成] {label}（{rng}，共 {matched_cnt}/{len(batch)} 题）耗时 {b_elapsed:.1f}s，已同步到本地缓存"
                )
            if on_batch_ready and part and not (should_stop and should_stop()):
                on_batch_ready(idx, total_batches, batch, part)
            if on_progress:
                on_progress(done_batches, total_batches, done_questions, total_questions)
        except Exception as exc:
            if should_stop and should_stop():
                break
            if _is_fatal_ai_error(exc):
                raise
            batch_errors.append((label, exc))
            done_batches += 1
            log_msg(f"  [批次失败] {label}（{rng}）未能获得答案: {exc}")
            if on_progress:
                on_progress(done_batches, total_batches, done_questions, total_questions)

    elapsed = time.time() - start_t
    if should_stop and should_stop():
        return _order_answers_for_questions(questions, merged_answers)

    if not merged_answers and batch_errors:
        first_lbl, first_exc = batch_errors[0]
        raise RuntimeError(f"所有批次均推理失败（{first_lbl}: {first_exc}）")

    ordered_all = _order_answers_for_questions(questions, merged_answers)
    if batch_errors:
        log_msg(
            f"[{provider}] 逐批推理结束（总耗时 {elapsed:.1f}s）：已获取 {len(ordered_all)}/{total_questions} 题答案，{len(batch_errors)} 批失败已跳过。"
        )
    else:
        log_msg(
            f"[{provider}] 逐批推理全部完成（共 {total_batches} 批，总耗时 {elapsed:.1f}s，共 {len(ordered_all)} 题）！"
        )
    return ordered_all


def recognize_gesture_from_image(
    image_path: str,
    image_b64: str,
    mime: str,
    config: dict[str, Any],
    provider_override: str = "",
    on_log: Callable[[str], None] | None = None,
) -> str:
    """Use the selected multimodal AI engine to recognize a 3x3 Chaoxing gesture sequence (1-9)."""
    provider = (provider_override or config.get("ai_provider") or "DeepSeek API").strip()

    def log_msg(msg: str) -> None:
        if on_log:
            on_log(msg)

    prompt_text = (
        "这是一张超星学习通【手势签到】的 3x3 九宫格图案照片或截图。\n"
        "九宫格点位编号严格固定为：\n"
        "1 2 3\n"
        "4 5 6\n"
        "7 8 9\n"
        "请仔细辨认图中手势连线的起点、方向箭头与经过的每一个圆点（按先后顺序，不能重复，通常是4~9个数字）。\n"
        '严格只输出一个纯 JSON 对象，不要输出任何额外解释，格式：{"gesture": "1235789"}'
    )
    log_msg(f"正在调用 [{provider}] 识别手势签到图案...")

    api_target = PROVIDER_TO_API_TARGET.get(provider)
    if api_target:
        spec = OPENAI_API_SPECS[api_target]
        disp = spec["display_name"]
        api_key = (config.get(spec["key_field"]) or "").strip()
        if not api_key:
            raise ValueError(f"请先在「账号与 AI 设置」填写 {disp} Key，或切换其他 AI 引擎。")
        chat_url, _models_url = _resolve_openai_api_urls(api_target, config)
        model = (config.get(spec["model_field"]) or spec["default_model"]).strip()
        payload: dict[str, Any] = {
            "model": model,
            "messages": [
                {
                    "role": "user",
                    "content": [
                        {"type": "text", "text": prompt_text},
                        {"type": "image_url", "image_url": {"url": f"data:{mime or 'image/png'};base64,{image_b64}"}},
                    ],
                }
            ],
        }
        effort = (config.get(spec["effort_field"]) or "").strip().lower()
        if spec["thinking_mode"] == "deepseek" and effort in ("none", "low", "medium", "high", "max"):
            payload["reasoning_effort"] = effort
        try:
            content = _post_openai_chat(chat_url, payload, api_key, 120)
        except urllib.error.HTTPError as e:
            err_body = e.read().decode("utf-8", errors="replace")
            if _is_optional_param_http_error(e.code, err_body) and not _is_unsupported_vision_http_error(e.code, err_body):
                try:
                    content = _post_openai_chat(chat_url, _strip_optional_chat_params(payload), api_key, 120)
                except urllib.error.HTTPError as e2:
                    err2 = e2.read().decode("utf-8", errors="replace")
                    raise RuntimeError(
                        f"当前 {disp} 模型 [{model}] 识图失败（HTTP {e2.code}），可能不支持多模态图片输入，请切换支持识图的模型或 AI 引擎。详情: {err2[:200]}"
                    ) from e2
            else:
                raise RuntimeError(
                    f"当前 {disp} 模型 [{model}] 识图失败（HTTP {e.code}），可能不支持多模态图片输入，请切换支持识图的模型或 AI 引擎。详情: {err_body[:200]}"
                ) from e
    elif provider in ("Antigravity (Gemini)", "Antigravity (agy)"):
        full_prompt = f"{prompt_text}\n[请直接读取本地图片文件分析九宫格轨迹: {image_path}]"
        content = invoke_cli_prompt("agy", full_prompt, config)
    elif provider in ("Claude Code (Claude)", "Claude Code (claude)"):
        full_prompt = f"{prompt_text}\n[请直接读取本地图片文件分析九宫格轨迹: {image_path}]"
        content = invoke_cli_prompt("claude", full_prompt, config)
    elif provider in ("Codex (ChatGPT)", "Codex (codex)"):
        full_prompt = f"{prompt_text}\n[请结合附带图片分析九宫格轨迹: {image_path}]"
        content = invoke_cli_prompt("codex", full_prompt, config, images=[image_path])
    else:
        raise ValueError(f"未知的 AI 引擎: {provider}")

    raw_seq = ""
    try:
        obj = extract_json_object(content)
        raw_seq = str(obj.get("gesture") or obj.get("code") or obj.get("signCode") or "")
    except Exception:
        m = re.search(r"\b([1-9]{3,9})\b", content or "")
        if m:
            raw_seq = m.group(1)

    # Deduplicate while preserving order, keeping only digits 1-9
    digits: list[str] = []
    for ch in raw_seq:
        if "1" <= ch <= "9" and ch not in digits:
            digits.append(ch)
    seq = "".join(digits)
    if len(seq) < 3:
        raise ValueError(f"AI 未能从图片中识别出有效的九宫格手势序列（原始输出: {(content or '')[:120]}）")
    log_msg(f"[{provider}] 识别手势序列: {seq}")
    return seq


def _is_non_language_model_item(item: dict[str, Any]) -> bool:
    mid = str(item.get("id") or "").strip().lower()
    if not mid:
        return True
    if any(bad in mid for bad in _NON_CHAT_MODEL_MARKERS):
        return True
    if _NON_CHAT_MODEL_WORD_RE.search(mid):
        return True

    # Check explicit metadata fields returned by some providers/gateways
    for field in ("type", "task_type", "model_type", "domain", "endpoint"):
        val = str(item.get(field) or "").strip().lower()
        if val and any(bad in val for bad in _NON_CHAT_META_TYPES):
            return True

    out_mods = item.get("output_modalities")
    if isinstance(out_mods, list) and out_mods:
        mods_l = {str(x or "").strip().lower() for x in out_mods}
        if "text" not in mods_l:
            return True

    arch = item.get("architecture")
    if isinstance(arch, dict):
        arch_out = arch.get("output_modalities")
        if isinstance(arch_out, list) and arch_out:
            mods_l = {str(x or "").strip().lower() for x in arch_out}
            if "text" not in mods_l:
                return True
        modality_str = str(arch.get("modality") or "").strip().lower()
        if "->" in modality_str:
            out_part = modality_str.split("->", 1)[1]
            if "text" not in out_part:
                return True

    return False


def _filter_language_models(target: str, raw_items: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Filter raw OpenAI-compatible /models items down to language/multimodal-chat models only."""
    seen: set[str] = set()
    kept: list[dict[str, Any]] = []
    for item in raw_items or []:
        if not isinstance(item, dict):
            continue
        mid = str(item.get("id") or "").strip()
        if not mid or mid in seen:
            continue
        seen.add(mid)
        if not _is_non_language_model_item(item):
            kept.append(item)
    kept.sort(key=lambda x: str(x.get("id") or "").strip().lower())
    return kept


def _filter_chat_model_ids(raw_ids: list[str]) -> list[str]:
    items = _filter_language_models("", [{"id": str(m or "").strip()} for m in (raw_ids or [])])
    return [str(it["id"]).strip() for it in items if it.get("id")]


def _fetch_openai_api_models_with_profiles(
    target: str,
    config: dict[str, Any],
    timeout_sec: int = 15,
) -> tuple[list[str], bool, dict[str, dict[str, Any]]]:
    """Fetch language models and per-model thinking profiles from an OpenAI-compatible API."""
    spec = OPENAI_API_SPECS[target]
    disp = spec["display_name"]
    chat_url, models_url = _resolve_openai_api_urls(target, config)
    api_key = (config.get(spec["key_field"]) or "").strip()
    if not api_key:
        raise ValueError(f"请先填写 {disp} Key 再刷新模型列表。")

    req = urllib.request.Request(
        models_url,
        headers={"Authorization": f"Bearer {api_key}"},
        method="GET",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
            data = json.loads(resp.read().decode("utf-8", errors="replace"))
        raw_list = data.get("data") if isinstance(data, dict) else data
        raw_items = [item for item in (raw_list or []) if isinstance(item, dict) and item.get("id")]
        filtered_items = _filter_language_models(target, raw_items)
        if filtered_items:
            models = [str(item["id"]).strip() for item in filtered_items]
            profiles = {
                str(item["id"]).strip(): get_api_model_thinking_profile(target, str(item["id"]).strip(), item)
                for item in filtered_items
            }
            cached_profiles = get_all_cached_api_profiles_by_target(config).get(target, {})
            for mid, cprof in cached_profiles.items():
                if mid in profiles:
                    profiles[mid] = cprof
            return models, False, profiles
    except urllib.error.HTTPError as e:
        err_body = e.read().decode("utf-8", errors="replace")
        if e.code in (401, 403):
            raise RuntimeError(f"HTTP {e.code}: {err_body[:200]}") from e
        if e.code not in (404, 405):
            raise RuntimeError(f"HTTP {e.code}: {err_body[:200]}") from e

    # /models 返回 404/405 或空列表时（例如部分智谱/火山方舟 Key 仅开通对话接口），用极简 1-token 对话探测鉴权
    probe_model = (config.get(spec["model_field"]) or spec["default_model"]).strip() or spec["default_model"]
    probe_payload: dict[str, Any] = {
        "model": probe_model,
        "messages": [{"role": "user", "content": "hi"}],
        "max_tokens": 1,
    }
    try:
        _post_openai_chat(chat_url, probe_payload, api_key, timeout_sec)
        presets = list(spec["presets"])
        if probe_model and probe_model not in presets:
            presets.insert(0, probe_model)
        profiles = {m: get_api_model_thinking_profile(target, m) for m in presets}
        return presets, True, profiles
    except urllib.error.HTTPError as e:
        err_body = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP {e.code}: {err_body[:200]}") from e


def _fetch_openai_api_models(target: str, config: dict[str, Any], timeout_sec: int = 15) -> tuple[list[str], bool]:
    """Backward-compatible wrapper returning (models, used_presets_fallback)."""
    models, used_fb, _profiles = _fetch_openai_api_models_with_profiles(target, config, timeout_sec=timeout_sec)
    return models, used_fb


CODEX_MODEL_CATALOG_TIMEOUT_SEC = 30


def _run_codex_catalog_command(cmd: list[str], timeout_sec: int) -> str:
    """Run `codex debug models` (without --bundled) so Codex refreshes its live catalog."""
    try:
        result = subprocess.run(
            cmd,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout_sec,
            **hidden_subprocess_kwargs(),
        )
    except FileNotFoundError as e:
        raise RuntimeError(f"未找到 Codex CLI: {cmd[0]}") from e
    except PermissionError as e:
        raise RuntimeError(f"无法执行 Codex CLI（{cmd[0]}）：{e}") from e
    except subprocess.TimeoutExpired as e:
        raise RuntimeError(
            f"Codex 模型列表获取超时（{timeout_sec} 秒），请检查网络后重试。"
        ) from e

    stdout = (result.stdout or "").strip()
    stderr = (result.stderr or "").strip()
    if result.returncode != 0 and not stdout:
        low = stderr.lower()
        if any(
            hint in low
            for hint in (
                "unrecognized subcommand",
                "unknown subcommand",
                "unexpected argument",
                "unknown command",
            )
        ):
            raise RuntimeError("当前 Codex CLI 版本过旧，不支持联网刷新模型列表，请先更新 Codex CLI。")
        raise RuntimeError(
            f"Codex 模型列表获取失败（退出码 {result.returncode}）：{stderr[:240] or '无错误详情'}"
        )
    return stdout


def fetch_codex_models_online(
    config: dict[str, Any],
    command_runner: Callable[[list[str], int], str] | None = None,
    timeout_sec: int = CODEX_MODEL_CATALOG_TIMEOUT_SEC,
) -> list[dict[str, Any]]:
    """Fetch the live Codex model catalog online and persist it for subsequent UI loads."""
    bin_path = resolve_cli_binary(
        config.get("codex_path", "codex"),
        "Codex (ChatGPT)",
        source=config.get("codex_source", "auto"),
        target_hint="codex",
    )
    cmd = [bin_path, "debug", "models"]
    try:
        raw = (
            command_runner(cmd, timeout_sec)
            if command_runner is not None
            else _run_codex_catalog_command(cmd, timeout_sec)
        )
    except subprocess.TimeoutExpired as e:
        raise RuntimeError(
            f"Codex 模型列表获取超时（{timeout_sec} 秒），请检查网络后重试。"
        ) from e
    except PermissionError as e:
        raise RuntimeError(f"无法执行 Codex CLI（{bin_path}）：{e}") from e
    except FileNotFoundError as e:
        raise RuntimeError(f"未找到 Codex CLI: {bin_path}") from e

    default_model, _ = read_codex_cli_defaults()
    models = parse_codex_models_payload(raw, default_model=default_model, include_hidden=False)
    if not models:
        raise RuntimeError(
            "Codex 返回的模型列表为空，请确认已登录 Codex 账号；"
            "若仍为空，请更新 Codex CLI 后重试。"
        )
    save_codex_models_snapshot(models)
    # Prefer the just-fetched catalog for this response even if the snapshot write failed.
    return load_codex_models(prefetched_models=models)


def _run_claude_initialize_command(cmd: list[str], timeout_sec: int, env: dict[str, str] | None = None) -> str:
    """Spawn Claude CLI in stream-json mode and send a control_request initialize handshake."""
    init_req = json.dumps(
        {
            "type": "control_request",
            "request_id": "neo_init",
            "request": {"subtype": "initialize"},
        }
    ) + "\n"
    proc = subprocess.Popen(
        cmd,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace",
        env=env,
        **hidden_subprocess_kwargs(),
    )
    collected: list[str] = []
    try:
        if proc.stdin:
            proc.stdin.write(init_req)
            proc.stdin.flush()
        deadline = time.time() + max(1, int(timeout_sec))
        while time.time() < deadline:
            if proc.stdout is None:
                break
            line = proc.stdout.readline()
            if not line:
                break
            collected.append(line)
            if "control_response" in line and ("neo_init" in line or "models" in line):
                break
        return "".join(collected)
    finally:
        try:
            proc.terminate()
            proc.wait(timeout=2)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass


def fetch_claude_models_online(
    config: dict[str, Any],
    command_runner: Callable[[list[str], int], str] | None = None,
    timeout_sec: int = 20,
) -> list[dict[str, Any]]:
    """Fetch live Claude Code available models and supportedEffortLevels via stream-json initialize."""
    bin_path = resolve_cli_binary(
        config.get("claude_path", "claude"),
        "Claude Code (Claude)",
        source=config.get("claude_source", "auto"),
        target_hint="claude",
    )
    cmd = [bin_path, "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose"]
    try:
        raw = (
            command_runner(cmd, timeout_sec)
            if command_runner is not None
            else _run_claude_initialize_command(cmd, timeout_sec)
        )
    except subprocess.TimeoutExpired as e:
        raise RuntimeError(f"Claude 模型列表获取超时（{timeout_sec} 秒），请检查网络后重试。") from e
    except FileNotFoundError as e:
        raise RuntimeError(f"未找到 Claude CLI: {bin_path}") from e
    except PermissionError as e:
        raise RuntimeError(f"无法执行 Claude CLI（{bin_path}）：{e}") from e

    models = parse_claude_models_payload(raw)
    if not models:
        raise RuntimeError("未获取到 Claude 可用模型，请确认已登录账号并更新至新版 Claude Code CLI。")
    save_claude_models_snapshot(models)
    return models


def fetch_available_models(target: str, config: dict[str, Any]) -> list[Any]:
    target = (target or "").strip().lower()
    if target in OPENAI_API_SPECS:
        models, _used_fb = _fetch_openai_api_models(target, config, timeout_sec=15)
        if not models:
            raise RuntimeError("接口未返回任何可用模型。")
        return models

    if target == "agy":
        bin_path = resolve_cli_binary(
            config.get("agy_path", "agy"),
            "Antigravity (Gemini)",
            source=config.get("agy_source", "auto"),
            target_hint="agy",
        )
        result = subprocess.run(
            [bin_path, "models"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=15,
            **hidden_subprocess_kwargs(),
        )
        output = (result.stdout or "").strip()
        if result.returncode != 0 and not output:
            raise RuntimeError((result.stderr or "").strip() or f"agy models 退出码 {result.returncode}")
        items: list[tuple[str, str]] = []
        for line in output.splitlines():
            line = line.strip()
            if not line or line.lower().startswith("fetching"):
                continue
            if "\t" in line:
                mid, label = line.split("\t", 1)
                mid, label = mid.strip(), label.strip()
            else:
                parts = line.split(None, 1)
                mid = parts[0].strip()
                label = parts[1].strip() if len(parts) > 1 else mid
            if mid:
                items.append((mid, label))
        if not items:
            raise RuntimeError("未解析到可用 agy 模型，请确认已登录 agy。")
        set_cached_agy_models(items)
        save_agy_models_snapshot(items)
        return items

    if target == "codex":
        return fetch_codex_models_online(config)

    if target == "claude":
        return fetch_claude_models_online(config)

    raise ValueError(f"不支持的模型拉取目标: {target}")


def pick_preferred_api_model(
    target: str,
    models: list[str],
    current_model: str = "",
    prefer_flash: bool = True,
) -> str:
    """Pick the best model for any OpenAI-compatible API provider, prioritizing flash/default models."""
    spec = OPENAI_API_SPECS.get(target, OPENAI_API_SPECS["deepseek"])
    default_model = spec["default_model"]
    clean = [str(m or "").strip() for m in (models or []) if str(m or "").strip()]
    cur = (current_model or "").strip()
    if not clean:
        return cur or default_model
    if prefer_flash:
        if target == "deepseek":
            for m in clean:
                if m.lower() == "deepseek-flash":
                    return m
        for m in clean:
            if "flash" in m.lower():
                return m
    if cur and cur in clean:
        return cur
    if default_model in clean:
        return default_model
    for m in clean:
        if "flash" in m.lower():
            return m
    return clean[0]


def pick_preferred_deepseek_model(models: list[str], current_model: str = "", prefer_flash: bool = True) -> str:
    return pick_preferred_api_model("deepseek", models, current_model, prefer_flash=prefer_flash)


def check_api_provider_status(
    target: str,
    config: dict[str, Any],
    timeout_sec: int = 10,
    force_refresh: bool = False,
) -> dict[str, Any]:
    """Verify connectivity and fetch available models for any OpenAI-compatible API provider.

    The model list is always requested live from the provider; ``force_refresh`` additionally
    bypasses the cached thinking-depth probe so the returned profile is freshly detected.
    """
    target = (target or "deepseek").strip().lower()
    if target not in OPENAI_API_SPECS:
        return {
            "ok": False,
            "connected": False,
            "message": f"不支持的 API 引擎: {target}",
            "models": [],
            "recommended_model": "",
        }
    spec = OPENAI_API_SPECS[target]
    disp = spec["display_name"]
    api_key = (config.get(spec["key_field"]) or "").strip()
    if not api_key:
        return {
            "ok": False,
            "connected": False,
            "message": "未填写 API Key（输入后将自动检测连接并拉取模型）",
            "models": [],
            "recommended_model": "",
        }
    try:
        models, used_fb, model_profiles = _fetch_openai_api_models_with_profiles(target, config, timeout_sec=timeout_sec)
    except RuntimeError as e:
        clear_api_engine_session_health(target, config)
        raw_msg = str(e)
        if "HTTP 401" in raw_msg or "HTTP 403" in raw_msg:
            code = "401" if "HTTP 401" in raw_msg else "403"
            msg = f"API Key 无效或无权限（HTTP {code}）"
        else:
            msg = f"{disp} 连接失败：{raw_msg[:140]}"
        return {
            "ok": False,
            "connected": False,
            "message": msg,
            "models": [],
            "model_profiles": {},
            "recommended_model": "",
        }
    except Exception as e:
        clear_api_engine_session_health(target, config)
        return {
            "ok": False,
            "connected": False,
            "message": f"无法连接 {disp}：{e}",
            "models": [],
            "model_profiles": {},
            "recommended_model": "",
        }

    if not models:
        clear_api_engine_session_health(target, config)
        return {
            "ok": False,
            "connected": False,
            "message": "连接成功但未返回可用语言模型列表",
            "models": [],
            "model_profiles": {},
            "recommended_model": "",
        }
    rec = pick_preferred_api_model(
        target,
        models,
        config.get(spec["model_field"], ""),
        prefer_flash=(target == "deepseek"),
    )
    active_model = (config.get(spec["model_field"]) or "").strip() or rec
    if active_model and active_model in models:
        try:
            probed = probe_api_model_thinking_profile(
                target,
                active_model,
                config,
                force_refresh=bool(force_refresh),
                timeout_sec=min(timeout_sec, 10),
            )
            if isinstance(probed, dict):
                model_profiles[active_model] = probed
        except Exception:
            pass
    mark_api_engine_session_healthy(target, config, models=models, model_profiles=model_profiles)
    msg = (
        f"连接正常 · 已载入 {len(models)} 个预设模型"
        if used_fb
        else f"连接正常 · 已拉取 {len(models)} 个可用语言模型"
    )
    return {
        "ok": True,
        "connected": True,
        "message": msg,
        "models": models,
        "model_profiles": model_profiles,
        "recommended_model": rec,
    }


def check_deepseek_status(config: dict[str, Any], timeout_sec: int = 10) -> dict[str, Any]:
    """Verify DeepSeek API connectivity and fetch available models in one lightweight request."""
    return check_api_provider_status("deepseek", config, timeout_sec=timeout_sec)


def _format_effort_label(effort: str, fixed_label: str = "") -> str:
    ef = (effort or "").strip().lower()
    if fixed_label:
        return fixed_label
    if not ef:
        return "无（不支持调节）"
    return _EFFORT_DISPLAY_LABELS.get(ef) or AGY_EFFORT_LABELS.get(ef) or ef


# Process-lifetime session health caches: if the main app already verified an AI engine
# healthy during this launch (with unchanged config fingerprint), the exam plugin reuses
# that result without running a redundant network/CLI check.
_SESSION_HEALTHY_API_CACHE: dict[tuple[str, str, str], dict[str, Any]] = {}
_SESSION_HEALTHY_CLI_CACHE: dict[tuple[str, str, str], dict[str, Any]] = {}


def _api_session_key(target: str, config: dict[str, Any]) -> tuple[str, str, str] | None:
    tgt = (target or "").strip().lower()
    spec = OPENAI_API_SPECS.get(tgt)
    if not spec:
        return None
    api_key = (config.get(spec["key_field"]) or "").strip()
    if not api_key:
        return None
    try:
        chat_url, _ = _resolve_openai_api_urls(tgt, config)
    except Exception:
        chat_url = (config.get("custom_base_url") or "").strip() if tgt == "custom" else str(spec.get("base_url") or "")
    base_norm = str(chat_url or "").strip().lower().rstrip("/")
    if tgt == "custom" and not base_norm:
        return None
    key_hash = hashlib.sha256(api_key.encode("utf-8")).hexdigest()[:16]
    return (tgt, base_norm, key_hash)


def _cli_session_key(target: str, config: dict[str, Any]) -> tuple[str, str, str]:
    tgt = (target or "").strip().lower()
    return (
        tgt,
        str(config.get(f"{tgt}_source") or "auto").strip().lower(),
        str(config.get(f"{tgt}_path") or "").strip(),
    )


def mark_api_engine_session_healthy(
    target: str,
    config: dict[str, Any],
    models: list[str] | None = None,
    model_profiles: dict[str, Any] | None = None,
) -> None:
    skey = _api_session_key(target, config)
    if not skey:
        return
    prev = _SESSION_HEALTHY_API_CACHE.get(skey) or {}
    merged_models = set(prev.get("models") or ())
    if models:
        for m in models:
            ms = str(m or "").strip()
            if ms:
                merged_models.add(ms)
    merged_profiles = dict(prev.get("model_profiles") or {})
    if isinstance(model_profiles, dict):
        merged_profiles.update(model_profiles)
    _SESSION_HEALTHY_API_CACHE[skey] = {
        "models": merged_models,
        "model_profiles": merged_profiles,
        "status_text": "正常 · 已连接",
    }


def clear_api_engine_session_health(target: str | None = None, config: dict[str, Any] | None = None) -> None:
    if target is None:
        _SESSION_HEALTHY_API_CACHE.clear()
        return
    if config is not None:
        skey = _api_session_key(target, config)
        if skey:
            _SESSION_HEALTHY_API_CACHE.pop(skey, None)
            return
    tgt = target.strip().lower()
    for k in [key for key in _SESSION_HEALTHY_API_CACHE if key[0] == tgt]:
        _SESSION_HEALTHY_API_CACHE.pop(k, None)


def mark_cli_engine_session_healthy(
    target: str,
    config: dict[str, Any],
    status_text: str = "正常 · 已登录授权",
) -> None:
    tgt = (target or "").strip().lower()
    if tgt not in ("agy", "claude", "codex"):
        return
    _SESSION_HEALTHY_CLI_CACHE[_cli_session_key(tgt, config)] = {
        "status_text": status_text or "正常 · 已登录授权",
    }


def clear_cli_engine_session_health(target: str | None = None, config: dict[str, Any] | None = None) -> None:
    if target is None:
        _SESSION_HEALTHY_CLI_CACHE.clear()
        return
    if config is not None:
        _SESSION_HEALTHY_CLI_CACHE.pop(_cli_session_key(target, config), None)
        return
    tgt = target.strip().lower()
    for k in [key for key in _SESSION_HEALTHY_CLI_CACHE if key[0] == tgt]:
        _SESSION_HEALTHY_CLI_CACHE.pop(k, None)


def clear_all_ai_engine_session_health() -> None:
    _SESSION_HEALTHY_API_CACHE.clear()
    _SESSION_HEALTHY_CLI_CACHE.clear()


def get_active_ai_engine_status(config: dict[str, Any], timeout_sec: int = 15) -> dict[str, Any]:
    """Return active AI provider, model, thinking depth, and real health status for the exam plugin."""
    provider = (config.get("ai_provider") or "").strip() or "DeepSeek API"
    api_target = PROVIDER_TO_API_TARGET.get(provider)

    if api_target:
        spec = OPENAI_API_SPECS[api_target]
        model = (config.get(spec["model_field"]) or spec["default_model"]).strip()
        effort = (config.get(spec["effort_field"]) or "").strip().lower()
        cached_prof = None
        try:
            chat_url, _ = _resolve_openai_api_urls(api_target, config)
            cached_prof = get_cached_api_thinking_profile(api_target, chat_url, model)
        except Exception:
            cached_prof = None
        profile = cached_prof or get_api_model_thinking_profile(api_target, model)

        def _resolve_api_effort(prof: dict[str, Any]) -> tuple[str, str]:
            if not prof.get("supported"):
                return "", "不支持调节"
            if not prof.get("configurable"):
                return "", str(prof.get("fixed_label") or "固定开启思考")
            efforts_list = prof.get("efforts") or []
            valid_map: dict[str, str] = {}
            first_val = ""
            for item in efforts_list:
                if isinstance(item, dict):
                    v = str(item.get("value") or "").strip().lower()
                    if v:
                        if not first_val:
                            first_val = v
                        valid_map[v] = str(item.get("label") or "").strip() or _format_effort_label(v)
            if valid_map:
                prof_default = str(prof.get("default") or "").strip().lower()
                resolved = effort if effort in valid_map else (prof_default if prof_default in valid_map else first_val)
                return resolved, valid_map[resolved]
            resolved = effort or str(prof.get("default") or "").strip().lower()
            return resolved, _format_effort_label(resolved)

        resolved_effort, effort_label = _resolve_api_effort(profile)

        api_key = (config.get(spec["key_field"]) or "").strip()
        if not api_key:
            return {
                "ok": True,
                "engine_ok": False,
                "provider": provider,
                "model": model,
                "effort": resolved_effort,
                "effort_label": effort_label,
                "status_text": "异常 · 未配置 API Key",
            }
        if api_target == "custom":
            if not (config.get("custom_base_url") or "").strip():
                return {
                    "ok": True,
                    "engine_ok": False,
                    "provider": provider,
                    "model": model,
                    "effort": resolved_effort,
                    "effort_label": effort_label,
                    "status_text": "异常 · 未配置自定义 API 地址",
                }
            if not model:
                return {
                    "ok": True,
                    "engine_ok": False,
                    "provider": provider,
                    "model": "",
                    "effort": resolved_effort,
                    "effort_label": effort_label,
                    "status_text": "异常 · 未配置模型名称",
                }

        skey = _api_session_key(api_target, config)
        session_entry = _SESSION_HEALTHY_API_CACHE.get(skey) if skey else None
        if session_entry:
            cached_models = session_entry.get("models") or set()
            if not model or not cached_models or model in cached_models:
                cached_entry_prof = (session_entry.get("model_profiles") or {}).get(model)
                if isinstance(cached_entry_prof, dict):
                    resolved_effort, effort_label = _resolve_api_effort(cached_entry_prof)
                return {
                    "ok": True,
                    "engine_ok": True,
                    "provider": provider,
                    "model": model,
                    "effort": resolved_effort,
                    "effort_label": effort_label,
                    "status_text": str(session_entry.get("status_text") or "正常 · 已连接"),
                }

        st = check_api_provider_status(api_target, config, timeout_sec=timeout_sec)
        engine_ok = bool(st.get("ok"))
        if engine_ok:
            probed_prof = (st.get("model_profiles") or {}).get(model)
            if isinstance(probed_prof, dict):
                resolved_effort, effort_label = _resolve_api_effort(probed_prof)
        status_text = "正常 · 已连接" if engine_ok else f"异常 · {st.get('message') or '连接失败'}"
        return {
            "ok": True,
            "engine_ok": engine_ok,
            "provider": provider,
            "model": model,
            "effort": resolved_effort,
            "effort_label": effort_label,
            "status_text": status_text,
        }

    cli_map = {
        "Antigravity (Gemini)": "agy",
        "Antigravity (agy)": "agy",
        "Claude Code (Claude)": "claude",
        "Claude Code (claude)": "claude",
        "Codex (ChatGPT)": "codex",
        "Codex (codex)": "codex",
    }
    cli_target = cli_map.get(provider)
    if cli_target:
        model = (config.get(f"{cli_target}_model") or "").strip()
        effort = (config.get(f"{cli_target}_effort") or "").strip().lower()
        effort_label = _format_effort_label(effort) if effort else "未获取"
        cache_key = _cli_session_key(cli_target, config)
        cached = _SESSION_HEALTHY_CLI_CACHE.get(cache_key)
        if cached:
            return {
                "ok": True,
                "engine_ok": True,
                "provider": provider,
                "model": model,
                "effort": effort,
                "effort_label": effort_label,
                "status_text": str(cached.get("status_text") or "正常 · 已登录授权"),
            }
        if cli_target == "agy":
            try:
                daemon_state = cli_manager.agy_daemon.get_state()
                if isinstance(daemon_state, dict) and daemon_state.get("state") == "ready":
                    mark_cli_engine_session_healthy("agy", config)
                    return {
                        "ok": True,
                        "engine_ok": True,
                        "provider": provider,
                        "model": model,
                        "effort": effort,
                        "effort_label": effort_label,
                        "status_text": "正常 · 已登录授权",
                    }
            except Exception:
                pass

        hint = cli_manager.get_local_cli_auth_hint(cli_target, config)
        st = cli_manager.check_cli_status(cli_target, config, timeout_sec=timeout_sec)
        if st.get("ok"):
            engine_ok = True
            status_text = "正常 · 已登录授权"
        elif st.get("timed_out") and st.get("installed", True) and hint.get("logged_in"):
            engine_ok = True
            status_text = "正常 · 已登录授权（本地凭据就绪）"
        else:
            engine_ok = False
            status_text = f"异常 · {st.get('message') or '未登录授权'}"

        result = {
            "ok": True,
            "engine_ok": engine_ok,
            "provider": provider,
            "model": model,
            "effort": effort,
            "effort_label": effort_label,
            "status_text": status_text,
        }
        if engine_ok:
            mark_cli_engine_session_healthy(cli_target, config, status_text=status_text)
        else:
            clear_cli_engine_session_health(cli_target, config)
        return result

    return {
        "ok": True,
        "engine_ok": False,
        "provider": provider,
        "model": "",
        "effort": "",
        "effort_label": "未获取",
        "status_text": f"异常 · 未知 AI 引擎: {provider}",
    }
