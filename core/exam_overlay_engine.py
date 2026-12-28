"""Multimodal screen-reading exam solver engine for the standalone Android overlay plugin."""

from __future__ import annotations

import base64
import json
import os
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path
from typing import Any, Callable

from . import ai_engine, cli_manager
from .config import AI_PROVIDER_ALIASES
from .paths import IMG_DIR

FORBIDDEN_SUBMIT_KEYWORDS: tuple[str, ...] = (
    "交卷",
    "提交试卷",
    "确认提交",
    "提交答卷",
)

NON_AUTO_FILLABLE_QUESTION_MARKERS: tuple[str, ...] = (
    "计算",
    "证明",
    "简答",
    "解答",
    "论述",
    "问答",
    "应用",
    "主观",
    "材料",
    "作文",
    "分析",
    "综合",
    "编程",
)

AUTO_FILLABLE_QUESTION_MARKERS: tuple[str, ...] = (
    "单选",
    "多选",
    "判断",
    "填空",
    "选择",
    "是非",
)


def is_auto_fillable_question_type(question_type: str) -> bool:
    """Return True only for objective/blank question types safe for automatic fill/click."""
    q = (question_type or "").strip()
    if not q:
        return False
    if any(marker in q for marker in NON_AUTO_FILLABLE_QUESTION_MARKERS):
        return False
    return any(marker in q for marker in AUTO_FILLABLE_QUESTION_MARKERS)

EXAM_OVERLAY_FRAME_NAME = "exam_overlay_frame.jpg"
GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta"

_CLI_PROVIDER_TARGETS: dict[str, str] = {
    "Antigravity (Gemini)": "agy",
    "Antigravity (agy)": "agy",
    "Claude Code (Claude)": "claude",
    "Claude Code (claude)": "claude",
    "Codex (ChatGPT)": "codex",
    "Codex (codex)": "codex",
}

_ACTION_TYPE_ALIASES: dict[str, str] = {
    "click": "click",
    "tap": "click",
    "press": "click",
    "select": "click",
    "fill": "fill",
    "input": "fill",
    "type": "fill",
    "set_text": "fill",
    "text": "fill",
}


def _normalize_image_b64(image_b64: str | None) -> tuple[str, str]:
    """Strip optional data URI prefix and return (clean_base64, mime_type)."""
    raw = (image_b64 or "").strip()
    if not raw:
        return "", "image/jpeg"
    mime = "image/jpeg"
    if raw.lower().startswith("data:") and "," in raw:
        header, raw = raw.split(",", 1)
        if ";" in header:
            parsed_mime = header[5:].split(";", 1)[0].strip()
            if parsed_mime:
                mime = parsed_mime
        raw = raw.strip()
    elif raw.startswith("iVBOR"):
        mime = "image/png"
    return raw, mime


def _node_label_text(node: dict[str, Any] | None) -> str:
    if not isinstance(node, dict):
        return ""
    parts = [
        str(node.get("text") or ""),
        str(node.get("contentDesc") or ""),
        str(node.get("content_desc") or ""),
    ]
    return " ".join(p.strip() for p in parts if p and p.strip())


def is_forbidden_submit_node(node: dict[str, Any] | None) -> bool:
    """Return True if an accessibility node looks like an exam submission button."""
    combined = _node_label_text(node)
    if not combined:
        return False
    return any(kw in combined for kw in FORBIDDEN_SUBMIT_KEYWORDS)


def _build_nodes_index(nodes: list[dict[str, Any]] | None) -> dict[int, dict[str, Any]]:
    index: dict[int, dict[str, Any]] = {}
    for node in nodes or []:
        if not isinstance(node, dict):
            continue
        nid = _coerce_int(node.get("id"))
        if nid is not None:
            index[nid] = node
    return index


def _coerce_int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    s = str(value).strip()
    if not s or s.lower() == "null":
        return None
    try:
        return int(s)
    except (ValueError, TypeError):
        try:
            return int(float(s))
        except (ValueError, TypeError):
            return None


def _coerce_bool(value: Any) -> bool:
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        return bool(value)
    s = str(value or "").strip().lower()
    return s in ("true", "1", "yes", "y")


def _format_nodes_for_prompt(nodes: list[dict[str, Any]] | None) -> str:
    if not nodes:
        return "(无可用无障碍控件列表)"
    lines: list[str] = []
    for node in nodes:
        if not isinstance(node, dict):
            continue
        nid = node.get("id", "")
        text = str(node.get("text") or "").replace("\n", " ").strip()
        desc = str(node.get("contentDesc") or node.get("content_desc") or "").replace("\n", " ").strip()
        cls = str(node.get("className") or node.get("class_name") or "").rsplit(".", 1)[-1]
        clickable = bool(node.get("clickable", False))
        editable = bool(node.get("editable", False))
        bounds = f"[{node.get('left', 0)},{node.get('top', 0)},{node.get('right', 0)},{node.get('bottom', 0)}]"
        flags = []
        if clickable:
            flags.append("clickable")
        if editable:
            flags.append("editable")
        flag_str = ",".join(flags) if flags else "readonly"
        lines.append(
            f"[{nid}] cls={cls or '?'} ({flag_str}) bounds={bounds} text={json.dumps(text, ensure_ascii=False)} desc={json.dumps(desc, ensure_ascii=False)}"
        )
    return "\n".join(lines) if lines else "(无可用无障碍控件列表)"


