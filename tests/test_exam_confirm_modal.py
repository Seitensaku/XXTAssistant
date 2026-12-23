from __future__ import annotations

import json
import shutil
import subprocess
import unittest

from core.scripts import build_chapter_quiz_confirm_js


NODE_HARNESS = r"""
const vm = require('node:vm');

let ACTIVE_CLICKS = [];

function splitSelectorList(selector) {
  return String(selector || '').split(',').map(s => s.trim()).filter(Boolean);
}

function getAttr(el, name) {
  if (name === 'id') return el.id || null;
  if (name === 'class') return el.className || null;
  if (name === 'onclick') {
    if (typeof el.onclick === 'function') return '';
    if (el.onclick) return String(el.onclick);
    return Object.prototype.hasOwnProperty.call(el.attrs, 'onclick') ? el.attrs.onclick : null;
  }
  if (name === 'type' && el.type) return el.type;
  if (Object.prototype.hasOwnProperty.call(el.attrs, name)) return el.attrs[name];
  return null;
}

function matchesCompound(el, comp) {
  if (!comp) return false;
  let i = 0;
  const tagMatch = comp.match(/^([a-zA-Z0-9*]+)/);
  if (tagMatch) {
    const tag = tagMatch[1];
    if (tag !== '*' && el.tagName !== tag.toUpperCase()) return false;
    i = tag.length;
  }
  while (i < comp.length) {
    const ch = comp[i];
    if (ch === '#') {
      const mm = comp.slice(i + 1).match(/^[A-Za-z0-9_-]+/);
      if (!mm || (el.id || '') !== mm[0]) return false;
      i += 1 + mm[0].length;
    } else if (ch === '.') {
      const mm = comp.slice(i + 1).match(/^[A-Za-z0-9_-]+/);
      if (!mm) return false;
      const classes = String(el.className || '').split(/\s+/).filter(Boolean);
      if (!classes.includes(mm[0])) return false;
      i += 1 + mm[0].length;
    } else if (ch === '[') {
      const end = comp.indexOf(']', i);
      if (end < 0) return false;
      const expr = comp.slice(i + 1, end).trim();
      const mOp = expr.match(/^([A-Za-z0-9_-]+)\s*(\*=|^=|\$=|~=|=)\s*(.*)$/);
      let attr = expr;
      let op = 'exists';
      let val = '';
      if (mOp) {
        attr = mOp[1];
        op = mOp[2];
        val = mOp[3].trim();
        if ((val.startsWith('"') && val.endsWith('"')) || (val.startsWith("'") && val.endsWith("'"))) {
          val = val.slice(1, -1);
        }
      }
      const actual = getAttr(el, attr);
      if (op === 'exists') {
        if (actual === null) return false;
      } else {
        const actualStr = actual === null ? '' : String(actual);
        if (op === '=' && actualStr !== val) return false;
        if (op === '*=' && !actualStr.includes(val)) return false;
        if (op === '^=' && !actualStr.startsWith(val)) return false;
        if (op === '$=' && !actualStr.endsWith(val)) return false;
        if (op === '~=' && !actualStr.split(/\s+/).includes(val)) return false;
      }
      i = end + 1;
    } else {
      return false;
    }
  }
  return true;
}

function matchesSelector(el, selector) {
  const parts = String(selector || '').trim().split(/\s+/).filter(Boolean);
  if (!parts.length) return false;
  if (!matchesCompound(el, parts[parts.length - 1])) return false;
  if (parts.length === 1) return true;
  let anc = el.parentElement;
  let idx = parts.length - 2;
  while (anc && idx >= 0) {
    if (matchesCompound(anc, parts[idx])) idx -= 1;
    anc = anc.parentElement;
  }
  return idx < 0;
}

class MockElement {
  constructor(tag, opts = {}) {
    this.tagName = String(tag || 'div').toUpperCase();
    this.children = [];
    this.parentElement = null;
    this.parentNode = null;
    this.attrs = Object.assign({}, opts.attrs || {});
    this.id = opts.id || this.attrs.id || '';
    this.className = opts.className || this.attrs.class || '';
    this.type = opts.type || this.attrs.type || '';
    if (this.id) this.attrs.id = this.id;
    if (this.className) this.attrs.class = this.className;
    if (this.type) this.attrs.type = this.type;
    this.style = Object.assign({
      display: 'block',
      visibility: 'visible',
      opacity: '1',
      position: 'static',
      zIndex: 'auto',
      backgroundColor: 'rgba(0, 0, 0, 0)',
    }, opts.style || {});
    this._text = opts.text || '';
    this.value = opts.value || '';
    this.onclick = opts.onclick || '';
    this.contentWindow = opts.contentWindow || null;
    this.contentDocument = opts.contentDocument || null;
    this.complete = true;
    this.naturalWidth = 100;
    this.naturalHeight = 100;
    this.testId = opts.testId || '';
    this.ownerDocument = null;
    this.classList = {
      contains: (cls) => String(this.className || '').split(/\s+/).filter(Boolean).includes(cls),
      add: (cls) => {
        const set = new Set(String(this.className || '').split(/\s+/).filter(Boolean));
        set.add(cls);
        this.className = Array.from(set).join(' ');
        this.attrs.class = this.className;
      },
      remove: (cls) => {
        const set = new Set(String(this.className || '').split(/\s+/).filter(Boolean));
        set.delete(cls);
        this.className = Array.from(set).join(' ');
        this.attrs.class = this.className;
      },
    };
  }

  appendChild(child) {
    child.parentElement = this;
    child.parentNode = this;
    if (this.ownerDocument) child.ownerDocument = this.ownerDocument;
    this.children.push(child);
    return child;
  }

  get textContent() {
    let out = this._text || '';
    for (const ch of this.children) out += ch.textContent;
    return out;
  }

  set textContent(v) {
    this._text = String(v == null ? '' : v);
    this.children = [];
  }

  get innerText() {
    return this.textContent;
  }

  set innerText(v) {
    this.textContent = v;
  }

  getAttribute(name) {
    return getAttr(this, name);
  }

  setAttribute(name, value) {
    const v = String(value);
    if (name === 'id') this.id = v;
    else if (name === 'class') this.className = v;
    else if (name === 'onclick') this.onclick = v;
    else this.attrs[name] = v;
  }

  hasAttribute(name) {
    return this.getAttribute(name) !== null;
  }

  removeAttribute(name) {
    delete this.attrs[name];
    if (name === 'id') this.id = '';
    if (name === 'class') this.className = '';
  }

  getBoundingClientRect() {
    const hidden = this.style.display === 'none' || this.style.visibility === 'hidden';
    const isFrame = this.tagName === 'IFRAME' || this.tagName === 'FRAME';
    const w = hidden ? 0 : (isFrame ? 300 : 120);
    const h = hidden ? 0 : (isFrame ? 200 : 32);
    return { left: 0, top: 0, right: w, bottom: h, width: w, height: h, x: 0, y: 0 };
  }

  click() {
    this.clicked = true;
    const winTag = (this.ownerDocument && this.ownerDocument._winTag) || 'doc';
    const name = this.testId || this.tagName;
    ACTIVE_CLICKS.push(`${winTag}:${name}:${(this.textContent || '').trim()}`);
    if (typeof this.onclick === 'function') this.onclick();
  }

  closest(selector) {
    const sels = splitSelectorList(selector);
    let cur = this;
    while (cur) {
      if (sels.some(sel => matchesSelector(cur, sel))) return cur;
      cur = cur.parentElement;
    }
    return null;
  }

  querySelectorAll(selector) {
    const out = [];
    const sels = splitSelectorList(selector);
    const walk = (node) => {
      for (const ch of node.children) {
        if (sels.some(sel => matchesSelector(ch, sel))) out.push(ch);
        walk(ch);
      }
    };
    walk(this);
    return out;
  }

  querySelector(selector) {
    const list = this.querySelectorAll(selector);
    return list.length ? list[0] : null;
  }

  contains(other) {
    let cur = other;
    while (cur) {
      if (cur === this) return true;
      cur = cur.parentElement;
    }
    return false;
  }

  focus() {}
  scrollIntoView() {}
}

class MockDocument {
  constructor(win, winTag) {
    this._win = win;
    this._winTag = winTag || 'main';
    this.documentElement = new MockElement('html', {});
    this.documentElement.ownerDocument = this;
    this.head = new MockElement('head', {});
    this.body = new MockElement('body', {});
    this.documentElement.appendChild(this.head);
    this.documentElement.appendChild(this.body);
    this.readyState = 'complete';
  }

  createElement(tag) {
    const e = new MockElement(tag, {});
    e.ownerDocument = this;
    return e;
  }

  querySelectorAll(selector) {
    return this.documentElement.querySelectorAll(selector);
  }

  querySelector(selector) {
    const list = this.querySelectorAll(selector);
    return list.length ? list[0] : null;
  }

  getElementById(id) {
    const all = this.documentElement.querySelectorAll('*');
    return all.find(e => e.id === id) || null;
  }

  createTreeWalker() {
    return { nextNode: () => null };
  }
}

function createWindow(winTag) {
  const win = {
    document: null,
    parent: null,
    location: { href: 'https://mooc1-api.chaoxing.com/exam-ans/exam/test/reVersionTestStartNew?start=0&isphone=true' },
    innerWidth: 390,
    innerHeight: 844,
    getComputedStyle(el) {
      const st = (el && el.style) || {};
      return {
        display: st.display || 'block',
        visibility: st.visibility || 'visible',
        opacity: st.opacity === undefined ? '1' : String(st.opacity),
        position: st.position || 'static',
        zIndex: st.zIndex === undefined ? 'auto' : String(st.zIndex),
        backgroundColor: st.backgroundColor || 'rgba(0, 0, 0, 0)',
        overflowX: 'visible',
        overflowY: 'visible',
        cursor: 'pointer',
      };
    },
    scrollTo() {},
    confirm() { return true; },
    alert() {},
  };
  win.window = win;
  win.self = win;
  win.top = win;
  win.parent = win;
  win.document = new MockDocument(win, winTag);
  return win;
}

function add(doc, parent, tag, opts = {}) {
  const e = new MockElement(tag, opts);
  e.ownerDocument = doc;
  parent.appendChild(e);
  return e;
}

function attachIframe(parentWin, childWin, doc) {
  const frame = add(doc, doc.body, 'iframe', { attrs: { src: 'child.html' } });
  frame.contentWindow = childWin;
  frame.contentDocument = childWin.document;
  childWin.parent = parentWin;
  childWin.frameElement = frame;
  return frame;
}

function runTarget(win) {
  const clicks = [];
  ACTIVE_CLICKS = clicks;
  const sandbox = {
    window: win,
    document: win.document,
    NodeFilter: { SHOW_ELEMENT: 1 },
    console,
  };
  const script = new vm.Script(TARGET_JS, { filename: 'confirm.js' });
  const raw = script.runInNewContext(sandbox, { timeout: 5000 });
  return { result: JSON.parse(raw), clicks };
}

function main(scenario) {
  if (scenario === 'syntax') {
    new vm.Script(TARGET_JS, { filename: 'confirm.js' });
    process.stdout.write(JSON.stringify({ syntaxOk: true }));
    return;
  }

  const win = createWindow('main');
  let out;

  if (scenario === 'mobile_span') {
    const modal = add(win.document, win.document.body, 'div', { text: '您确定要交卷吗?' });
    add(win.document, modal, 'span', { text: '取消', testId: 'mobile-cancel' });
    add(win.document, modal, 'span', { text: '确定', testId: 'mobile-confirm' });
    out = runTarget(win);
  } else if (scenario === 'mobile_div') {
    const modal = add(win.document, win.document.body, 'div', {
      text: '您确定要交卷吗?',
      style: { position: 'fixed', zIndex: '30' },
    });
    add(win.document, modal, 'div', { text: '取消', testId: 'mobile-div-cancel' });
    add(win.document, modal, 'div', { text: '确定', testId: 'mobile-div-confirm' });
    out = runTarget(win);
  } else if (scenario === 'child_iframe') {
    const childWin = createWindow('child');
    attachIframe(win, childWin, win.document);
    const modal = add(childWin.document, childWin.document.body, 'div', { text: '您确定要交卷吗?' });
    add(childWin.document, modal, 'span', { text: '取消', testId: 'iframe-cancel' });
    add(childWin.document, modal, 'span', { text: '确定', testId: 'iframe-confirm' });
    out = runTarget(win);
  } else if (scenario === 'plain_text') {
    const box = add(win.document, win.document.body, 'div', { text: '请在确认题目无误后继续操作' });
    add(win.document, box, 'p', { text: '本题题干正文内容' });
    add(win.document, box, 'span', { text: '确定', testId: 'plain-confirm' });
    out = runTarget(win);
  } else if (scenario === 'overlay_only') {
    const modal = add(win.document, win.document.body, 'div', {
      text: '确定要交卷吗?',
      style: { position: 'absolute', zIndex: '88' },
    });
    add(win.document, modal, 'span', { text: '确定', testId: 'overlay-confirm' });
    out = runTarget(win);
  } else if (scenario === 'real_mobile_jquery_touchend') {
    const msg = add(win.document, win.document.body, 'div', {
      id: 'msg',
      className: 'rescan_main hint_pop',
      style: { display: 'block' },
    });
    add(win.document, msg, 'div', { className: 'msg-title' });
    const content = add(win.document, msg, 'div', { className: 'msg-content' });
    add(win.document, content, 'div', { className: 'msg-content-middle', text: '您确定要交卷吗?' });
    const btns = add(win.document, content, 'div', { className: 'msg-content-b' });
    const okBtn = add(win.document, btns, 'span', {
      className: 'msg-content-left msg-content-ok',
      text: '确定',
      testId: 'real-confirm',
    });
    add(win.document, btns, 'span', {
      className: 'msg-content-right msg-content-cancel',
      text: '取消',
      testId: 'real-cancel',
    });
    const eventMap = new Map();
    eventMap.set(okBtn, { touchend: [function () {}] });
    const jq = function (el) {
      return {
        trigger(type) {
          const winTag = (el.ownerDocument && el.ownerDocument._winTag) || 'doc';
          ACTIVE_CLICKS.push(`${winTag}:jq-${type}:${(el.textContent || '').trim()}`);
        },
      };
    };
    jq._data = function (el, key) {
      if (key === 'events') return eventMap.get(el) || null;
      return undefined;
    };
    win.jQuery = jq;
    win.$ = jq;
    out = runTarget(win);
  } else {
    throw new Error('unknown scenario: ' + scenario);
  }

  process.stdout.write(JSON.stringify(out));
}

main(process.argv[2]);
"""


