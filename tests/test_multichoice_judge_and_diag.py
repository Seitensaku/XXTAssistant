from __future__ import annotations

import json
import logging
import pathlib
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock

from core.ai_engine import (
    _build_deepseek_multimodal_content,
    _order_answers_for_questions,
    build_text_prompt,
    normalize_answer_for_question,
)
from core.bridge import PipelineController, _is_fill_warning_message, _sanitize_diag_text
from core.paths import CappedTailFileHandler, LOG_MAX_BYTES, mask_account, sanitize_log_text
from core.scripts import build_dom_diagnostic_snapshot_js, build_fill_single_answer_js
from core.server import _build_debug_log_bundle


_NODE_DOM_HARNESS = r"""
const vm = require('node:vm');
const fs = require('node:fs');

function makeClassList(el) {
  const getSet = () => new Set(String(el.className || '').split(/\s+/).filter(Boolean));
  const save = (set) => { el.className = Array.from(set).join(' '); };
  return {
    add(...cls) { const s = getSet(); cls.forEach(c => s.add(c)); save(s); },
    remove(...cls) { const s = getSet(); cls.forEach(c => s.delete(c)); save(s); },
    contains(c) { return getSet().has(c); },
    toggle(c, force) {
      const s = getSet();
      const has = s.has(c);
      const next = (force === undefined) ? !has : !!force;
      if (next) s.add(c); else s.delete(c);
      save(s);
      return next;
    },
  };
}

class FakeNode {
  constructor(tagName, opts = {}) {
    this.tagName = String(tagName || 'DIV').toUpperCase();
    this.id = opts.id || '';
    this.name = opts.name || '';
    this.type = opts.type || '';
    this.value = opts.value !== undefined ? String(opts.value) : '';
    this.checked = !!opts.checked;
    this.className = opts.className || '';
    this._attrs = Object.assign({}, opts.attrs || {});
    if (this.id) this._attrs.id = this.id;
    if (this.name) this._attrs.name = this.name;
    if (this.type) this._attrs.type = this.type;
    this._text = opts.text || '';
    this.children = [];
    this.parentElement = null;
    this._onClick = opts.onClick || null;
    this.classList = makeClassList(this);
  }
  appendChild(child) {
    child.parentElement = this;
    this.children.push(child);
    return child;
  }
  remove() {
    if (!this.parentElement) return;
    const idx = this.parentElement.children.indexOf(this);
    if (idx >= 0) this.parentElement.children.splice(idx, 1);
    this.parentElement = null;
  }
  getAttribute(k) {
    if (k === 'class') return this.className || null;
    if (k === 'id') return this.id || null;
    if (k === 'name') return this.name || null;
    if (k === 'type') return this.type || null;
    if (k === 'value') return this.value || null;
    return Object.prototype.hasOwnProperty.call(this._attrs, k) ? String(this._attrs[k]) : null;
  }
  setAttribute(k, v) {
    this._attrs[k] = String(v);
    if (k === 'id') this.id = String(v);
    if (k === 'name') this.name = String(v);
    if (k === 'class') this.className = String(v);
    if (k === 'value') this.value = String(v);
  }
  hasAttribute(k) {
    return this.getAttribute(k) !== null;
  }
  get innerText() {
    if (this.children.length === 0) return this._text;
    const parts = [];
    if (this._text) parts.push(this._text);
    for (const ch of this.children) {
      const t = ch.innerText;
      if (t) parts.push(t);
    }
    return parts.join(' ');
  }
  get textContent() { return this.innerText; }
  get outerHTML() {
    const attrs = [];
    if (this.id) attrs.push(`id="${this.id}"`);
    if (this.className) attrs.push(`class="${this.className}"`);
    if (this.name) attrs.push(`name="${this.name}"`);
    if (this.type) attrs.push(`type="${this.type}"`);
    for (const [k, v] of Object.entries(this._attrs)) {
      if (['id', 'class', 'name', 'type'].includes(k)) continue;
      attrs.push(`${k}="${v}"`);
    }
    const attrStr = attrs.length ? ' ' + attrs.join(' ') : '';
    const inner = this._text + this.children.map(c => c.outerHTML).join('');
    return `<${this.tagName.toLowerCase()}${attrStr}>${inner}</${this.tagName.toLowerCase()}>`;
  }
  cloneNode(deep) {
    const copy = new FakeNode(this.tagName, {
      id: this.id,
      name: this.name,
      type: this.type,
      value: this.value,
      checked: this.checked,
      className: this.className,
      attrs: this._attrs,
      text: this._text,
    });
    if (deep) {
      for (const ch of this.children) copy.appendChild(ch.cloneNode(true));
    }
    return copy;
  }
  getBoundingClientRect() {
    if (this.tagName === 'INPUT' && this.type === 'hidden') {
      return { left: 0, top: 0, width: 0, height: 0 };
    }
    return { left: 10, top: 10, width: 200, height: 32 };
  }
  scrollIntoView() {}
  dispatchEvent() { return true; }
  click() {
    if (typeof this._onClick === 'function') this._onClick(this);
  }
  contains(other) {
    let cur = other;
    while (cur) {
      if (cur === this) return true;
      cur = cur.parentElement;
    }
    return false;
  }
  matches(selectorList) {
    return selectorList.split(',').some(sel => matchSimpleSelector(this, sel.trim()));
  }
  closest(selectorList) {
    let cur = this;
    while (cur) {
      if (cur.matches(selectorList)) return cur;
      cur = cur.parentElement;
    }
    return null;
  }
  querySelectorAll(selectorList) {
    const out = [];
    const walk = (n) => {
      for (const ch of n.children) {
        if (ch.matches(selectorList)) out.push(ch);
        walk(ch);
      }
    };
    walk(this);
    return out;
  }
  querySelector(selectorList) {
    return this.querySelectorAll(selectorList)[0] || null;
  }
}

function matchCompound(el, compound) {
  let s = compound.trim();
  if (!s || s === '*') return true;
  // handle all :not(...)
  let notMatch;
  while ((notMatch = s.match(/:not\(([^)]+)\)/)) !== null) {
    if (matchCompound(el, notMatch[1])) return false;
    s = s.replace(notMatch[0], '');
  }
  // attributes [attr], [attr='v'], [attr^='v'], [attr*='v']
  const attrRe = /\[([a-zA-Z0-9_-]+)(?:([\^*]?=)['"]?([^'"\]]+)['"]?)?\]/g;
  let m;
  while ((m = attrRe.exec(s)) !== null) {
    const [, name, op, val] = m;
    const actual = el.getAttribute(name);
    if (!op) {
      if (actual === null) return false;
    } else if (op === '=') {
      if (actual !== val) return false;
    } else if (op === '^=') {
      if (actual === null || !actual.startsWith(val)) return false;
    } else if (op === '*=') {
      if (actual === null || !actual.includes(val)) return false;
    }
  }
  s = s.replace(attrRe, '');
  // classes
  const clsRe = /\.([a-zA-Z0-9_-]+)/g;
  while ((m = clsRe.exec(s)) !== null) {
    if (!el.classList.contains(m[1])) return false;
  }
  s = s.replace(clsRe, '');
  // id
  const idRe = /#([a-zA-Z0-9_-]+)/g;
  while ((m = idRe.exec(s)) !== null) {
    if (el.id !== m[1]) return false;
  }
  s = s.replace(idRe, '');
  // tag
  const tag = s.trim();
  if (tag && el.tagName !== tag.toUpperCase()) return false;
  return true;
}

function matchSimpleSelector(el, sel) {
  if (!sel) return false;
  if (sel.includes('>')) {
    const parts = sel.split('>').map(p => p.trim()).filter(Boolean);
    if (!matchCompound(el, parts[parts.length - 1])) return false;
    let cur = el.parentElement;
    for (let i = parts.length - 2; i >= 0; i--) {
      if (!cur || !matchCompound(cur, parts[i])) return false;
      cur = cur.parentElement;
    }
    return true;
  }
  if (/\s+/.test(sel)) {
    const parts = sel.split(/\s+/).filter(Boolean);
    if (!matchCompound(el, parts[parts.length - 1])) return false;
    let cur = el.parentElement;
    for (let i = parts.length - 2; i >= 0; i--) {
      while (cur && !matchCompound(cur, parts[i])) cur = cur.parentElement;
      if (!cur) return false;
      cur = cur.parentElement;
    }
    return true;
  }
  return matchCompound(el, sel);
}

function buildEnv(rootBody, url = 'https://mooc1.chaoxing.com/mooc-ans/mooc2/work/dowork?workId=1') {
  const doc = {
    title: '测试作业页',
    body: rootBody,
    documentElement: rootBody,
    querySelectorAll: (sel) => rootBody.querySelectorAll(sel),
    querySelector: (sel) => rootBody.querySelector(sel),
    createTreeWalker: () => ({ nextNode: () => null }),
  };
  const win = {
    document: doc,
    location: { href: url },
    getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1', backgroundColor: '' }),
    Event: function(name, opts) { this.type = name; Object.assign(this, opts || {}); },
    MouseEvent: function(name, opts) { this.type = name; Object.assign(this, opts || {}); },
    PointerEvent: function(name, opts) { this.type = name; Object.assign(this, opts || {}); },
    HTMLInputElement: { prototype: {} },
    HTMLTextAreaElement: { prototype: {} },
    NodeFilter: { SHOW_ELEMENT: 1 },
    Function,
  };
  win.window = win;
  return win;
}

const payload = JSON.parse(fs.readFileSync(0, 'utf8'));
const { scenario, script } = payload;

const body = new FakeNode('BODY');
let ansField = null;
const clickedItems = [];

if (scenario === 'multi_choice_compact') {
  const qEl = new FakeNode('DIV', { className: 'questionLi', text: '75. (多选题) 以下哪些正确？' });
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'type100', value: '1' }));
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'typeName100', value: '多选题' }));
  ansField = new FakeNode('INPUT', { type: 'hidden', id: 'answer100', name: 'answer100', value: '' });
  qEl.appendChild(ansField);
  for (const letter of ['A', 'B', 'C', 'D']) {
    const badge = new FakeNode('SPAN', { className: 'num_option_dx', attrs: { data: letter }, text: letter });
    const cc = new FakeNode('CC', { text: `选项${letter}内容` });
    const row = new FakeNode('DIV', {
      className: 'answerBg',
      onClick: () => {
        badge.classList.toggle('check_answer_dx');
        const picked = ['A', 'B', 'C', 'D'].filter(l => {
          const b = qEl.querySelectorAll('.num_option_dx').find(x => x.getAttribute('data') === l);
          return b && b.classList.contains('check_answer_dx');
        });
        ansField.value = picked.join('');
        clickedItems.push(letter);
      },
    });
    row.appendChild(badge);
    row.appendChild(cc);
    qEl.appendChild(row);
  }
  body.appendChild(qEl);
} else if (scenario === 'judge_mooc2_ab') {
  const qEl = new FakeNode('DIV', { className: 'questionLi', text: '56. (判断题) 地球是圆的。' });
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'type200', value: '3' }));
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'typeName200', value: '判断题' }));
  ansField = new FakeNode('INPUT', { type: 'hidden', id: 'answer200', name: 'answer200', value: '' });
  qEl.appendChild(ansField);
  for (const [letter, label] of [['A', '对'], ['B', '错']]) {
    const badge = new FakeNode('SPAN', { className: 'num_option', attrs: { data: letter }, text: letter });
    const cc = new FakeNode('CC', { text: label });
    const row = new FakeNode('DIV', {
      className: 'answerBg',
      onClick: () => {
        qEl.querySelectorAll('.num_option').forEach(x => x.classList.remove('check_answer'));
        badge.classList.add('check_answer');
        ansField.value = letter;
        clickedItems.push(letter);
      },
    });
    row.appendChild(badge);
    row.appendChild(cc);
    qEl.appendChild(row);
  }
  body.appendChild(qEl);
} else if (scenario === 'judge_mobile_true_false') {
  const qEl = new FakeNode('DIV', { className: 'questionLi', text: '12. (判断题) 太阳从东边升起。' });
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'type300', value: '3' }));
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'typeName300', value: '判断题' }));
  // Start with stale wrong value "A" to prove explicit data="true" still normalizes it to "true"
  ansField = new FakeNode('INPUT', { type: 'hidden', id: 'answer300', name: 'answer300', value: 'A' });
  qEl.appendChild(ansField);
  for (const [letter, boolVal, label] of [['A', 'true', '对'], ['B', 'false', '错']]) {
    const badge = new FakeNode('SPAN', { className: 'num_option', attrs: { data: boolVal }, text: letter });
    const cc = new FakeNode('CC', { text: label });
    const row = new FakeNode('DIV', {
      className: 'answerBg',
      onClick: () => {
        qEl.querySelectorAll('.num_option').forEach(x => x.classList.remove('check_answer'));
        badge.classList.add('check_answer');
        // Simulate page click leaving stale value untouched so fallback must normalize using explicit data="true"
        clickedItems.push(boolVal);
      },
    });
    row.appendChild(badge);
    row.appendChild(cc);
    qEl.appendChild(row);
  }
  body.appendChild(qEl);
} else if (scenario === 'judge_no_attr_native_ab') {
  const qEl = new FakeNode('DIV', { className: 'questionLi', text: '15. (判断题) 1+1=2。' });
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'type350', value: '3' }));
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'typeName350', value: '判断题' }));
  ansField = new FakeNode('INPUT', { type: 'hidden', id: 'answer350', name: 'answer350', value: '' });
  qEl.appendChild(ansField);
  for (const [letter, label] of [['A', '对'], ['B', '错']]) {
    const badge = new FakeNode('SPAN', { className: 'num_option', text: letter });
    const cc = new FakeNode('CC', { text: label });
    const row = new FakeNode('DIV', {
      className: 'answerBg',
      onClick: () => {
        qEl.querySelectorAll('.num_option').forEach(x => x.classList.remove('check_answer'));
        badge.classList.add('check_answer');
        ansField.value = letter;
        clickedItems.push(letter);
      },
    });
    row.appendChild(badge);
    row.appendChild(cc);
    qEl.appendChild(row);
  }
  body.appendChild(qEl);
} else if (scenario === 'judge_no_visible_letter_ai_returns_a') {
  const qEl = new FakeNode('DIV', { className: 'questionLi', text: '18. (判断题) 光速最快。' });
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'type400', value: '3' }));
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'typeName400', value: '判断题' }));
  ansField = new FakeNode('INPUT', { type: 'hidden', id: 'answer400', name: 'answer400', value: '' });
  qEl.appendChild(ansField);
  for (const [boolVal, label] of [['true', '对'], ['false', '错']]) {
    const badge = new FakeNode('SPAN', { className: 'num_option', attrs: { data: boolVal }, text: '' });
    const cc = new FakeNode('CC', { text: label });
    const row = new FakeNode('DIV', {
      className: 'answerBg trueOrFalse',
      onClick: () => {
        qEl.querySelectorAll('.num_option').forEach(x => x.classList.remove('check_answer'));
        badge.classList.add('check_answer');
        ansField.value = boolVal;
        clickedItems.push(boolVal);
      },
    });
    row.appendChild(badge);
    row.appendChild(cc);
    qEl.appendChild(row);
  }
  body.appendChild(qEl);
} else if (scenario === 'dom_diag_snapshot') {
  const qEl = new FakeNode('DIV', { className: 'questionLi', text: '1. (多选题) 测试题' });
  qEl.appendChild(new FakeNode('SCRIPT', { text: 'window.__secret = 1;' }));
  qEl.appendChild(new FakeNode('STYLE', { text: '.x { color: red; }' }));
  qEl.appendChild(new FakeNode('IMG', { attrs: { src: 'data:image/png;base64,AAAAABBBBBCCCCC12345==' } }));
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'type900', value: '1' }));
  qEl.appendChild(new FakeNode('INPUT', { type: 'hidden', name: 'typeName900', value: '多选题' }));
  ansField = new FakeNode('INPUT', { type: 'hidden', id: 'answer900', name: 'answer900', value: 'AB' });
  qEl.appendChild(ansField);
  const opt = new FakeNode('DIV', { className: 'answerBg', attrs: { data: 'A' } });
  opt.appendChild(new FakeNode('SPAN', { className: 'num_option_dx', attrs: { data: 'A' }, text: 'A' }));
  opt.appendChild(new FakeNode('CC', { text: '选项A' }));
  qEl.appendChild(opt);
  body.appendChild(qEl);
}

const win = buildEnv(body);
const result = vm.runInNewContext(script, win);
console.log(JSON.stringify({
  result,
  ansValue: ansField ? ansField.value : null,
  clickedItems,
}));
"""