def build_exam_overlay_prompt(
    nodes: list[dict[str, Any]] | None,
    mode: str = "single",
    has_image: bool = True,
    image_path: str = "",
) -> str:
    """Build the structured SoM + Accessibility prompt for exam question solving."""
    mode_norm = (mode or "single").strip().lower()
    is_single_mode = mode_norm == "single"
    mode_desc = (
        "自动连做模式（auto）：对所有可见可操作的题型（单选/多选/判断/填空/简答/计算/证明/论述/名词解释/程序等）均需返回精确 actions 与 next_node_id（客观题 explanation 可简短或留空 \"\" 以提速）。"
        if not is_single_mode
        else "单题模式（single）：对所有可见可操作的题型（含单选/多选/判断/填空/简答/计算/证明/论述/名词解释/程序等），只要屏幕上有可点击选项或可编辑输入框（editable），就返回精确 actions 供用户一键填入；同时在 `explanation` 中给出完整清晰的 Markdown + LaTeX 解题过程。"
    )
    img_desc = (
        "附带一张已叠加 Set-of-Mark (SoM) 红色编号框 `[id]` 的手机屏幕截图，图中编号与下方无障碍控件列表的 `[id]` 一一对应。"
        if has_image
        else "当前未能获取屏幕截图（可能处于防截屏黑屏降级模式），请严格依据下方无障碍控件列表中的文本与层级结构作答。"
    )
    explanation_rule = (
        "6. `explanation` 字段（单题模式必详写；主观/计算/证明/简答题在任何模式均必详写）：使用清晰的 **Markdown + LaTeX** 排版——行内公式用 `$...$`、独立公式用 `$$...$$`、分步推导用编号列表 `1. ...\\n2. ...`、结尾用 `**最终结论：...**` 突出最终答案（选择题还要分析各选项对错）。"
        if is_single_mode
        else "6. `explanation` 字段：客观选择题/填空题在自动模式下可简短或输出 `\"\"` 以提速；若为计算/证明/简答/解答等主观题，必须用 **Markdown + LaTeX**（`$...$`、`$$...$$`、编号步骤 `1. ... 2. ...`、`**最终结论：...**`）写出完整推导过程。"
    )
    example_json = (
        '{"question_type": "单选题", "actions": [{"type": "click", "node_id": 5, "text": ""}], "next_node_id": 12, "is_last_question": false, "summary": "第1题判断为单选题，选B", "explanation": "1. **考点**：二阶常系数齐次线性微分方程。\\n2. **推导**：特征方程为 $r^2 - 3r + 2 = 0$，解得特征根 $r_1 = 1, r_2 = 2$，通解为：\\n$$y = C_1 e^x + C_2 e^{2x}$$\\n3. **选项分析**：B 符合通解形式，A/C/D 指数系数错误。\\n\\n**最终结论：选 B**"}'
        if is_single_mode
        else '{"question_type": "单选题", "actions": [{"type": "click", "node_id": 5, "text": ""}], "next_node_id": 12, "is_last_question": false, "summary": "第1题判断为单选题，选B并点击下一题", "explanation": ""}'
    )

    lines = [
        "你是运行在 Android 手机端的多模态学习通考试/作业屏幕阅读答题助手。",
        img_desc,
        f"当前运行模式：{mode_desc}",
        "",
        "核心安全铁律（必须严格遵守）：",
        "1. 绝对禁止点击任何交卷/提交类按钮！任何文本或描述包含“交卷”、“提交试卷”、“确认提交”、“提交答卷”的控件都严禁出现在 actions 或 next_node_id 中。",
        "2. 如果当前已是最后一题、没有下一题按钮、或仅可见交卷按钮，必须设 `is_last_question` 为 `true` 且 `next_node_id` 为 `null`。",
        "",
        "操作规则：",
        "1. 单选题 / 判断题：分析题干与选项，在 `actions` 中输出对应正确选项的 click 操作：`{\"type\": \"click\", \"node_id\": <id>, \"text\": \"\"}`。",
        "2. 多选题：在 `actions` 中按顺序输出多个对应正确选项的 click 操作。",
        "3. 填空题：在 `actions` 中针对可编辑输入框（editable）输出 fill 操作：`{\"type\": \"fill\", \"node_id\": <id>, \"text\": \"简洁准确答案\"}`。多空题按顺序输出多个 fill。",
        "4. 计算题 / 证明题 / 简答题 / 解答题 / 论述题 / 名词解释 / 程序题等主观题：若屏幕上有可编辑输入框（editable），请在 `actions` 中输出 fill 操作 `{\"type\": \"fill\", \"node_id\": <editable_id>, \"text\": \"干净可读的纯文本答案（不要用 $ 或 LaTeX 转义符包裹）\"}`，并在 `explanation` 中给出完整解析；仅当屏幕完全没有任何可填写或可点击的作答控件时才将 `actions` 设为 []。",
        "5. 若选项包含图片或公式（Image / ImageView），务必选择该选项**最外层行容器或最左侧选项字母（A/B/C/D）**对应的 `node_id`，绝对不要选右侧纯图片节点！",
        "6. `node_id` 必须严格取自下方控件列表中的真实 `[id]` 整数。",
        explanation_rule.replace("6. ", "7. "),
        "8. 严格只输出一个纯 JSON 对象，不要输出 Markdown 代码块标记或任何多余解释。",
        "",
        "JSON 输出格式：",
        example_json,
        "",
        "当前屏幕无障碍控件列表：",
        _format_nodes_for_prompt(nodes),
    ]
    if image_path:
        lines.append(f"\n[请直接读取本地图片文件: {image_path}]")
    return "\n".join(lines)