class ExamConfirmModalTests(unittest.TestCase):
    def _run_node(self, scenario: str) -> dict:
        node = shutil.which("node")
        if not node:
            self.skipTest("node is not installed")
        target_js = build_chapter_quiz_confirm_js()
        script = (
            "const TARGET_JS = "
            + json.dumps(target_js, ensure_ascii=True)
            + ";\n"
            + NODE_HARNESS
        )
        proc = subprocess.run(
            [node, "-", scenario],
            input=script,
            text=True,
            encoding="utf-8",
            capture_output=True,
            timeout=30,
        )
        self.assertEqual(
            proc.returncode,
            0,
            msg=f"node harness failed.\nstdout:\n{proc.stdout}\nstderr:\n{proc.stderr}",
        )
        return json.loads(proc.stdout.strip())

    def test_generated_js_has_valid_syntax(self) -> None:
        res = self._run_node("syntax")
        self.assertTrue(res.get("syntaxOk"))

    def test_mobile_modal_with_plain_span_confirm_is_clicked(self) -> None:
        res = self._run_node("mobile_span")
        self.assertTrue(res["result"]["confirmed"])
        self.assertEqual(res["result"]["selector"], "semantic-confirm-dialog")
        self.assertEqual(res["result"]["text"], "确定")
        self.assertIn("main:mobile-confirm:确定", res["clicks"])
        self.assertNotIn("main:mobile-cancel:取消", res["clicks"])

    def test_mobile_modal_with_plain_div_confirm_is_clicked(self) -> None:
        res = self._run_node("mobile_div")
        self.assertTrue(res["result"]["confirmed"])
        self.assertEqual(res["result"]["selector"], "semantic-confirm-dialog")
        self.assertEqual(res["result"]["text"], "确定")
        self.assertIn("main:mobile-div-confirm:确定", res["clicks"])
        self.assertNotIn("main:mobile-div-cancel:取消", res["clicks"])

    def test_child_iframe_confirm_modal_is_clicked(self) -> None:
        res = self._run_node("child_iframe")
        self.assertTrue(res["result"]["confirmed"])
        self.assertEqual(res["result"]["selector"], "semantic-confirm-dialog")
        self.assertEqual(res["result"]["text"], "确定")
        self.assertIn("child:iframe-confirm:确定", res["clicks"])
        self.assertNotIn("child:iframe-cancel:取消", res["clicks"])

    def test_plain_body_confirm_text_is_not_clicked(self) -> None:
        res = self._run_node("plain_text")
        self.assertFalse(res["result"]["confirmed"])
        self.assertEqual(res["clicks"], [])

    def test_overlay_only_semantic_fallback_is_clicked(self) -> None:
        res = self._run_node("overlay_only")
        self.assertTrue(res["result"]["confirmed"])
        self.assertEqual(res["result"]["selector"], "semantic-confirm-dialog")
        self.assertIn("main:overlay-confirm:确定", res["clicks"])

    def test_real_mobile_jquery_touchend_triggers_touchend_without_click(self) -> None:
        res = self._run_node("real_mobile_jquery_touchend")
        self.assertTrue(res["result"]["confirmed"])
        self.assertEqual(res["result"]["selector"], "#msg .msg-content-ok")
        self.assertIn("main:jq-touchend:确定", res["clicks"])
        self.assertNotIn("main:real-confirm:确定", res["clicks"])
        self.assertFalse(any(":click:" in click for click in res["clicks"]))
        self.assertNotIn("main:real-cancel:取消", res["clicks"])


if __name__ == "__main__":
    unittest.main()