class _StubBridge:
    platform_name = "test_webview"

    def __init__(self, url: str = "https://mooc1.chaoxing.com/work?workId=1&token=SECRET9999") -> None:
        self._url = url
        self.eval_calls: list[tuple[str, str | None]] = []

    def get_url(self) -> str:
        return self._url

    def get_muted(self) -> bool:
        return True

    def eval_js(self, script: str, frame_id: str | None = None, timeout: float = 15.0):
        self.eval_calls.append((script, frame_id))
        return json.dumps(
            {
                "ok": True,
                "scope": "question",
                "url": self._url,
                "html": '<div class="questionLi"><img src="data:image/png;base64,ABC123=="></div>',
            }
        )


class MultiChoiceJudgeAndDiagTests(unittest.TestCase):
    def _run_node(self, scenario: str, script: str) -> dict:
        node_bin = shutil.which("node")
        if not node_bin:
            self.skipTest("node is not installed")
        proc = subprocess.run(
            [node_bin, "-e", _NODE_DOM_HARNESS],
            input=json.dumps({"scenario": scenario, "script": script}),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=20,
        )
        self.assertEqual(
            proc.returncode,
            0,
            f"Node harness failed ({scenario}).\nstdout:\n{proc.stdout}\nstderr:\n{proc.stderr}",
        )
        return json.loads(proc.stdout.strip().splitlines()[-1])

    def test_ring_log_limit_is_10mb(self) -> None:
        self.assertEqual(LOG_MAX_BYTES, 10 * 1024 * 1024)
        controller = PipelineController(_StubBridge())
        _fname, content = _build_debug_log_bundle(controller)
        self.assertIn("上限 10 MB", content)

    def test_prompt_rule_2_forbids_merged_multichoice_letters(self) -> None:
        sample_q = [{"id": "1", "type": "多选题", "text": "题目内容"}]
        text_prompt = build_text_prompt(sample_q, include_local_images=False)
        mm_parts = _build_deepseek_multimodal_content(sample_q)
        mm_text = str(mm_parts[0]["text"])
        for p in (text_prompt, mm_text):
            self.assertIn("禁止合并写成", p)
            self.assertIn('["A", "C"]', p)

    def test_python_normalize_answer_for_multichoice_and_safety_guards(self) -> None:
        q_multi = {"id": "75", "type": "多选题"}
        self.assertEqual(normalize_answer_for_question(q_multi, ["ABCD"]), ["A", "B", "C", "D"])
        self.assertEqual(normalize_answer_for_question(q_multi, "ABD"), ["A", "B", "D"])
        self.assertEqual(normalize_answer_for_question(q_multi, ["A, C, D"]), ["A", "C", "D"])
        self.assertEqual(normalize_answer_for_question(q_multi, ["A、B、D"]), ["A", "B", "D"])
        self.assertEqual(normalize_answer_for_question(q_multi, ["A B C"]), ["A", "B", "C"])
        self.assertEqual(normalize_answer_for_question(q_multi, ["AB", "BD"]), ["A", "B", "D"])
        self.assertEqual(normalize_answer_for_question(q_multi, ["a", "c", "a"]), ["A", "C"])
        # Non-letter option text or refusal must not be mangled
        self.assertEqual(normalize_answer_for_question(q_multi, ["无法识别"]), ["无法识别"])
        self.assertEqual(normalize_answer_for_question(q_multi, ["社会主义核心价值观"]), ["社会主义核心价值观"])

        q_indef = {"id": "76", "type": "不定项选择题"}
        self.assertEqual(normalize_answer_for_question(q_indef, ["BCD"]), ["B", "C", "D"])

        q_sort = {"id": "77", "type": "排序题（请按正确先后顺序返回选项字母数组）"}
        self.assertEqual(normalize_answer_for_question(q_sort, ["D→A→C→B"]), ["D", "A", "C", "B"])

        # Safety guards: NEVER split fill-in-the-blank, subjective, or composite sub-questions
        self.assertEqual(
            normalize_answer_for_question({"id": "10", "type": "填空题（共 1 空，请按顺序返回 1 个答案）"}, ["AB"]),
            ["AB"],
        )
        self.assertEqual(
            normalize_answer_for_question({"id": "11", "type": "主观计算/简答题"}, ["ABCD"]),
            ["ABCD"],
        )
        self.assertEqual(
            normalize_answer_for_question({"id": "12", "type": "完型填空（共 2 小题，请按顺序返回 2 个选项字母）"}, ["A", "ACD"]),
            ["A", "ACD"],
        )
        self.assertEqual(
            normalize_answer_for_question({"id": "13", "type": "阅读理解（共 2 小题，请按顺序返回 2 个选项字母）"}, ["B", "BD"]),
            ["B", "BD"],
        )

        # End-to-end via _order_answers_for_questions
        ordered = _order_answers_for_questions(
            [
                {"id": "1", "type": "单选题"},
                {"id": "2", "type": "多选题"},
                {"id": "3", "type": "填空题（共 1 空）"},
            ],
            {"2": ["ACD"], "1": ["B"], "3": ["AB"]},
        )
        self.assertEqual(ordered, {"1": ["B"], "2": ["A", "C", "D"], "3": ["AB"]})

    def test_js_multichoice_splits_compact_string_fallback(self) -> None:
        js = build_fill_single_answer_js("1", ["ABCD"])
        res = self._run_node("multi_choice_compact", js)
        self.assertIn("已勾选 A, B, C, D", res["result"])
        self.assertEqual(res["ansValue"], "ABCD")
        self.assertEqual(res["clickedItems"], ["A", "B", "C", "D"])

    def test_js_judge_mooc2_ab_preserves_native_ab_and_never_overwrites_true_false(self) -> None:
        # AI returns "对" on a mooc2 page whose DOM has data="A"/"B"
        js_true = build_fill_single_answer_js("1", ["对"])
        res_true = self._run_node("judge_mooc2_ab", js_true)
        self.assertIn("已勾选 对 (ans=A)", res_true["result"])
        self.assertEqual(res_true["ansValue"], "A")
        self.assertEqual(res_true["clickedItems"], ["A"])

        # AI returns "错" -> must preserve B, never overwrite with false
        js_false = build_fill_single_answer_js("1", ["错"])
        res_false = self._run_node("judge_mooc2_ab", js_false)
        self.assertIn("已勾选 错 (ans=B)", res_false["result"])
        self.assertEqual(res_false["ansValue"], "B")
        self.assertEqual(res_false["clickedItems"], ["B"])

    def test_js_judge_mobile_explicit_true_false_still_normalizes(self) -> None:
        # Mobile/exam page whose DOM explicitly declares data="true"/"false"
        js = build_fill_single_answer_js("1", ["A"])
        res = self._run_node("judge_mobile_true_false", js)
        self.assertIn("(ans=true)", res["result"])
        self.assertEqual(res["ansValue"], "true")

    def test_js_judge_no_attr_respects_native_click_value(self) -> None:
        # Page with no data/val attr where native click writes "A": fallback must NOT overwrite "A" with "true"
        js = build_fill_single_answer_js("1", ["对"])
        res = self._run_node("judge_no_attr_native_ab", js)
        self.assertEqual(res["ansValue"], "A")

    def test_js_judge_no_visible_letter_matches_when_ai_returns_a_or_b(self) -> None:
        # Page has only data="true"/"false" + 对/错 (no visible A/B), AI drifts and outputs "A" or "B"
        res_a = self._run_node("judge_no_visible_letter_ai_returns_a", build_fill_single_answer_js("1", ["A"]))
        self.assertNotIn("未匹配到选项", res_a["result"])
        self.assertEqual(res_a["ansValue"], "true")

        res_b = self._run_node("judge_no_visible_letter_ai_returns_a", build_fill_single_answer_js("1", ["B"]))
        self.assertNotIn("未匹配到选项", res_b["result"])
        self.assertEqual(res_b["ansValue"], "false")

    def test_js_dom_diagnostic_snapshot_sanitizes_html_and_extracts_metadata(self) -> None:
        js = build_dom_diagnostic_snapshot_js(q_id="1", card_index=None, max_html_chars=6000)
        res = self._run_node("dom_diag_snapshot", js)
        snap = json.loads(res["result"])
        self.assertTrue(snap["ok"])
        self.assertEqual(snap["scope"], "question")
        self.assertEqual(snap["typeCode"], "1")
        self.assertEqual(snap["typeName"], "多选题")
        self.assertEqual(snap["answerFields"][0]["value"], "AB")
        self.assertEqual(snap["candidates"][0]["badgeData"], "A")
        self.assertNotIn("__secret", snap["html"])
        self.assertNotIn("color: red", snap["html"])
        self.assertIn("[OMITTED]", snap["html"])
        self.assertNotIn("AAAAABBBBB", snap["html"])

    def test_bridge_dom_diag_snapshot_rate_limit_sanitization_and_backend_only(self) -> None:
        self.assertTrue(_is_fill_warning_message("第 75 题: 未匹配到选项 (ABCD)"))
        self.assertTrue(_is_fill_warning_message("第 1 题: 回填 JS 异常 (TypeError)"))
        self.assertFalse(_is_fill_warning_message("第 1 题: 已勾选 A (ans=A)"))

        cleaned = _sanitize_diag_text("url?token=abcdef1234&cookie=xyz999 data:image/jpeg;base64,QUJDREVGRw==")
        self.assertNotIn("abcdef1234", cleaned)
        self.assertNotIn("xyz999", cleaned)
        self.assertNotIn("QUJDREVGRw==", cleaned)
        self.assertIn("[REDACTED]", cleaned)
        self.assertIn("[OMITTED]", cleaned)

        bridge = _StubBridge()
        ctrl = PipelineController(bridge)
        ctrl._reset_dom_diag_budget()
        with mock.patch("core.bridge.log.warning") as mock_log_warn, mock.patch(
            "core.bridge.event_bus.emit_log"
        ) as mock_ui_log:
            # Question-level: allows at most 5 dumps per task
            for i in range(7):
                ok = ctrl._log_dom_diagnostic_snapshot(f"未匹配到选项 #{i}", q_id=str(i + 1), opts=["ABCD"])
                self.assertEqual(ok, i < 5)
            self.assertEqual(mock_log_warn.call_count, 5)
            # Never spams frontend UI log panel
            self.assertEqual(mock_ui_log.call_count, 0)
            logged_text = mock_log_warn.call_args_list[0].args[1]
            self.assertNotIn("SECRET9999", logged_text)
            self.assertNotIn("ABC123==", logged_text)

            # Page-level: allows at most 1 dump per URL per task
            self.assertTrue(ctrl._log_dom_diagnostic_snapshot("未检测到题目", q_id=None))
            self.assertFalse(ctrl._log_dom_diagnostic_snapshot("未检测到题目-重复", q_id=None))
            self.assertEqual(mock_log_warn.call_count, 6)

            # Reset budget for next solve task
            ctrl._reset_dom_diag_budget()
            self.assertTrue(ctrl._log_dom_diagnostic_snapshot("新任务未检测到题目", q_id=None))
            self.assertEqual(mock_log_warn.call_count, 7)

    def test_log_sanitization_masks_all_pii_and_is_idempotent(self) -> None:
        self.assertEqual(mask_account("15072928798"), "150****98")
        self.assertEqual(mask_account("alice.chen@example.com"), "al****@example.com")
        self.assertEqual(mask_account("150****98"), "150****98")

        raw = (
            "22:42:42 [INFO] 已保存学习通账号: 15072928798\n"
            "22:44:47 [INFO] 自动登录: 已使用账号 15072928798 触发登录\n"
            "22:45:00 [INFO] [位置签到] 北京市海淀区中关村大街1号 (39.98412,116.30749) -> 签到成功\n"
            "22:45:05 [INFO] URL: https://mooc1.chaoxing.com/mooc-ans/mooc2/work/dowork?"
            "courseId=266097630&classId=151969613&cpi=488131696&workId=59336812"
            "&standardEnc=6b5bb25501d927cbcb44f7476d9cbb8a&enc=2b2c20cc4aede091a6d3680adb64b708\n"
            "22:45:10 [ERROR] Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig key=sk-abc1234567890xyz99 "
            "user=bob.smith@school.edu.cn\n"
        )
        cleaned = sanitize_log_text(raw)
        # Sensitive data removed
        self.assertNotIn("15072928798", cleaned)
        self.assertIn("150****98", cleaned)
        self.assertNotIn("海淀区中关村", cleaned)
        self.assertNotIn("39.98412", cleaned)
        self.assertIn("[位置签到] [位置已脱敏] -> 签到成功", cleaned)
        self.assertNotIn("488131696", cleaned)
        self.assertNotIn("6b5bb25501d927cbcb44f7476d9cbb8a", cleaned)
        self.assertNotIn("2b2c20cc4aede091a6d3680adb64b708", cleaned)
        self.assertNotIn("eyJhbGciOiJIUzI1NiJ9", cleaned)
        self.assertNotIn("sk-abc1234567890xyz99", cleaned)
        self.assertNotIn("bob.smith@school.edu.cn", cleaned)
        self.assertIn("bo****@school.edu.cn", cleaned)
        # Non-sensitive debugging identifiers preserved
        self.assertIn("courseId=266097630", cleaned)
        self.assertIn("workId=59336812", cleaned)
        self.assertIn("cpi=[REDACTED]", cleaned)
        self.assertIn("enc=[REDACTED]", cleaned)
        # Idempotent
        self.assertEqual(sanitize_log_text(cleaned), cleaned)

    def test_capped_file_handler_and_export_bundle_redact_legacy_and_live_logs(self) -> None:
        with tempfile.TemporaryDirectory(prefix="xxt_log_redact_") as tmpdir:
            log_path = pathlib.Path(tmpdir) / "app.log"
            # Seed with legacy pre-upgrade unredacted line
            log_path.write_text(
                "22:42:42 [INFO] [XxtAssistant] 已保存学习通账号: 13800138000\n",
                encoding="utf-8",
            )
            handler = CappedTailFileHandler(log_path, max_bytes=1024 * 1024)
            try:
                rec = logging.LogRecord(
                    name="XxtAssistant",
                    level=logging.INFO,
                    pathname=__file__,
                    lineno=1,
                    msg="自动登录: 已使用账号 13912345678 触发登录",
                    args=(),
                    exc_info=None,
                )
                handler.emit(rec)
            finally:
                handler.close()

            disk_text = log_path.read_text(encoding="utf-8")
            self.assertNotIn("13912345678", disk_text)
            self.assertIn("139****78", disk_text)

            # Debug log bundle export must also scrub legacy unredacted lines + URL params + cache meta URL
            cache_path = pathlib.Path(tmpdir) / "question_cache.json"
            cache_path.write_text(
                json.dumps(
                    {
                        "updated_at": "2026-12-31 14:00:00",
                        "meta": {
                            "mode": "homework",
                            "url": "https://mooc1.chaoxing.com/work?courseId=1001&cpi=99887766&enc=deadbeef12345678",
                        },
                        "total_questions": 10,
                        "total_batches": 1,
                        "answers": {"1": ["A"]},
                    }
                ),
                encoding="utf-8",
            )
            bridge = _StubBridge(
                url="https://mooc1.chaoxing.com/work?courseId=1001&cpi=99887766&standardEnc=cafe12345678&enc=deadbeef12345678"
            )
            controller = PipelineController(bridge)
            with mock.patch("core.server.LOG_FILE", log_path), mock.patch(
                "core.server.QUESTION_CACHE_FILE", cache_path
            ):
                _fname, bundle = _build_debug_log_bundle(controller)

            self.assertNotIn("13800138000", bundle)
            self.assertIn("138****00", bundle)
            self.assertNotIn("99887766", bundle)
            self.assertNotIn("deadbeef12345678", bundle)
            self.assertNotIn("cafe12345678", bundle)
            self.assertIn("courseId=1001", bundle)


if __name__ == "__main__":
    unittest.main()