def parse_exam_overlay_response(
    raw_text: str,
    nodes: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    """Parse AI JSON output into normalized action schema and enforce Python submit-button safety filter."""
    obj = ai_engine.extract_json_object(raw_text)
    if (
        isinstance(obj.get("response"), str)
        and "actions" not in obj
        and "question_type" not in obj
        and "questionType" not in obj
    ):
        obj = ai_engine.extract_json_object(obj["response"])
    elif (
        isinstance(obj.get("result"), str)
        and "actions" not in obj
        and "question_type" not in obj
        and "questionType" not in obj
    ):
        obj = ai_engine.extract_json_object(obj["result"])

    nodes_by_id = _build_nodes_index(nodes)

    question_type = str(obj.get("question_type") or obj.get("questionType") or "未知题型").strip() or "未知题型"
    summary = str(obj.get("summary") or "").strip()
    raw_explanation = obj.get("explanation")
    if raw_explanation is None:
        explanation = ""
    elif isinstance(raw_explanation, list):
        explanation = "\n".join(str(part).strip() for part in raw_explanation if str(part).strip())
    else:
        explanation = str(raw_explanation).strip()

    raw_actions = obj.get("actions")
    if not isinstance(raw_actions, list):
        raw_actions = []

    filtered_actions: list[dict[str, Any]] = []
    stripped_submit = False

    for item in raw_actions:
        if not isinstance(item, dict):
            continue
        raw_type = str(item.get("type") or "click").strip().lower()
        act_type = _ACTION_TYPE_ALIASES.get(raw_type)
        if not act_type:
            continue

        nid = _coerce_int(item.get("node_id") if item.get("node_id") is not None else item.get("nodeId"))
        if nid is None:
            continue

        target_node = nodes_by_id.get(nid)
        if is_forbidden_submit_node(target_node):
            stripped_submit = True
            continue

        act_text = str(item.get("text") or "")
        if act_type == "click":
            label_hint = " ".join(
                str(item.get(k) or "") for k in ("label", "reason", "text", "desc")
            )
            if any(kw in label_hint for kw in FORBIDDEN_SUBMIT_KEYWORDS):
                stripped_submit = True
                continue

        filtered_actions.append(
            {
                "type": act_type,
                "node_id": nid,
                "text": act_text,
            }
        )

    raw_next = obj.get("next_node_id") if "next_node_id" in obj else obj.get("nextNodeId")
    next_node_id = _coerce_int(raw_next)
    is_last_question = _coerce_bool(
        obj.get("is_last_question") if "is_last_question" in obj else obj.get("isLastQuestion")
    )

    if next_node_id is not None and is_forbidden_submit_node(nodes_by_id.get(next_node_id)):
        next_node_id = None
        is_last_question = True
        stripped_submit = True

    if stripped_submit:
        note = "（已拦截交卷操作）"
        summary = f"{summary} {note}".strip() if summary else "已安全拦截交卷操作"

    is_non_question_page = "非答题" in question_type
    # Allow filling subjective/calculation/short-answer/program questions whenever AI returned
    # valid actions targeting real editable/clickable nodes; only mark manual_required when no
    # executable action could be generated for a real question.
    manual_required = (
        bool(question_type)
        and (not is_non_question_page)
        and (not filtered_actions)
        and (not is_auto_fillable_question_type(question_type))
    )

    return {
        "ok": True,
        "question_type": question_type,
        "actions": filtered_actions,
        "next_node_id": next_node_id,
        "is_last_question": is_last_question,
        "summary": summary,
        "explanation": explanation,
        "manual_required": manual_required,
    }


def _extract_direct_gemini_api_key(config: dict[str, Any]) -> str:
    raw_path = (config.get("agy_path") or "").strip()
    if raw_path.startswith("AIza") and len(raw_path) >= 25:
        return raw_path
    env_key = (os.environ.get("GEMINI_API_KEY") or "").strip()
    if env_key.startswith("AIza") and len(env_key) >= 25:
        return env_key
    return ""


def _resolve_gemini_rest_model(agy_model: str) -> str:
    m = (agy_model or "").strip()
    if m.startswith("models/"):
        m = m[len("models/") :]
    for suf in ("-xhigh", "-high", "-medium", "-low", "-max", "-ultra"):
        if m.lower().endswith(suf):
            m = m[: -len(suf)]
            break
    if m and re.match(r"^(gemini-[123]\.|gemini-exp|gemini-flash|gemini-pro|gemma-)", m, re.IGNORECASE):
        return m
    return "gemini-2.5-flash"


def _call_direct_gemini_rest(
    api_key: str,
    prompt: str,
    config: dict[str, Any],
    image_b64: str = "",
    mime: str = "image/jpeg",
    timeout: int = 180,
) -> str:
    model = _resolve_gemini_rest_model(str(config.get("agy_model") or ""))
    effort = str(config.get("agy_effort") or "").strip().lower()

    parts: list[dict[str, Any]] = [{"text": prompt}]
    if image_b64:
        parts.append({"inline_data": {"mime_type": mime or "image/jpeg", "data": image_b64}})

    gen_cfg: dict[str, Any] = {"temperature": 0.1}
    budget_map = {"low": 1024, "medium": 4096, "high": 8192, "xhigh": 16384, "max": 24576}
    if effort in budget_map and ("2.5" in model or "thinking" in model or "3." in model):
        gen_cfg["thinkingConfig"] = {"thinkingBudget": budget_map[effort]}

    payload = {
        "contents": [{"role": "user", "parts": parts}],
        "generationConfig": gen_cfg,
    }
    url = f"{GEMINI_API_BASE}/models/{urllib.parse.quote(model)}:generateContent?key={urllib.parse.quote(api_key)}"
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json", "User-Agent": "XxtAssistant-ExamOverlay/1.0"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            data = json.loads(resp.read().decode("utf-8", errors="replace"))
    except urllib.error.HTTPError as e:
        err_body = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"Gemini API 请求失败 (HTTP {e.code}): {err_body[:300]}") from e

    candidates = data.get("candidates") or []
    if not candidates:
        raise RuntimeError(f"Gemini API 未返回候选结果: {json.dumps(data, ensure_ascii=False)[:240]}")
    out_parts = (candidates[0].get("content") or {}).get("parts") or []
    texts = [str(p.get("text") or "") for p in out_parts if isinstance(p, dict) and p.get("text") and not p.get("thought")]
    if not texts:
        texts = [str(p.get("text") or "") for p in out_parts if isinstance(p, dict) and p.get("text")]
    result = "\n".join(texts).strip()
    if not result:
        raise RuntimeError("Gemini API 返回文本为空")
    return result


