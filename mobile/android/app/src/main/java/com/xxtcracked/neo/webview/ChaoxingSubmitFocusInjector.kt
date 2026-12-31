package com.xxtcracked.neo.webview

/**
 * Android-only JS helpers for one-tap Submit from the top-right status pill:
 * 1. Syncs rich-text editors (UEditor) and triggers Chaoxing's real submit button (交卷 / 提交).
 * 2. Detects Chaoxing's confirmation dialog ("是否确认提交/交卷") and centers + scales it smoothly
 *    to the exact physical center of `window.visualViewport` (works cleanly on both mobile and
 *    unscaled desktop-width Chaoxing pages, with full-viewport backdrop strictly below the dialog).
 * 3. After the user confirms submission, detects either an in-place or navigated result screen
 *    (score / 待批阅 / 提交成功) and adaptively centers + scales it to fit any phone screen size.
 */
object ChaoxingSubmitFocusInjector {

    fun buildTriggerSubmitAndWatchJs(): String = """
        (function() {
          try {
            function collectDocs() {
              var out = [];
              var seen = new Set();
              function walk(win, depth) {
                if (!win || depth > 4) return;
                try {
                  var d = win.document;
                  if (!d || seen.has(d)) return;
                  seen.add(d);
                  out.push({ win: win, doc: d });
                  var frames = d.querySelectorAll('iframe, frame');
                  for (var i = 0; i < frames.length; i++) {
                    try {
                      if (frames[i].contentWindow) walk(frames[i].contentWindow, depth + 1);
                    } catch (_) {}
                  }
                } catch (_) {}
              }
              walk(window, 0);
              return out;
            }

            function isVisible(el) {
              if (!el || !el.getBoundingClientRect) return false;
              var st = (el.ownerDocument.defaultView || window).getComputedStyle(el);
              if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) < 0.05) {
                return false;
              }
              var r = el.getBoundingClientRect();
              return r.width >= 16 && r.height >= 14;
            }

            function cleanText(el) {
              return String((el && (el.innerText || el.textContent || el.value)) || '').replace(/\s+/g, ' ').trim();
            }

            function syncEditors(ctx) {
              try {
                var w = ctx.win;
                if (w.UE && w.UE.instants) {
                  Object.keys(w.UE.instants).forEach(function(k) {
                    try {
                      var inst = w.UE.instants[k];
                      if (inst && typeof inst.sync === 'function') inst.sync();
                    } catch (_) {}
                  });
                }
              } catch (_) {}
            }

            function clickElementClean(el) {
              try {
                if (el.scrollIntoView) {
                  el.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' });
                }
              } catch (_) {}
              try {
                el.click();
                return true;
              } catch (_) {
                try {
                  var w = el.ownerDocument.defaultView || window;
                  var r = el.getBoundingClientRect();
                  el.dispatchEvent(new w.MouseEvent('click', {
                    bubbles: true, cancelable: true, view: w,
                    clientX: r.left + r.width / 2, clientY: r.top + r.height / 2
                  }));
                  return true;
                } catch (__) {
                  return false;
                }
              }
            }

            function findSubmitButton(docs) {
              var exactTexts = {
                '交卷': 100,
                '提交': 98,
                '提交试卷': 100,
                '提交作业': 100,
                '提交答卷': 100,
                '提交测验': 96,
                '确认交卷': 95,
                '整卷交卷': 95
              };
              var best = null;
              var bestScore = -1;

              for (var di = 0; di < docs.length; di++) {
                var d = docs[di].doc;
                var nodes = d.querySelectorAll('a, button, input[type="button"], input[type="submit"], div[onclick], span[onclick], li[onclick], .jb_btn, .btnBlue, .submitBtn, .subBtn, .completeBtn');
                for (var i = 0; i < nodes.length; i++) {
                  var el = nodes[i];
                  if (!isVisible(el)) continue;
                  var t = cleanText(el);
                  if (!t || t.length > 16) continue;
                  if (/保存|暂存|草稿|取消|返回|上一题|下一题|关闭/.test(t)) continue;
                  var oc = String(el.getAttribute('onclick') || '').toLowerCase();
                  var cls = String(el.className || '').toLowerCase();
                  var id = String(el.id || '').toLowerCase();
                  var score = -1;
                  if (exactTexts[t]) {
                    score = exactTexts[t];
                  } else if ((oc.indexOf('submit') >= 0 || oc.indexOf('handin') >= 0 || oc.indexOf('commit') >= 0 || id.indexOf('submit') >= 0 || cls.indexOf('submit') >= 0) &&
                             oc.indexOf('save') < 0 &&
                             /交卷|提交/.test(t)) {
                    score = 80;
                  }
                  if (score > bestScore) {
                    bestScore = score;
                    best = { el: el, label: t, doc: d, win: docs[di].win };
                  }
                }
              }
              return best;
            }

            function tryOpenPreviewOrSheet(docs) {
              for (var di = 0; di < docs.length; di++) {
                var w = docs[di].win;
                var d = docs[di].doc;
                var nodes = d.querySelectorAll('a, button, div[onclick], span[onclick], .answerSheetBox a, .answerIcon');
                for (var i = 0; i < nodes.length; i++) {
                  var el = nodes[i];
                  if (!isVisible(el)) continue;
                  var t = cleanText(el);
                  if (t === '整卷预览' || t === '整卷浏览' || t === '答题卡') {
                    clickElementClean(el);
                    return { opened: true, label: t };
                  }
                }
                if (typeof w.toAnswerSheet === 'function') {
                  try {
                    w.toAnswerSheet();
                    return { opened: true, label: 'toAnswerSheet' };
                  } catch (_) {}
                }
              }
              return { opened: false, label: '' };
            }

            function installFocusController() {
              if (window.__neoSubmitFocus && typeof window.__neoSubmitFocus.stop === 'function') {
                window.__neoSubmitFocus.stop();
              }

              var state = {
                stopped: false,
                phase: 'confirm', // 'confirm' -> 'result'
                timer: null,
                observer: null,
                centeredEl: null,
                centeredDoc: null,
                centeredKind: '',
                elevatedAncestors: [],
                resizeHandler: null,
                startTs: Date.now()
              };

              // Compute real visible screen box in layout-viewport (position:fixed) coordinates,
              // so desktop-width Chaoxing pages (1000~1200px) center strictly in the phone's physical middle.
              function getVisualBox(w) {
                var vv = w.visualViewport;
                var layoutW = w.innerWidth || w.document.documentElement.clientWidth || 360;
                var layoutH = w.innerHeight || w.document.documentElement.clientHeight || 640;
                var vw = (vv && vv.width > 50) ? vv.width : layoutW;
                var vh = (vv && vv.height > 50) ? vv.height : layoutH;
                var offL = (vv && typeof vv.offsetLeft === 'number') ? vv.offsetLeft : 0;
                var offT = (vv && typeof vv.offsetTop === 'number') ? vv.offsetTop : 0;
                return {
                  vw: vw,
                  vh: vh,
                  left: offL,
                  top: offT,
                  centerX: offL + vw / 2,
                  centerY: offT + vh / 2,
                  coverW: Math.max(layoutW, vw, w.document.documentElement.scrollWidth || 0) * 3,
                  coverH: Math.max(layoutH, vh, w.document.documentElement.scrollHeight || 0) * 3
                };
              }

              function ensureBackdrop(d, vb) {
                var bd = d.getElementById('__neo_submit_backdrop');
                if (!bd) {
                  bd = d.createElement('div');
                  bd.id = '__neo_submit_backdrop';
                  bd.style.cssText = [
                    'position:fixed !important',
                    'left:' + Math.round(vb.left - vb.vw) + 'px !important',
                    'top:' + Math.round(vb.top - vb.vh) + 'px !important',
                    'width:' + Math.round(Math.max(vb.coverW, vb.vw * 3)) + 'px !important',
                    'height:' + Math.round(Math.max(vb.coverH, vb.vh * 3)) + 'px !important',
                    'background:rgba(15, 23, 42, 0.48) !important',
                    'z-index:2147483630 !important',
                    'pointer-events:none !important',
                    'opacity:0',
                    'transition:opacity 180ms ease-out !important'
                  ].join(';');
                  (d.body || d.documentElement).appendChild(bd);
                  requestAnimationFrame(function() {
                    if (bd) bd.style.opacity = '1';
                  });
                } else {
                  bd.style.setProperty('left', Math.round(vb.left - vb.vw) + 'px', 'important');
                  bd.style.setProperty('top', Math.round(vb.top - vb.vh) + 'px', 'important');
                  bd.style.setProperty('width', Math.round(Math.max(vb.coverW, vb.vw * 3)) + 'px', 'important');
                  bd.style.setProperty('height', Math.round(Math.max(vb.coverH, vb.vh * 3)) + 'px', 'important');
                }
                return bd;
              }

              function removeBackdrop(d) {
                try {
                  var bd = d && d.getElementById('__neo_submit_backdrop');
                  if (bd && bd.parentNode) bd.parentNode.removeChild(bd);
                } catch (_) {}
              }

              function cleanupCentered() {
                try {
                  if (state.centeredDoc) removeBackdrop(state.centeredDoc);
                  if (state.centeredEl && state.centeredEl.dataset) {
                    delete state.centeredEl.dataset.__neoCentered;
                  }
                  for (var i = 0; i < state.elevatedAncestors.length; i++) {
                    var anc = state.elevatedAncestors[i];
                    if (anc && anc.style) {
                      anc.style.removeProperty('z-index');
                      anc.style.removeProperty('background');
                      anc.style.removeProperty('background-color');
                    }
                  }
                } catch (_) {}
                state.elevatedAncestors = [];
                state.centeredEl = null;
                state.centeredDoc = null;
                state.centeredKind = '';
              }

              function applyNativeCentering(el, doc, kind) {
                var w = doc.defaultView || window;
                var vb = getVisualBox(w);
                var prevNaturalW = parseFloat(el.dataset.__neoNatW || '0');
                var prevNaturalH = parseFloat(el.dataset.__neoNatH || '0');
                var rect = el.getBoundingClientRect();
                var natW = prevNaturalW > 60 ? prevNaturalW : Math.max(rect.width, el.offsetWidth || 0);
                var natH = prevNaturalH > 40 ? prevNaturalH : Math.max(rect.height, el.offsetHeight || 0);
                if (natW < 80 || natH < 40) return false;

                el.dataset.__neoNatW = String(natW);
                el.dataset.__neoNatH = String(natH);

                var targetWFrac = kind === 'confirm' ? 0.86 : 0.88;
                var targetHFrac = kind === 'confirm' ? 0.72 : 0.76;
                var scaleW = (vb.vw * targetWFrac) / natW;
                var scaleH = (vb.vh * targetHFrac) / natH;
                // Allow shrinking down to 0.45 for wide desktop cards on narrow phones, and enlarging up to 2.35
                var scale = Math.max(0.45, Math.min(scaleW, scaleH, kind === 'confirm' ? 2.35 : 2.20));

                // Clear Chaoxing's own off-center translucent masks so our uniform full-screen backdrop takes over cleanly
                try {
                  var masks = doc.querySelectorAll('.maskDiv, .mask, .layui-layer-shade, .popMask, .bgMask');
                  for (var m = 0; m < masks.length; m++) {
                    if (masks[m] !== el) {
                      masks[m].style.setProperty('background', 'transparent', 'important');
                      masks[m].style.setProperty('background-color', 'transparent', 'important');
                    }
                  }
                } catch (_) {}

                // CRITICAL: Elevate every ancestor stacking context above our backdrop (2147483630)
                // so the dialog is NEVER covered or greyed out by the backdrop!
                try {
                  var p = el.parentElement;
                  var hops = 0;
                  while (p && p !== doc.body && p !== doc.documentElement && hops < 10) {
                    var ps = w.getComputedStyle(p);
                    if (ps) {
                      if (ps.transform && ps.transform !== 'none') {
                        p.style.setProperty('transform', 'none', 'important');
                      }
                      if (ps.overflow === 'hidden' || ps.overflowY === 'hidden' || ps.overflowX === 'hidden') {
                        p.style.setProperty('overflow', 'visible', 'important');
                      }
                      if (ps.position !== 'static' || (ps.zIndex && ps.zIndex !== 'auto')) {
                        p.style.setProperty('z-index', '2147483640', 'important');
                        if (state.elevatedAncestors.indexOf(p) < 0) state.elevatedAncestors.push(p);
                      }
                      if (ps.backgroundColor && ps.backgroundColor !== 'rgba(0, 0, 0, 0)' && ps.backgroundColor !== 'transparent') {
                        var pr = p.getBoundingClientRect();
                        if (pr.width > natW * 1.15 || pr.height > natH * 1.15) {
                          p.style.setProperty('background', 'transparent', 'important');
                          p.style.setProperty('background-color', 'transparent', 'important');
                          if (state.elevatedAncestors.indexOf(p) < 0) state.elevatedAncestors.push(p);
                        }
                      }
                    }
                    p = p.parentElement;
                    hops++;
                  }
                } catch (_) {}

                ensureBackdrop(doc, vb);

                var firstTime = el.dataset.__neoCentered !== '1';
                el.dataset.__neoCentered = '1';
                el.style.setProperty('position', 'fixed', 'important');
                el.style.setProperty('left', Math.round(vb.centerX) + 'px', 'important');
                el.style.setProperty('top', Math.round(vb.centerY) + 'px', 'important');
                el.style.setProperty('right', 'auto', 'important');
                el.style.setProperty('bottom', 'auto', 'important');
                el.style.setProperty('margin', '0', 'important');
                el.style.setProperty('z-index', '2147483647', 'important');
                el.style.setProperty('transform-origin', 'center center', 'important');
                el.style.setProperty('border-radius', '18px', 'important');
                el.style.setProperty('box-shadow', '0 20px 54px rgba(0, 0, 0, 0.28)', 'important');

                if (firstTime) {
                  el.style.setProperty('transition', 'none', 'important');
                  el.style.setProperty('transform', 'translate(-50%, -50%) scale(' + (scale * 0.92).toFixed(3) + ')', 'important');
                  el.style.setProperty('opacity', '0.72', 'important');
                  void el.offsetWidth;
                  el.style.setProperty('transition', 'transform 190ms cubic-bezier(0.2, 0.85, 0.25, 1), opacity 160ms ease-out', 'important');
                  el.style.setProperty('transform', 'translate(-50%, -50%) scale(' + scale.toFixed(3) + ')', 'important');
                  el.style.setProperty('opacity', '1', 'important');
                } else {
                  el.style.setProperty('transform', 'translate(-50%, -50%) scale(' + scale.toFixed(3) + ')', 'important');
                }

                state.centeredEl = el;
                state.centeredDoc = doc;
                state.centeredKind = kind;

                if (!state.resizeHandler) {
                  state.resizeHandler = function() {
                    if (state.centeredEl && state.centeredDoc && isVisible(state.centeredEl)) {
                      applyNativeCentering(state.centeredEl, state.centeredDoc, state.centeredKind);
                    }
                  };
                  w.addEventListener('resize', state.resizeHandler);
                  if (w.visualViewport) {
                    w.visualViewport.addEventListener('resize', state.resizeHandler);
                    w.visualViewport.addEventListener('scroll', state.resizeHandler);
                  }
                }

                if (kind === 'confirm' && el.dataset.__neoBoundBtns !== '1') {
                  el.dataset.__neoBoundBtns = '1';
                  el.addEventListener('click', function(ev) {
                    var tgt = ev.target;
                    var btn = tgt && tgt.closest ? tgt.closest('a, button, span, div, input') : tgt;
                    var bt = cleanText(btn);
                    if (/^(确定|确认|确认交卷|确定交卷|确认提交|确定提交|提交|继续交卷|交卷)$/.test(bt)) {
                      state.phase = 'result';
                      state.startTs = Date.now();
                      setTimeout(function() {
                        if (state.centeredEl && !isVisible(state.centeredEl)) {
                          cleanupCentered();
                        }
                      }, 220);
                    } else if (/^(取消|关闭|返回|再检查|继续答题|继续作答|×|✕)$/.test(bt) ||
                               (btn && /close|cancel/i.test(String(btn.className || '')))) {
                      setTimeout(function() {
                        cleanupCentered();
                        stop();
                      }, 160);
                    }
                  }, true);
                }

                return true;
              }

              function findConfirmDialog() {
                var docs = collectDocs();
                var confirmCueRe = /确认.*(交卷|提交)|确定.*(交卷|提交)|是否.*(交卷|提交)|提交试卷|提交作业|未作答|还有.*未答|确定要交卷|确定要提交|交卷后/;
                var okBtnRe = /^(确定|确认|确认交卷|确定交卷|确认提交|确定提交|继续交卷|提交|交卷)$/;
                var cancelBtnRe = /^(取消|关闭|再检查|继续答题|继续作答|返回)$/;
                var best = null;
                var bestArea = Infinity;

                for (var di = 0; di < docs.length; di++) {
                  var d = docs[di].doc;
                  var w = docs[di].win;
                  var layoutW = w.innerWidth || d.documentElement.clientWidth || 360;
                  var layoutH = w.innerHeight || d.documentElement.clientHeight || 640;
                  var cands = d.querySelectorAll('.popDiv, .popBox, .confirmBox, .dialog, .modal, .layui-layer, .el-message-box, .van-dialog, .weui-dialog, .mint-msgbox, .workPop, .examPop, .subPop, .alertBox, [role="dialog"], div, section');
                  for (var i = 0; i < cands.length; i++) {
                    var el = cands[i];
                    if (el.id === '__neo_submit_backdrop') continue;
                    if (!isVisible(el)) continue;
                    var r = el.getBoundingClientRect();
                    if (r.width < 150 || r.height < 85) continue;
                    if (r.width > layoutW * 0.96 && r.height > layoutH * 0.85) continue;

                    var st = w.getComputedStyle(el);
                    var pos = st ? st.position : '';
                    var z = st ? (parseInt(st.zIndex, 10) || 0) : 0;
                    var cls = String(el.className || '').toLowerCase();
                    var looksPopup = pos === 'fixed' || pos === 'absolute' || z >= 10 ||
                      /pop|dialog|modal|confirm|alert|layer|box|tip/.test(cls);
                    if (!looksPopup) continue;

                    var txt = cleanText(el);
                    if (!txt || txt.length > 280 || !confirmCueRe.test(txt)) continue;

                    var btns = el.querySelectorAll('a, button, input[type="button"], span, div');
                    var hasOk = false;
                    var hasCancel = false;
                    for (var b = 0; b < btns.length; b++) {
                      if (!isVisible(btns[b])) continue;
                      var bt = cleanText(btns[b]);
                      if (okBtnRe.test(bt)) hasOk = true;
                      if (cancelBtnRe.test(bt)) hasCancel = true;
                    }
                    if (!hasOk) continue;

                    var area = r.width * r.height;
                    var scoreArea = hasCancel ? area : area * 1.4;
                    if (scoreArea < bestArea) {
                      bestArea = scoreArea;
                      best = { el: el, doc: d };
                    }
                  }
                }
                return best;
              }

              function findInPlaceResultCard() {
                var docs = collectDocs();
                var resultCueRe = /待批阅|等待教师批阅|等待老师批阅|等待批阅|交卷成功|提交成功|试卷已提交|已交卷|最终成绩|我的成绩|客观题得分|本次得分|已完成考试|已完成作业/;
                var best = null;
                var bestArea = Infinity;
                for (var di = 0; di < docs.length; di++) {
                  var d = docs[di].doc;
                  var w = docs[di].win;
                  var layoutW = w.innerWidth || d.documentElement.clientWidth || 360;
                  var layoutH = w.innerHeight || d.documentElement.clientHeight || 640;
                  var cands = d.querySelectorAll('.popDiv, .popBox, .resultBox, .scoreBox, .mark_box, .mark_score, .submitSuccess, .dialog, .modal, .layui-layer, .van-dialog, [role="dialog"], div, section');
                  for (var i = 0; i < cands.length; i++) {
                    var el = cands[i];
                    if (el.id === '__neo_submit_backdrop') continue;
                    if (!isVisible(el)) continue;
                    var r = el.getBoundingClientRect();
                    if (r.width < 150 || r.height < 70) continue;
                    if (r.width > layoutW * 0.96 && r.height > layoutH * 0.85) continue;
                    var txt = cleanText(el);
                    if (!txt || txt.length > 260 || !resultCueRe.test(txt)) continue;
                    if (/确定要|是否确认|确认交卷吗|确认提交吗|确认提交\?/.test(txt)) continue;
                    var area = r.width * r.height;
                    if (area < bestArea) {
                      bestArea = area;
                      best = { el: el, doc: d };
                    }
                  }
                }
                return best;
              }

              function tick() {
                if (state.stopped) return;
                var elapsed = Date.now() - state.startTs;
                if (state.phase === 'confirm') {
                  if (elapsed > 9000) {
                    stop();
                    return;
                  }
                  if (state.centeredEl && !isVisible(state.centeredEl)) {
                    cleanupCentered();
                  }
                  var dlg = findConfirmDialog();
                  if (dlg) {
                    applyNativeCentering(dlg.el, dlg.doc, 'confirm');
                    return;
                  }
                  var resNow = findInPlaceResultCard();
                  if (resNow) {
                    state.phase = 'result';
                    applyNativeCentering(resNow.el, resNow.doc, 'result');
                    return;
                  }
                } else if (state.phase === 'result') {
                  if (elapsed > 12000) {
                    stop();
                    return;
                  }
                  if (state.centeredEl && state.centeredKind === 'confirm' && !isVisible(state.centeredEl)) {
                    cleanupCentered();
                  }
                  var resCard = findInPlaceResultCard();
                  if (resCard) {
                    applyNativeCentering(resCard.el, resCard.doc, 'result');
                  }
                }
              }

              function stop() {
                state.stopped = true;
                if (state.timer) {
                  clearInterval(state.timer);
                  state.timer = null;
                }
                if (state.observer) {
                  try { state.observer.disconnect(); } catch (_) {}
                  state.observer = null;
                }
                if (state.resizeHandler) {
                  try {
                    window.removeEventListener('resize', state.resizeHandler);
                    if (window.visualViewport) {
                      window.visualViewport.removeEventListener('resize', state.resizeHandler);
                      window.visualViewport.removeEventListener('scroll', state.resizeHandler);
                    }
                  } catch (_) {}
                  state.resizeHandler = null;
                }
              }

              try {
                state.observer = new MutationObserver(function() { tick(); });
                state.observer.observe(document.documentElement || document.body, {
                  childList: true, subtree: true, attributes: true, attributeFilter: ['style', 'class']
                });
              } catch (_) {}
              state.timer = setInterval(tick, 180);
              setTimeout(tick, 80);

              window.__neoSubmitFocus = { stop: stop, tick: tick };
            }

            var docs = collectDocs();
            docs.forEach(syncEditors);
            installFocusController();

            var btn = findSubmitButton(docs);
            if (btn) {
              clickElementClean(btn.el);
              return JSON.stringify({ ok: true, clicked: true, label: btn.label, openedSheet: false });
            }

            var sheet = tryOpenPreviewOrSheet(docs);
            if (sheet.opened) {
              setTimeout(function() {
                try {
                  var nextDocs = collectDocs();
                  var nextBtn = findSubmitButton(nextDocs);
                  if (nextBtn) clickElementClean(nextBtn.el);
                } catch (_) {}
              }, 550);
              return JSON.stringify({ ok: true, clicked: true, label: sheet.label, openedSheet: true });
            }

            return JSON.stringify({ ok: false, clicked: false, message: '当前页面未找到提交按钮，请下滑或手动点击交卷' });
          } catch (e) {
            return JSON.stringify({ ok: false, clicked: false, message: String(e && e.message ? e.message : e) });
          }
        })();
    """.trimIndent()