def _build_openai_payload(
    target: str,
    model: str,
    effort: str,
    user_content: Any,
) -> tuple[dict[str, Any], int]:
    spec = ai_engine.OPENAI_API_SPECS[target]
    thinking_mode = spec["thinking_mode"]
    payload: dict[str, Any] = {
        "model": model,
        "messages": [{"role": "user", "content": user_content}],
        "response_format": {"type": "json_object"},
    }
    model_low = model.lower()
    is_thinking_on = False
    if thinking_mode == "deepseek":
        if effort == "none":
            payload["reasoning_effort"] = "none"
            payload["thinking"] = {"type": "disabled"}
        elif effort in ("low", "medium", "high", "max"):
            payload["reasoning_effort"] = effort
            payload["thinking"] = {"type": "enabled"}
            is_thinking_on = True
        elif model_low == "deepseek-reasoner":
            is_thinking_on = True
    elif thinking_mode == "qwen":
        if effort == "none":
            payload["enable_thinking"] = False
        elif effort in ("low", "medium", "high", "max"):
            payload["enable_thinking"] = True
            is_thinking_on = True
        elif "qwq" in model_low or "thinking" in model_low:
            is_thinking_on = True
    elif thinking_mode == "doubao":
        if effort == "none":
            payload["thinking"] = {"type": "disabled"}
        elif effort in ("low", "medium", "high", "max"):
            payload["thinking"] = {"type": "enabled"}
            if effort in ("low", "medium", "high"):
                payload["reasoning_effort"] = effort
            is_thinking_on = True
        elif "thinking" in model_low:
            is_thinking_on = True
    elif thinking_mode == "openai_compat":
        if effort == "none":
            payload["thinking"] = {"type": "disabled"}
        elif effort == "enabled":
            payload["thinking"] = {"type": "enabled"}
            is_thinking_on = True
        elif effort in ("low", "medium", "high", "xhigh", "max"):
            payload["reasoning_effort"] = effort if target == "minimax" else ("high" if effort == "max" else effort)
            is_thinking_on = True
    else:
        if effort == "none":
            payload["thinking"] = {"type": "disabled"}
        elif effort in ("low", "medium", "high", "max"):
            payload["thinking"] = {"type": "enabled"}
            is_thinking_on = True
        elif "thinking" in model_low or "z1" in model_low:
            is_thinking_on = True

    if not is_thinking_on and "kimi-k2.5" not in model_low:
        payload["temperature"] = 0.1
    return payload, (240 if is_thinking_on else 120)