    /**
     * Injected after navigation to Chaoxing's post-submit score / "待批阅" page:
     * centers and adaptively scales the result summary card to the exact physical center of
     * `window.visualViewport` (works cleanly on both narrow mobile screens and desktop-width pages).
     */
    fun buildCenterResultPageJs(): String = """
        (function() {
          try {
            function isVisible(el) {
              if (!el || !el.getBoundingClientRect) return false;
              var st = window.getComputedStyle(el);
              if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) < 0.05) {
                return false;
              }
              var r = el.getBoundingClientRect();
              return r.width >= 80 && r.height >= 40;
            }

            function cleanText(el) {
              return String((el && (el.innerText || el.textContent)) || '').replace(/\s+/g, ' ').trim();
            }

            var bodyTxt = cleanText(document.body);
            if (!bodyTxt) return JSON.stringify({ found: false, submitted: false });

            var resultCueRe = /待批阅|等待教师批阅|等待老师批阅|等待批阅|最终成绩|我的成绩|考试成绩|本次得分|客观题得分|提交成功|交卷成功|试卷已提交|已交卷|已完成考试|已完成作业|已提交/;
            var scoreRe = /\b\d{1,3}(?:\.\d{1,2})?\s*分\b/;
            if (!resultCueRe.test(bodyTxt) && !scoreRe.test(bodyTxt)) {
              return JSON.stringify({ found: false, submitted: false });
            }

            function getVisualBox() {
              var vv = window.visualViewport;
              var layoutW = window.innerWidth || document.documentElement.clientWidth || 360;
              var layoutH = window.innerHeight || document.documentElement.clientHeight || 640;
              var vw = (vv && vv.width > 50) ? vv.width : layoutW;
              var vh = (vv && vv.height > 50) ? vv.height : layoutH;
              var offL = (vv && typeof vv.offsetLeft === 'number') ? vv.offsetLeft : 0;
              var offT = (vv && typeof vv.offsetTop === 'number') ? vv.offsetTop : 0;
              return {
                vw: vw,
                vh: vh,
                left: offL,
                top: offT,
                centerX: offL + vw / 2,
                centerY: offT + vh / 2,
                layoutW: layoutW,
                layoutH: layoutH
              };
            }

            var vb = getVisualBox();
            var best = null;
            var bestScore = -1;
            var cands = document.querySelectorAll('.mark_score, .mark_box, .scoreBox, .resultBox, .result_box, .submitSuccess, .popDiv, .popBox, .dialog, .card, .topBox, .headerBox, .examResult, .workResult, .main, .content, section, div');
            for (var i = 0; i < cands.length; i++) {
              var el = cands[i];
              if (el === document.body || el === document.documentElement) continue;
              if (!isVisible(el)) continue;
              var r = el.getBoundingClientRect();
              if (r.width < 120 || r.height < 55) continue;
              if (r.height > Math.max(vb.vh, vb.layoutH) * 0.85) continue;
              var txt = cleanText(el);
              if (!txt || txt.length > 260) continue;
              var hasCue = resultCueRe.test(txt);
              var hasNumScore = scoreRe.test(txt);
              if (!hasCue && !hasNumScore) continue;
              if (/确定要|是否确认|确认交卷吗|确认提交吗|确认提交\?/.test(txt)) continue;

              // Prefer compact cards that hold the full result (title + subtitle/button) without wrapping the entire page
              var area = r.width * r.height;
              var maxArea = Math.max(vb.vw * vb.vh, vb.layoutW * vb.layoutH);
              var s = (hasCue ? 100 : 0) + (hasNumScore ? 60 : 0) - (area / maxArea) * 60;
              if (r.width >= 200 && r.height >= 110) s += 25;
              if (/提交成功|交卷成功/.test(txt) && /批阅|分|查看|返回/.test(txt)) s += 35;
              var elSt = window.getComputedStyle(el);
              if (elSt && (parseFloat(elSt.borderRadius) >= 4 || (elSt.boxShadow && elSt.boxShadow !== 'none'))) {
                s += 25;
              }
              if (txt.length >= 8 && txt.length <= 160) s += 15;
              if (s > bestScore) {
                bestScore = s;
                best = el;
              }
            }

            if (!best) {
              return JSON.stringify({ found: false, submitted: resultCueRe.test(bodyTxt) });
            }

            // If we matched an inner text block, climb up to the enclosing rounded white result card when available
            try {
              var cur = best;
              for (var up = 0; up < 3; up++) {
                var par = cur.parentElement;
                if (!par || par === document.body || par === document.documentElement) break;
                var pr = par.getBoundingClientRect();
                var pt = cleanText(par);
                var pst = window.getComputedStyle(par);
                var parLooksCard = pst && (
                  (pst.backgroundColor && pst.backgroundColor !== 'rgba(0, 0, 0, 0)' && pst.backgroundColor !== 'transparent') ||
                  parseFloat(pst.borderRadius) >= 4 ||
                  (pst.boxShadow && pst.boxShadow !== 'none')
                );
                if (parLooksCard && pr.width >= 220 && pr.width <= Math.max(vb.layoutW, 1080) * 0.92 &&
                    pr.height >= 120 && pr.height <= Math.max(vb.vh, vb.layoutH) * 0.78 &&
                    pt.length <= 260) {
                  cur = par;
                } else {
                  break;
                }
              }
              best = cur;
            } catch (_) {}

            var st = window.getComputedStyle(best);
            var rect = best.getBoundingClientRect();
            var isFloatingOrStandalone = (st.position === 'fixed' || st.position === 'absolute') ||
              ((document.body.scrollHeight || 0) <= Math.max(vb.vh, vb.layoutH) * 1.35) ||
              bodyTxt.length < 320;

            var natW = parseFloat(best.dataset.__neoResNatW || '0') || Math.max(rect.width, best.offsetWidth || 0);
            var natH = parseFloat(best.dataset.__neoResNatH || '0') || Math.max(rect.height, best.offsetHeight || 0);
            best.dataset.__neoResNatW = String(natW);
            best.dataset.__neoResNatH = String(natH);

            function positionResultCard() {
              var box = getVisualBox();
              if (isFloatingOrStandalone) {
                var scale = Math.min((box.vw * 0.88) / natW, (box.vh * 0.72) / natH);
                scale = Math.max(0.42, Math.min(scale, 2.25));

                // Elevate ancestors so nothing covers or clips the centered result card
                var p = best.parentElement;
                var hops = 0;
                while (p && p !== document.body && p !== document.documentElement && hops < 8) {
                  var ps = window.getComputedStyle(p);
                  if (ps) {
                    if (ps.transform && ps.transform !== 'none') p.style.setProperty('transform', 'none', 'important');
                    if (ps.overflow === 'hidden' || ps.overflowX === 'hidden' || ps.overflowY === 'hidden') {
                      p.style.setProperty('overflow', 'visible', 'important');
                    }
                    if (ps.position !== 'static' || (ps.zIndex && ps.zIndex !== 'auto')) {
                      p.style.setProperty('z-index', '2147483640', 'important');
                    }
                  }
                  p = p.parentElement;
                  hops++;
                }

                best.style.setProperty('position', 'fixed', 'important');
                best.style.setProperty('left', Math.round(box.centerX) + 'px', 'important');
                best.style.setProperty('top', Math.round(box.centerY) + 'px', 'important');
                best.style.setProperty('right', 'auto', 'important');
                best.style.setProperty('bottom', 'auto', 'important');
                best.style.setProperty('margin', '0', 'important');
                best.style.setProperty('z-index', '2147483647', 'important');
                best.style.setProperty('transform-origin', 'center center', 'important');
                best.style.setProperty('border-radius', '18px', 'important');
                best.style.setProperty('box-shadow', '0 16px 44px rgba(0, 0, 0, 0.20)', 'important');
                best.style.setProperty('transition', 'transform 200ms cubic-bezier(0.2, 0.85, 0.25, 1)', 'important');
                best.style.setProperty('transform', 'translate(-50%, -50%) scale(' + scale.toFixed(3) + ')', 'important');
              } else {
                // Long review page with score / 待批阅 header: center the header card inside visualViewport via scroll
                var afterRect = best.getBoundingClientRect();
                var targetScrollY = Math.max(0, window.scrollY + afterRect.top - (box.vh - afterRect.height) / 2);
                var targetScrollX = Math.max(0, window.scrollX + afterRect.left - (box.vw - afterRect.width) / 2);
                window.scrollTo({ left: targetScrollX, top: targetScrollY, behavior: 'smooth' });
              }
            }

            positionResultCard();
            if (isFloatingOrStandalone && !window.__neoResultResizeBound) {
              window.__neoResultResizeBound = true;
              window.addEventListener('resize', positionResultCard);
              if (window.visualViewport) {
                window.visualViewport.addEventListener('resize', positionResultCard);
                window.visualViewport.addEventListener('scroll', positionResultCard);
              }
            }

            return JSON.stringify({ found: true, submitted: true, text: cleanText(best).slice(0, 60) });
          } catch (e) {
            return JSON.stringify({ found: false, submitted: false, error: String(e && e.message ? e.message : e) });
          }
        })();
    """.trimIndent()
}