def _is_transient_network_error(exc: BaseException) -> bool:
    if isinstance(exc, urllib.error.HTTPError):
        return exc.code in (408, 429, 502, 503, 504)
    msg = str(exc).lower()
    if isinstance(exc, (ConnectionError, TimeoutError, OSError, urllib.error.URLError)):
        return any(
            k in msg
            for k in (
                "errno 103",
                "connection abort",
                "connection reset",
                "broken pipe",
                "remote end closed",
                "unexpected eof",
                "eof occurred",
                "timed out",
                "temporarily unavailable",
            )
        )
    return "errno 103" in msg or "connection abort" in msg or "connection reset" in msg


def _call_with_transient_retry(fn: Callable[[], str], max_retries: int = 2) -> str:
    last_exc: BaseException | None = None
    for attempt in range(max_retries + 1):
        try:
            return fn()
        except BaseException as exc:
            last_exc = exc
            if attempt >= max_retries or not _is_transient_network_error(exc):
                raise
            time.sleep(1.0 * (attempt + 1))
    assert last_exc is not None
    raise last_exc


def _call_openai_exam_overlay(
    target: str,
    prompt_text: str,
    nodes: list[dict[str, Any]] | None,
    mode: str,
    image_b64: str,
    mime: str,
    config: dict[str, Any],
) -> str:
    spec = ai_engine.OPENAI_API_SPECS[target]
    disp = spec["display_name"]
    chat_url, _ = ai_engine._resolve_openai_api_urls(target, config)
    api_key = (config.get(spec["key_field"]) or "").strip()
    if not api_key:
        raise ValueError(f"未配置 {disp} Key，请先在【账号与 AI 设置】中填写并保存。")
    model = (config.get(spec["model_field"]) or spec["default_model"]).strip()
    if not model:
        raise ValueError(f"未配置 {disp} 模型名称，请先在【账号与 AI 设置】中填写模型 ID。")
    effort = (config.get(spec["effort_field"]) or "").strip().lower()
    allow_vision = bool(config.get("custom_vision", True)) if target == "custom" else True

    def _post_with_compat(payload: dict[str, Any], timeout_sec: int) -> str:
        try:
            return _call_with_transient_retry(
                lambda: ai_engine._post_openai_chat(chat_url, payload, api_key, timeout_sec)
            )
        except urllib.error.HTTPError as e:
            err_body = e.read().decode("utf-8", errors="replace")
            if ai_engine._is_optional_param_http_error(e.code, err_body) and not ai_engine._is_unsupported_vision_http_error(e.code, err_body):
                minimal = ai_engine._strip_optional_chat_params(payload)
                if minimal != payload:
                    try:
                        return _call_with_transient_retry(
                            lambda: ai_engine._post_openai_chat(chat_url, minimal, api_key, timeout_sec)
                        )
                    except urllib.error.HTTPError as e2:
                        e2._neo_err_body = e2.read().decode("utf-8", errors="replace")  # type: ignore[attr-defined]
                        raise
            e._neo_err_body = err_body  # type: ignore[attr-defined]
            raise

    def _read_http_err(exc: urllib.error.HTTPError) -> str:
        cached = getattr(exc, "_neo_err_body", None)
        if isinstance(cached, str):
            return cached
        try:
            return exc.read().decode("utf-8", errors="replace")
        except Exception:
            return str(exc)

    if image_b64 and allow_vision:
        mm_content: list[dict[str, Any]] = [
            {"type": "text", "text": prompt_text},
            {"type": "image_url", "image_url": {"url": f"data:{mime or 'image/jpeg'};base64,{image_b64}"}},
        ]
        mm_payload, mm_timeout = _build_openai_payload(target, model, effort, mm_content)
        try:
            return _post_with_compat(mm_payload, mm_timeout)
        except urllib.error.HTTPError as e:
            err_body = _read_http_err(e)
            if ai_engine._is_unsupported_vision_http_error(e.code, err_body):
                fallback_prompt = build_exam_overlay_prompt(nodes, mode=mode, has_image=False)
                text_payload, text_timeout = _build_openai_payload(target, model, effort, fallback_prompt)
                try:
                    return _post_with_compat(text_payload, text_timeout)
                except urllib.error.HTTPError as e2:
                    raise RuntimeError(f"{disp} 请求失败 (HTTP {e2.code}): {_read_http_err(e2)[:400]}") from e2
            raise RuntimeError(f"{disp} 请求失败 (HTTP {e.code}): {err_body[:400]}") from e

    text_prompt = prompt_text if not image_b64 else build_exam_overlay_prompt(nodes, mode=mode, has_image=False)
    text_payload, text_timeout = _build_openai_payload(target, model, effort, text_prompt)
    try:
        return _post_with_compat(text_payload, text_timeout)
    except urllib.error.HTTPError as e:
        raise RuntimeError(f"{disp} 请求失败 (HTTP {e.code}): {_read_http_err(e)[:400]}") from e


def solve_exam_overlay(
    image_b64: str,
    nodes: list[dict[str, Any]],
    mode: str,
    config: dict[str, Any],
) -> dict[str, Any]:
    """Solve one exam screen using SoM screenshot (optional) + accessibility nodes via configured AI provider."""
    cfg = dict(config or {})
    raw_provider = str(cfg.get("ai_provider") or "DeepSeek API").strip()
    provider = AI_PROVIDER_ALIASES.get(raw_provider, raw_provider)

    clean_b64, mime = _normalize_image_b64(image_b64)
    has_image = bool(clean_b64)

    api_target = ai_engine.PROVIDER_TO_API_TARGET.get(provider)
    if api_target:
        prompt_text = build_exam_overlay_prompt(nodes, mode=mode, has_image=has_image)
        raw_output = _call_openai_exam_overlay(
            api_target, prompt_text, nodes, mode, clean_b64, mime, cfg
        )
        return parse_exam_overlay_response(raw_output, nodes)

    # Direct Gemini REST path (explicit provider or AIza... key outside Android monkeypatch)
    direct_gemini_key = _extract_direct_gemini_api_key(cfg)
    if provider in ("Gemini API", "Google Gemini", "Direct Gemini") or (
        provider in ("Antigravity (Gemini)", "Antigravity (agy)")
        and direct_gemini_key
        and not getattr(cli_manager, "_android_arm64_patched", False)
    ):
        api_key = direct_gemini_key or (cfg.get("gemini_api_key") or "").strip()
        if not api_key:
            raise ValueError("未配置 Gemini API Key，请先填写以 AIza 开头的 Google AI Studio Key。")
        prompt_text = build_exam_overlay_prompt(nodes, mode=mode, has_image=has_image)
        raw_output = _call_with_transient_retry(
            lambda: _call_direct_gemini_rest(
                api_key, prompt_text, cfg, image_b64=clean_b64, mime=mime
            )
        )
        return parse_exam_overlay_response(raw_output, nodes)

    cli_target = _CLI_PROVIDER_TARGETS.get(provider)
    if cli_target:
        frame_path: Path | None = None
        if clean_b64:
            try:
                img_bytes = base64.b64decode(clean_b64, validate=False)
            except Exception as exc:
                raise ValueError(f"无效的屏幕截图 Base64 数据: {exc}") from exc
            if img_bytes:
                IMG_DIR.mkdir(parents=True, exist_ok=True)
                frame_path = IMG_DIR / EXAM_OVERLAY_FRAME_NAME
                frame_path.write_bytes(img_bytes)

        try:
            img_str = str(frame_path) if frame_path is not None else ""
            prompt_text = build_exam_overlay_prompt(
                nodes,
                mode=mode,
                has_image=bool(frame_path),
                image_path=img_str,
            )
            images_arg = [img_str] if img_str else None
            raw_output = _call_with_transient_retry(
                lambda: cli_manager.invoke_cli_prompt(
                    cli_target,
                    prompt_text,
                    cfg,
                    images=images_arg,
                ),
                max_retries=1,
            )
        finally:
            if frame_path is not None:
                try:
                    frame_path.unlink(missing_ok=True)
                except OSError:
                    pass

        return parse_exam_overlay_response(raw_output, nodes)

    raise ValueError(f"未知的 AI 引擎: {raw_provider}")


# ==================== 批量扫描-分批推理任务管理（复用主程序 ai_engine） ====================

_BATCH_JOBS_LOCK = threading.Lock()
_BATCH_JOBS: dict[str, dict[str, Any]] = {}
_MAX_BATCH_JOBS = 8


def _normalize_batch_answer_value(value: Any) -> list[str]:
    """Normalize an AI answer value into a clean list of non-empty strings."""
    if value is None:
        return []
    if isinstance(value, list):
        out: list[str] = []
        for item in value:
            if item is None:
                continue
            s = str(item).strip()
            if s:
                out.append(s)
        return out
    if isinstance(value, dict):
        # Preserve ordered sub-question values if model returned {"1": "A", "2": "B"}
        def _sort_key(kv: tuple[Any, Any]) -> tuple[int, str]:
            k = str(kv[0]).strip()
            return (0, f"{int(k):06d}") if k.isdigit() else (1, k)

        out = []
        for _, v in sorted(value.items(), key=_sort_key):
            out.extend(_normalize_batch_answer_value(v))
        return out
    s = str(value).strip()
    return [s] if s else []


def _prune_old_batch_jobs_locked() -> None:
    if len(_BATCH_JOBS) <= _MAX_BATCH_JOBS:
        return
    ordered = sorted(_BATCH_JOBS.items(), key=lambda kv: float(kv[1].get("created_at") or 0.0))
    for jid, info in ordered[: max(0, len(ordered) - _MAX_BATCH_JOBS)]:
        if info.get("status") != "running":
            _BATCH_JOBS.pop(jid, None)


def start_exam_overlay_batch(
    raw_questions: list[dict[str, Any]],
    config: dict[str, Any],
    on_log: Callable[[str], None] | None = None,
) -> dict[str, Any]:
    """Start an asynchronous scan-and-batch AI solve job reusing main app's ai_engine.run_ai_inference."""
    cfg = dict(config or {})
    if not raw_questions:
        return {"ok": False, "error": "题目列表为空"}

    job_id = uuid.uuid4().hex[:12]
    job_img_dir = IMG_DIR / f"exam_batch_{job_id}"
    prepared_questions: list[dict[str, Any]] = []
    saved_img_paths: list[Path] = []

    for idx, raw_q in enumerate(raw_questions, start=1):
        if not isinstance(raw_q, dict):
            continue
        qid = str(raw_q.get("id") or idx).strip() or str(idx)
        qtype = str(raw_q.get("type") or raw_q.get("question_type") or "未知题型").strip() or "未知题型"
        qtext = str(raw_q.get("text") or "").strip()
        has_font_secret = bool(raw_q.get("hasFontSecret") or raw_q.get("has_font_secret"))
        raw_images_list: list[str] = []
        if isinstance(raw_q.get("images_b64"), list):
            for entry in raw_q.get("images_b64"):
                if isinstance(entry, str) and entry.strip():
                    raw_images_list.append(entry)
        single_raw = str(raw_q.get("image_b64") or "").strip()
        if single_raw and single_raw not in raw_images_list:
            raw_images_list.insert(0, single_raw)

        item: dict[str, Any] = {
            "id": qid,
            "type": qtype,
            "text": qtext or f"第 {qid} 题（请结合图片作答）",
            "hasFontSecret": has_font_secret,
        }
        clean_b64_list: list[str] = []
        item_img_paths: list[str] = []
        safe_qid = re.sub(r"[^0-9A-Za-z_-]+", "_", qid)
        for img_idx, raw_img in enumerate(raw_images_list[:3], start=1):
            clean_b64, mime = _normalize_image_b64(raw_img)
            if not clean_b64:
                continue
            clean_b64_list.append(clean_b64)
            try:
                img_bytes = base64.b64decode(clean_b64, validate=False)
                if img_bytes:
                    job_img_dir.mkdir(parents=True, exist_ok=True)
                    ext = "png" if "png" in (mime or "").lower() else "jpg"
                    suffix = "" if img_idx == 1 else f"_{img_idx}"
                    img_path = job_img_dir / f"q_{safe_qid}{suffix}.{ext}"
                    img_path.write_bytes(img_bytes)
                    item_img_paths.append(str(img_path))
                    saved_img_paths.append(img_path)
            except Exception:
                pass
        if clean_b64_list:
            item["image_b64"] = clean_b64_list[0]
            item["images_b64"] = clean_b64_list
        if item_img_paths:
            item["image"] = item_img_paths[0]
            item["images"] = item_img_paths
        prepared_questions.append(item)

    if not prepared_questions:
        return {"ok": False, "error": "没有有效的待解答题目"}

    planned_batches = ai_engine.split_questions_into_batches(prepared_questions, cfg)
    total_batches = max(1, len(planned_batches))
    total_questions = len(prepared_questions)
    cancel_event = threading.Event()

    job_record: dict[str, Any] = {
        "job_id": job_id,
        "status": "running",
        "total_questions": total_questions,
        "total_batches": total_batches,
        "done_batches": 0,
        "answered_count": 0,
        "status_text": f"AI 分批作答中（第 1/{total_batches} 批，共 {total_questions} 题）...",
        "answers": {},
        "error": "",
        "created_at": time.time(),
        "updated_at": time.time(),
        "cancel_event": cancel_event,
    }

    with _BATCH_JOBS_LOCK:
        _BATCH_JOBS[job_id] = job_record
        _prune_old_batch_jobs_locked()

    def _emit_log(msg: str) -> None:
        if on_log:
            try:
                on_log(msg)
            except Exception:
                pass

    def _on_progress(done_b: int, tot_b: int, ans_cnt: int, tot_q: int) -> None:
        with _BATCH_JOBS_LOCK:
            rec = _BATCH_JOBS.get(job_id)
            if not rec or rec.get("status") != "running":
                return
            rec["done_batches"] = done_b
            rec["total_batches"] = max(1, tot_b)
            rec["answered_count"] = ans_cnt
            next_b = min(max(1, tot_b), done_b + 1)
            rec["status_text"] = (
                f"AI 分批作答中（已完成 {done_b}/{max(1, tot_b)} 批，已出答 {ans_cnt}/{tot_q} 题）"
                if done_b >= tot_b
                else f"AI 分批作答中（第 {next_b}/{max(1, tot_b)} 批，已出答 {ans_cnt}/{tot_q} 题）..."
            )
            rec["updated_at"] = time.time()

    def _on_batch_ready(
        batch_idx: int,
        tot_b: int,
        _batch_items: list[dict[str, Any]],
        batch_answers: dict[str, Any],
    ) -> None:
        normalized_part = {
            str(k): _normalize_batch_answer_value(v)
            for k, v in (batch_answers or {}).items()
            if _normalize_batch_answer_value(v)
        }
        with _BATCH_JOBS_LOCK:
            rec = _BATCH_JOBS.get(job_id)
            if not rec:
                return
            rec["answers"].update(normalized_part)
            rec["answered_count"] = len(rec["answers"])
            rec["done_batches"] = max(int(rec.get("done_batches") or 0), batch_idx + 1)
            rec["total_batches"] = max(1, tot_b)
            rec["updated_at"] = time.time()

    def _worker() -> None:
        try:
            raw_answers = ai_engine.run_ai_inference(
                prepared_questions,
                cfg,
                on_log=lambda m: _emit_log(f"[考试助手批量] {m}"),
                on_progress=_on_progress,
                should_stop=cancel_event.is_set,
                on_batch_ready=_on_batch_ready,
                cache_meta={"source": "exam_plugin_batch", "job_id": job_id},
            )
            final_answers: dict[str, list[str]] = {}
            for k, v in (raw_answers or {}).items():
                norm = _normalize_batch_answer_value(v)
                if norm:
                    final_answers[str(k)] = norm

            with _BATCH_JOBS_LOCK:
                rec = _BATCH_JOBS.get(job_id)
                if rec is not None:
                    if cancel_event.is_set():
                        rec["status"] = "cancelled"
                        rec["status_text"] = "已停止批量作答"
                    else:
                        rec["answers"].update(final_answers)
                        rec["answered_count"] = len(rec["answers"])
                        rec["done_batches"] = rec["total_batches"]
                        rec["status"] = "done"
                        rec["status_text"] = f"AI 作答完成（{rec['answered_count']}/{total_questions} 题）"
                    rec["updated_at"] = time.time()
        except Exception as exc:
            _emit_log(f"[考试助手批量] 推理失败: {exc}")
            with _BATCH_JOBS_LOCK:
                rec = _BATCH_JOBS.get(job_id)
                if rec is not None:
                    if cancel_event.is_set():
                        rec["status"] = "cancelled"
                        rec["status_text"] = "已停止批量作答"
                    else:
                        rec["status"] = "error"
                        rec["error"] = str(exc)
                        rec["status_text"] = "AI 批量作答失败"
                    rec["updated_at"] = time.time()
        finally:
            for p in saved_img_paths:
                try:
                    p.unlink(missing_ok=True)
                except OSError:
                    pass
            try:
                if job_img_dir.exists():
                    job_img_dir.rmdir()
            except OSError:
                pass

    t = threading.Thread(target=_worker, name=f"exam-batch-{job_id}", daemon=True)
    t.start()

    return {
        "ok": True,
        "job_id": job_id,
        "total_questions": total_questions,
        "total_batches": total_batches,
        "status": "running",
        "status_text": job_record["status_text"],
    }


def get_exam_overlay_batch_status(job_id: str) -> dict[str, Any]:
    jid = (job_id or "").strip()
    if not jid:
        return {"ok": False, "error": "缺少 job_id"}
    with _BATCH_JOBS_LOCK:
        rec = _BATCH_JOBS.get(jid)
        if not rec:
            return {"ok": False, "error": f"批量任务不存在或已过期: {jid}"}
        return {
            "ok": True,
            "job_id": rec["job_id"],
            "status": rec["status"],
            "total_questions": rec["total_questions"],
            "total_batches": rec["total_batches"],
            "done_batches": rec["done_batches"],
            "answered_count": rec["answered_count"],
            "status_text": rec["status_text"],
            "answers": dict(rec["answers"]),
            "error": rec["error"],
        }


def cancel_exam_overlay_batch(job_id: str) -> dict[str, Any]:
    jid = (job_id or "").strip()
    with _BATCH_JOBS_LOCK:
        if jid:
            rec = _BATCH_JOBS.get(jid)
            if not rec:
                return {"ok": True, "cancelled": False}
            ev = rec.get("cancel_event")
            if isinstance(ev, threading.Event):
                ev.set()
            if rec.get("status") == "running":
                rec["status"] = "cancelled"
                rec["status_text"] = "已停止批量作答"
                rec["updated_at"] = time.time()
            return {"ok": True, "cancelled": True, "job_id": jid}

        # Cancel all active jobs if no specific job_id passed
        count = 0
        for rec in _BATCH_JOBS.values():
            if rec.get("status") == "running":
                ev = rec.get("cancel_event")
                if isinstance(ev, threading.Event):
                    ev.set()
                rec["status"] = "cancelled"
                rec["status_text"] = "已停止批量作答"
                rec["updated_at"] = time.time()
                count += 1
        return {"ok": True, "cancelled": count > 0, "count": count}
