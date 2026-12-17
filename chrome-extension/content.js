(function () {
  'use strict';

  if (window.__quicknoteMv3Injected) return;
  window.__quicknoteMv3Injected = true;

  var HOST_ID = 'quicknote-mv3-root';
  var HOLD_OPACITY_MS = 500;
  var DOUBLE_TAP_WINDOW_MS = 200;
  var MAX_AUTO_SCROLL_STEPS = 4;

  var state = {
    activated: false,
    badgeVisible: false,
    themeMode: 'light',
    extractionMode: 'auto',
    actionMode: 'ask_ai',
    panelExpanded: false,
    previewVisible: false,
    bubbleTransparent: false,
    isBusy: false,
    lastExtracted: null,
    lastAiResult: null
  };

  var ui = null;
  var optionTargetsMap = {};

  function getTokens(themeMode) {
    if (themeMode === 'dark') {
      return {
        canvas: '#141413',
        well: '#1E1E1C',
        surface: '#252522',
        inkPrimary: '#F5F3EE',
        inkSecondary: '#B8B4AA',
        borderStrong: '#9A958B',
        ruleHairline: '#33322E',
        accent: '#2563EB',
        accentText: '#93C5FD',
        accentTint: '#172554',
        accentOnTint: '#DBEAFE',
        readyTint: '#132A1C',
        readyInk: '#86EFAC',
        errorTint: '#2D1618',
        errorInk: '#FCA5A5'
      };
    }
    return {
      canvas: '#FAF8F5',
      well: '#F2EFE9',
      surface: '#FFFFFF',
      inkPrimary: '#18181B',
      inkSecondary: '#52525B',
      borderStrong: '#78716C',
      ruleHairline: '#D6D1C7',
      accent: '#1D4ED8',
      accentText: '#1D4ED8',
      accentTint: '#EFF6FF',
      accentOnTint: '#1E3A8A',
      readyTint: '#DCFCE7',
      readyInk: '#166534',
      errorTint: '#FEF2F2',
      errorInk: '#991B1B'
    };
  }

  function modeLabel(mode) {
    if (mode === 'pg') return 'PG';
    if (mode === 'essay') return 'Uraian';
    return 'Otomatis';
  }

  function primaryLabel(actionMode) {
    if (actionMode === 'copy') return 'Pindai & Salin';
    if (actionMode === 'auto_answer') return 'Pindai & Isi';
    return 'Pindai & Tanya AI';
  }

  function sendBg(msg) {
    return new Promise(function (resolve) {
      try {
        chrome.runtime.sendMessage(msg, function (res) {
          if (chrome.runtime.lastError) {
            resolve({ ok: false, error: chrome.runtime.lastError.message });
            return;
          }
          resolve(res || { ok: false });
        });
      } catch (err) {
        resolve({ ok: false, error: String(err) });
      }
    });
  }

  function syncFromBackground() {
    sendBg({ type: 'GET_FULL_STATE' }).then(function (res) {
      if (!res || !res.ok || !res.state) return;
      var st = res.state;
      state.activated = Boolean(st.activation && st.activation.activated);
      state.badgeVisible = Boolean(st.badgeVisible);
      state.themeMode = st.themeMode === 'dark' ? 'dark' : 'light';
      state.extractionMode = st.extractionMode || 'auto';
      state.actionMode = st.actionMode || 'ask_ai';
      renderHostVisibility();
      if (ui) {
        applyOverlayStyles();
        refreshPanelControls();
      }
    });
  }

  function renderHostVisibility() {
    var shouldShow = state.activated && state.badgeVisible;
    var existing = document.getElementById(HOST_ID);
    if (!shouldShow) {
      if (existing) existing.remove();
      ui = null;
      state.panelExpanded = false;
      state.bubbleTransparent = false;
      return;
    }
    if (!existing) {
      mountOverlayHost();
    }
  }

  function mountOverlayHost() {
    if (document.getElementById(HOST_ID)) return;
    var host = document.createElement('div');
    host.id = HOST_ID;
    host.style.position = 'fixed';
    host.style.top = '140px';
    host.style.left = '12px';
    host.style.zIndex = '2147483647';
    host.style.pointerEvents = 'auto';
    host.style.userSelect = 'none';

    var shadow = host.attachShadow({ mode: 'open' });
    var styleEl = document.createElement('style');
    var wrapper = document.createElement('div');
    wrapper.className = 'qn-wrap';

    var bubble = document.createElement('button');
    bubble.type = 'button';
    bubble.className = 'qn-bubble';
    bubble.setAttribute('aria-label', 'Buka panel QuickNote');
    bubble.textContent = 'QN';

    var panel = document.createElement('section');
    panel.className = 'qn-panel';
    panel.hidden = true;

    var topRow = document.createElement('div');
    topRow.className = 'qn-top-row';
    var titleEl = document.createElement('span');
    titleEl.className = 'qn-title';
    titleEl.textContent = 'QuickNote';

    var modeChip = document.createElement('button');
    modeChip.type = 'button';
    modeChip.className = 'qn-chip';
    modeChip.setAttribute('aria-label', 'Ubah mode deteksi soal');
    modeChip.textContent = modeLabel(state.extractionMode);

    var hideBtn = document.createElement('button');
    hideBtn.type = 'button';
    hideBtn.className = 'qn-hide-btn';
    hideBtn.textContent = 'Sembunyi';

    var closeBtn = document.createElement('button');
    closeBtn.type = 'button';
    closeBtn.className = 'qn-close-btn';
    closeBtn.setAttribute('aria-label', 'Lipat panel');
    closeBtn.textContent = '×';

    topRow.appendChild(titleEl);
    topRow.appendChild(modeChip);
    topRow.appendChild(hideBtn);
    topRow.appendChild(closeBtn);
    panel.appendChild(topRow);

    var modeRow = document.createElement('div');
    modeRow.className = 'qn-seg-row';
    function makePill(label, value) {
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'qn-seg-btn';
      btn.dataset.mode = value;
      btn.textContent = label;
      btn.addEventListener('click', function () {
        state.actionMode = value;
        sendBg({ type: 'SAVE_AI_CONFIG', config: { actionMode: value } });
        refreshPanelControls();
      });
      return btn;
    }
    var pillCopy = makePill('Salin', 'copy');
    var pillAsk = makePill('Tanya AI', 'ask_ai');
    var pillAuto = makePill('Isi', 'auto_answer');
    modeRow.appendChild(pillCopy);
    modeRow.appendChild(pillAsk);
    modeRow.appendChild(pillAuto);
    panel.appendChild(modeRow);

    var statusEl = document.createElement('p');
    statusEl.className = 'qn-status';
    statusEl.textContent = 'Siap membaca halaman aktif';
    panel.appendChild(statusEl);

    var actionRow = document.createElement('div');
    actionRow.className = 'qn-action-row';
    var primaryBtn = document.createElement('button');
    primaryBtn.type = 'button';
    primaryBtn.className = 'qn-primary-btn';
    primaryBtn.textContent = primaryLabel(state.actionMode);

    var appendBtn = document.createElement('button');
    appendBtn.type = 'button';
    appendBtn.className = 'qn-sec-btn';
    appendBtn.textContent = '+ Gabung';
    appendBtn.disabled = true;

    var previewBtn = document.createElement('button');
    previewBtn.type = 'button';
    previewBtn.className = 'qn-sec-btn';
    previewBtn.textContent = 'Teks';

    actionRow.appendChild(primaryBtn);
    actionRow.appendChild(appendBtn);
    actionRow.appendChild(previewBtn);
    panel.appendChild(actionRow);

    var aiBox = document.createElement('div');
    aiBox.className = 'qn-ai-box';
    aiBox.hidden = true;
    var aiHead = document.createElement('div');
    aiHead.className = 'qn-ai-head';
    var aiTitle = document.createElement('strong');
    aiTitle.className = 'qn-ai-title';
    var aiApplyBtn = document.createElement('button');
    aiApplyBtn.type = 'button';
    aiApplyBtn.className = 'qn-ai-apply';
    aiApplyBtn.hidden = true;
    aiHead.appendChild(aiTitle);
    aiHead.appendChild(aiApplyBtn);
    var aiReason = document.createElement('p');
    aiReason.className = 'qn-ai-reason';
    aiBox.appendChild(aiHead);
    aiBox.appendChild(aiReason);
    panel.appendChild(aiBox);

    var previewBox = document.createElement('div');
    previewBox.className = 'qn-preview-box';
    previewBox.hidden = true;
    var previewBadge = document.createElement('span');
    previewBadge.className = 'qn-preview-badge';
    previewBadge.textContent = 'Belum ada tangkapan';
    var previewBody = document.createElement('pre');
    previewBody.className = 'qn-preview-body';
    previewBody.textContent = 'Ketuk tombol utama untuk membaca isi halaman.';
    var quickCopyRow = document.createElement('div');
    quickCopyRow.className = 'qn-copy-row';
    var copyPgBtn = document.createElement('button');
    copyPgBtn.type = 'button';
    copyPgBtn.className = 'qn-sec-btn';
    copyPgBtn.textContent = 'Salin PG';
    copyPgBtn.hidden = true;
    var copyEssayBtn = document.createElement('button');
    copyEssayBtn.type = 'button';
    copyEssayBtn.className = 'qn-sec-btn';
    copyEssayBtn.textContent = 'Salin Soal';
    copyEssayBtn.hidden = true;
    quickCopyRow.appendChild(copyPgBtn);
    quickCopyRow.appendChild(copyEssayBtn);
    previewBox.appendChild(previewBadge);
    previewBox.appendChild(previewBody);
    previewBox.appendChild(quickCopyRow);
    panel.appendChild(previewBox);

    wrapper.appendChild(bubble);
    wrapper.appendChild(panel);
    shadow.appendChild(styleEl);
    shadow.appendChild(wrapper);

    (document.body || document.documentElement).appendChild(host);

    ui = {
      host: host,
      styleEl: styleEl,
      bubble: bubble,
      panel: panel,
      modeChip: modeChip,
      pillCopy: pillCopy,
      pillAsk: pillAsk,
      pillAuto: pillAuto,
      statusEl: statusEl,
      primaryBtn: primaryBtn,
      appendBtn: appendBtn,
      previewBtn: previewBtn,
      aiBox: aiBox,
      aiTitle: aiTitle,
      aiReason: aiReason,
      aiApplyBtn: aiApplyBtn,
      previewBox: previewBox,
      previewBadge: previewBadge,
      previewBody: previewBody,
      copyPgBtn: copyPgBtn,
      copyEssayBtn: copyEssayBtn
    };

    wireOverlayEvents();
    applyOverlayStyles();
    refreshPanelControls();
  }

  function applyOverlayStyles() {
    if (!ui) return;
    var t = getTokens(state.themeMode);
    ui.styleEl.textContent = [
      ':host { all: initial; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; }',
      '.qn-wrap { display: flex; flex-direction: column; align-items: flex-start; gap: 6px; }',
      '.qn-bubble { width: 48px; height: 48px; border-radius: 10px; border: 2px solid ' + t.canvas + '; background: ' + t.accent + '; color: #FFFFFF; font-family: Georgia, serif; font-weight: 700; font-size: 14px; cursor: pointer; display: grid; place-items: center; box-shadow: 0 4px 12px rgba(0,0,0,0.22); touch-action: none; padding: 0; }',
      '.qn-bubble:focus-visible { outline: 2px solid ' + t.accentText + '; outline-offset: 2px; }',
      '.qn-panel { width: 308px; max-width: calc(100vw - 24px); background: ' + t.canvas + '; color: ' + t.inkPrimary + '; border: 1px solid ' + t.borderStrong + '; border-radius: 12px; padding: 12px 14px 14px; box-shadow: 0 8px 20px rgba(0,0,0,0.22); box-sizing: border-box; }',
      '.qn-top-row { display: flex; align-items: center; gap: 6px; }',
      '.qn-title { flex: 1; font-family: Georgia, serif; font-weight: 700; font-size: 15px; color: ' + t.inkPrimary + '; }',
      '.qn-chip, .qn-hide-btn, .qn-close-btn, .qn-seg-btn, .qn-primary-btn, .qn-sec-btn, .qn-ai-apply { font-family: inherit; cursor: pointer; border-radius: 6px; font-weight: 600; min-height: 38px; padding: 6px 10px; border: 1px solid ' + t.borderStrong + '; background: ' + t.well + '; color: ' + t.inkPrimary + '; font-size: 11.5px; }',
      '.qn-hide-btn { background: ' + t.errorTint + '; color: ' + t.errorInk + '; border-color: ' + t.errorInk + '; }',
      '.qn-close-btn { min-width: 38px; background: transparent; border-color: transparent; font-size: 17px; }',
      '.qn-seg-row { display: flex; gap: 4px; padding: 3px; background: ' + t.well + '; border: 1px solid ' + t.borderStrong + '; border-radius: 8px; margin-top: 10px; }',
      '.qn-seg-btn { flex: 1; border: 1px solid transparent; background: transparent; color: ' + t.inkSecondary + '; min-height: 36px; padding: 4px 6px; }',
      '.qn-seg-btn[data-selected="true"] { background: ' + t.surface + '; color: ' + t.inkPrimary + '; border-color: ' + t.borderStrong + '; }',
      '.qn-status { margin: 8px 0; font-size: 12px; color: ' + t.inkSecondary + '; line-height: 1.35; }',
      '.qn-status[data-error="true"] { color: ' + t.errorInk + '; }',
      '.qn-action-row { display: flex; gap: 6px; align-items: center; }',
      '.qn-primary-btn { flex: 1; background: ' + t.accent + '; border-color: ' + t.accent + '; color: #FFFFFF; border-radius: 8px; font-size: 12px; }',
      '.qn-sec-btn { background: ' + t.surface + '; border-radius: 8px; }',
      '.qn-sec-btn:disabled { opacity: 0.48; cursor: not-allowed; }',
      '.qn-ai-box { margin-top: 8px; padding: 9px 10px; border-radius: 8px; background: ' + t.accentTint + '; border: 1px solid ' + t.accentText + '; color: ' + t.accentOnTint + '; }',
      '.qn-ai-box[data-error="true"] { background: ' + t.errorTint + '; border-color: ' + t.errorInk + '; color: ' + t.errorInk + '; }',
      '.qn-ai-head { display: flex; align-items: center; gap: 8px; }',
      '.qn-ai-title { flex: 1; font-size: 12.5px; }',
      '.qn-ai-apply { background: ' + t.accent + '; border-color: ' + t.accent + '; color: #FFFFFF; }',
      '.qn-ai-reason { margin: 4px 0 0; font-size: 11.5px; line-height: 1.35; white-space: pre-wrap; max-height: 110px; overflow-y: auto; }',
      '.qn-preview-box { margin-top: 8px; padding: 9px 10px; border-radius: 8px; background: ' + t.surface + '; border: 1px solid ' + t.borderStrong + '; }',
      '.qn-preview-badge { display: inline-block; padding: 3px 8px; border-radius: 6px; font-size: 11px; font-weight: 700; background: ' + t.accentTint + '; color: ' + t.accentOnTint + '; }',
      '.qn-preview-body { margin: 6px 0; font-family: inherit; font-size: 12px; line-height: 1.35; white-space: pre-wrap; max-height: 126px; overflow-y: auto; color: ' + t.inkPrimary + '; }',
      '.qn-copy-row { display: flex; justify-content: flex-end; gap: 6px; }'
    ].join('\n');
    ui.bubble.style.opacity = state.bubbleTransparent ? '0' : '1';
  }

  function refreshPanelControls() {
    if (!ui) return;
    ui.panel.hidden = !state.panelExpanded;
    ui.previewBox.hidden = !state.previewVisible;
    ui.modeChip.textContent = modeLabel(state.extractionMode);
    ui.primaryBtn.textContent = primaryLabel(state.actionMode);
    ui.appendBtn.disabled = !state.lastExtracted;
    ui.pillCopy.dataset.selected = String(state.actionMode === 'copy');
    ui.pillAsk.dataset.selected = String(state.actionMode === 'ask_ai');
    ui.pillAuto.dataset.selected = String(state.actionMode === 'auto_answer');
  }

  function setStatus(text, isError) {
    if (!ui) return;
    ui.statusEl.textContent = text;
    ui.statusEl.dataset.error = String(Boolean(isError));
  }

  function togglePanel(expand) {
    state.panelExpanded = Boolean(expand);
    if (ui) {
      ui.panel.hidden = !state.panelExpanded;
    }
  }

  function wireOverlayEvents() {
    ui.modeChip.addEventListener('click', function () {
      state.extractionMode = state.extractionMode === 'auto'
        ? 'pg'
        : (state.extractionMode === 'pg' ? 'essay' : 'auto');
      sendBg({ type: 'SET_EXTRACTION_MODE', mode: state.extractionMode });
      refreshPanelControls();
      if (state.lastExtracted) {
        var reformatted = QuickNoteParser.buildFromParts(
          state.lastExtracted.question,
          state.lastExtracted.optionsMap,
          state.lastExtracted.rawText,
          state.extractionMode
        );
        state.lastExtracted = reformatted;
        ui.previewBody.textContent = reformatted.formattedText;
      }
    });

    ui.hideBtn.addEventListener('click', function () {
      sendBg({ type: 'SET_BADGE_VISIBLE', visible: false });
      state.badgeVisible = false;
      renderHostVisibility();
    });

    ui.closeBtn.addEventListener('click', function () {
      togglePanel(false);
    });

    ui.previewBtn.addEventListener('click', function () {
      state.previewVisible = !state.previewVisible;
      refreshPanelControls();
    });

    ui.primaryBtn.addEventListener('click', function () {
      runCapturePipeline(false, null, false);
    });

    ui.appendBtn.addEventListener('click', function () {
      runCapturePipeline(true, null, false);
    });

    ui.copyPgBtn.addEventListener('click', function () {
      if (!state.lastExtracted) return;
      var text = QuickNoteParser.formatOutput(
        state.lastExtracted.question,
        state.lastExtracted.options.join('\n'),
        true
      );
      writeClipboardSafe(text);
      setStatus('Pertanyaan & pilihan disalin', false);
    });

    ui.copyEssayBtn.addEventListener('click', function () {
      if (!state.lastExtracted || !state.lastExtracted.question) return;
      writeClipboardSafe(state.lastExtracted.question);
      setStatus('Pertanyaan saja disalin', false);
    });

    // Pointer state machine for 500ms opacity hold, 200ms single-tap open/close, 200ms silent double-tap, and drag.
    var startLeft = 0;
    var startTop = 0;
    var startX = 0;
    var startY = 0;
    var pointerActive = false;
    var isDragging = false;
    var holdTriggered = false;
    var tapWaitActive = false;
    var isSecondTapDown = false;
    var holdTimer = null;
    var singleTapTimer = null;

    ui.bubble.addEventListener('pointerdown', function (e) {
      if (e.button !== 0) return;
      pointerActive = true;
      var rect = ui.host.getBoundingClientRect();
      startLeft = rect.left;
      startTop = rect.top;
      startX = e.clientX;
      startY = e.clientY;
      isDragging = false;
      holdTriggered = false;

      if (holdTimer) {
        clearTimeout(holdTimer);
        holdTimer = null;
      }

      if (tapWaitActive) {
        tapWaitActive = false;
        if (singleTapTimer) {
          clearTimeout(singleTapTimer);
          singleTapTimer = null;
        }
        isSecondTapDown = true;
      } else {
        isSecondTapDown = false;
        holdTimer = setTimeout(function () {
          holdTimer = null;
          if (pointerActive && !isDragging) {
            holdTriggered = true;
            tapWaitActive = false;
            if (singleTapTimer) {
              clearTimeout(singleTapTimer);
              singleTapTimer = null;
            }
            state.bubbleTransparent = !state.bubbleTransparent;
            ui.bubble.style.opacity = state.bubbleTransparent ? '0' : '1';
          }
        }, HOLD_OPACITY_MS);
      }

      try { ui.bubble.setPointerCapture(e.pointerId); } catch (_err) {}
    });

    ui.bubble.addEventListener('pointermove', function (e) {
      if (!pointerActive) return;
      var dx = e.clientX - startX;
      var dy = e.clientY - startY;
      if (Math.abs(dx) > 8 || Math.abs(dy) > 8) {
        isDragging = true;
        if (holdTimer) {
          clearTimeout(holdTimer);
          holdTimer = null;
        }
      }
      if (!holdTriggered && isDragging) {
        var nextLeft = Math.max(0, Math.min(window.innerWidth - 52, startLeft + dx));
        var nextTop = Math.max(8, Math.min(window.innerHeight - 52, startTop + dy));
        ui.host.style.left = Math.round(nextLeft) + 'px';
        ui.host.style.top = Math.round(nextTop) + 'px';
      }
    });

    function resetPointerCancel() {
      pointerActive = false;
      if (holdTimer) {
        clearTimeout(holdTimer);
        holdTimer = null;
      }
      if (singleTapTimer) {
        clearTimeout(singleTapTimer);
        singleTapTimer = null;
      }
      tapWaitActive = false;
      isSecondTapDown = false;
      holdTriggered = false;
    }

    ui.bubble.addEventListener('pointerup', function () {
      if (!pointerActive) return;
      pointerActive = false;
      if (holdTimer) {
        clearTimeout(holdTimer);
        holdTimer = null;
      }

      if (holdTriggered) {
        holdTriggered = false;
        return;
      }

      if (isDragging) {
        isSecondTapDown = false;
        if (!state.panelExpanded) {
          var rect = ui.host.getBoundingClientRect();
          var centerX = rect.left + rect.width / 2;
          var snapped = centerX < window.innerWidth / 2
            ? 12
            : Math.max(12, window.innerWidth - 60);
          ui.host.style.left = snapped + 'px';
        }
        return;
      }

      if (isSecondTapDown) {
        isSecondTapDown = false;
        if (state.panelExpanded) {
          togglePanel(false);
        }
        runCapturePipeline(false, 'auto_answer', true);
        return;
      }

      tapWaitActive = true;
      singleTapTimer = setTimeout(function () {
        tapWaitActive = false;
        singleTapTimer = null;
        togglePanel(!state.panelExpanded);
      }, DOUBLE_TAP_WINDOW_MS);
    });

    ui.bubble.addEventListener('pointercancel', resetPointerCancel);
  }

  function writeClipboardSafe(text) {
    if (!text) return;
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).catch(function () {});
    }
  }

  function isElementVisible(el) {
    if (!el) return false;
    if (el.closest && el.closest('#' + HOST_ID)) return false;
    var style = window.getComputedStyle(el);
    if (style.display === 'none' || style.visibility === 'hidden' || Number(style.opacity) === 0) {
      return false;
    }
    var rect = el.getBoundingClientRect();
    return rect.width > 4 && rect.height > 4;
  }

  function isFlutterWebApp() {
    return Boolean(document.querySelector('flutter-view, flt-glass-pane, flt-scene-host'));
  }

  function detectVisualMediaInViewport() {
    if (isFlutterWebApp()) return true;
    var imgs = document.querySelectorAll('img, canvas, svg, .katex, .MathJax');
    for (var i = 0; i < imgs.length; i++) {
      var el = imgs[i];
      if (!isElementVisible(el)) continue;
      var rect = el.getBoundingClientRect();
      if (rect.top < window.innerHeight && rect.bottom > 0 && rect.width >= 56 && rect.height >= 44) {
        return true;
      }
    }
    return false;
  }

  function findScrollableContainer() {
    var all = document.querySelectorAll('main, article, section, div');
    var best = null;
    var bestArea = 0;
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      if (el.closest('#' + HOST_ID)) continue;
      var style = window.getComputedStyle(el);
      var ovY = style.overflowY;
      if ((ovY === 'auto' || ovY === 'scroll') && el.scrollHeight > el.clientHeight + 40) {
        var rect = el.getBoundingClientRect();
        var area = rect.width * rect.height;
        if (area > bestArea && rect.height > 220) {
          bestArea = area;
          best = el;
        }
      }
    }
    return best;
  }

  function extractDomQuestion(requestedMode) {
    optionTargetsMap = {};
    var letters = ['A', 'B', 'C', 'D', 'E'];
    var foundMap = {};

    // Strategy 1: Standard radio/checkbox groups (Google Forms, Moodle, web quizzes)
    var radios = document.querySelectorAll('[role="radio"], input[type="radio"]');
    var radioCount = 0;
    for (var i = 0; i < radios.length && radioCount < 5; i++) {
      var r = radios[i];
      if (!isElementVisible(r)) continue;
      var labelHost = r.closest('label, [role="listitem"], .docssharedWizToggleLabeledContainer, div');
      var rawOptText = '';
      if (r.tagName === 'INPUT') {
        var id = r.id;
        var explicitLabel = id ? document.querySelector('label[for="' + CSS.escape(id) + '"]') : null;
        rawOptText = (explicitLabel ? explicitLabel.innerText : (r.closest('label') ? r.closest('label').innerText : (r.parentElement ? r.parentElement.innerText : ''))) || '';
      } else {
        rawOptText = r.getAttribute('aria-label') || (labelHost ? labelHost.innerText : r.innerText) || '';
      }
      var cleanOpt = rawOptText.trim().replace(/\s+/g, ' ');
      if (!cleanOpt) continue;

      var explicitPrefix = /^([A-E])[\.\)\:\-\s]+(.+)$/.exec(cleanOpt);
      var letter = explicitPrefix ? explicitPrefix[1] : letters[radioCount];
      var body = explicitPrefix ? explicitPrefix[2].trim() : cleanOpt;
      if (!foundMap[letter]) {
        foundMap[letter] = body;
        optionTargetsMap[letter] = r;
        radioCount++;
      }
    }

    // Strategy 2: Lettered choice cards (A., B., C., D., E.) common in Flutter/React/Next quizzes
    if (radioCount < 2) {
      var candidates = document.querySelectorAll('button, [role="button"], li, label, div');
      for (var j = 0; j < candidates.length; j++) {
        var node = candidates[j];
        if (!isElementVisible(node)) continue;
        if (node.children.length > 5) continue;
        var txt = (node.innerText || '').trim().replace(/\s+/g, ' ');
        if (!txt || txt.length > 420) continue;
        var m = /^([A-E])[\.\)\:\n]\s*(.+)$/.exec(txt);
        if (m && !foundMap[m[1]]) {
          foundMap[m[1]] = m[2].trim();
          optionTargetsMap[m[1]] = node;
        }
      }
    }

    var clonedBody = document.body ? document.body.cloneNode(true) : null;
    if (clonedBody) {
      var own = clonedBody.querySelector('#' + HOST_ID);
      if (own) own.remove();
      var scripts = clonedBody.querySelectorAll('script, style, noscript, nav, header, footer');
      for (var s = 0; s < scripts.length; s++) {
        scripts[s].remove();
      }
    }
    var rawPageText = clonedBody ? (clonedBody.innerText || document.body.innerText || '') : '';
    var textParsed = QuickNoteParser.parse(rawPageText, requestedMode);

    var mergedOptionsMap = Object.assign({}, textParsed.optionsMap, foundMap);
    if (Object.keys(mergedOptionsMap).length >= 2) {
      var qOnly = textParsed.question;
      return QuickNoteParser.buildFromParts(qOnly, mergedOptionsMap, rawPageText, requestedMode);
    }
    return textParsed;
  }

  function clickDomOption(letter, optionBody) {
    var target = optionTargetsMap[letter];
    if (!target || !document.contains(target)) {
      extractDomQuestion('pg');
      target = optionTargetsMap[letter];
    }
    if (!target && optionBody) {
      var snippet = optionBody.slice(0, 28).toLowerCase();
      var all = document.querySelectorAll('[role="radio"], input[type="radio"], button, label, div');
      for (var i = 0; i < all.length; i++) {
        var el = all[i];
        if (!isElementVisible(el)) continue;
        var txt = (el.innerText || '').trim().toLowerCase();
        if (txt && txt.indexOf(snippet) !== -1) {
          target = el;
          break;
        }
      }
    }
    if (!target) return false;

    try {
      target.scrollIntoView({ behavior: 'instant', block: 'center' });
      var clickEl = target;
      if (target.tagName === 'INPUT' && target.closest('label')) {
        clickEl = target.closest('label');
      }
      ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function (evName) {
        clickEl.dispatchEvent(new MouseEvent(evName, { bubbles: true, cancelable: true, view: window }));
      });
      clickEl.click();
      if (target.tagName === 'INPUT') {
        target.checked = true;
        target.dispatchEvent(new Event('change', { bubbles: true }));
      }
      return true;
    } catch (_err) {
      return false;
    }
  }

  function fillWebEssayField(answerText) {
    var fields = document.querySelectorAll('textarea, input[type="text"], input:not([type]), [contenteditable="true"]');
    var chosen = null;
    for (var i = 0; i < fields.length; i++) {
      var f = fields[i];
      if (!isElementVisible(f)) continue;
      if (f.disabled || f.readOnly) continue;
      var rect = f.getBoundingClientRect();
      if (rect.width < 120 || rect.top < 40) continue;
      var typeAttr = (f.getAttribute('type') || '').toLowerCase();
      if (typeAttr === 'search' || typeAttr === 'email' || typeAttr === 'password') continue;
      chosen = f;
      if (!(f.value || '').trim()) break;
    }
    if (!chosen) return false;

    try {
      chosen.scrollIntoView({ behavior: 'instant', block: 'center' });
      chosen.focus();
      if (chosen.isContentEditable) {
        chosen.textContent = answerText;
        chosen.dispatchEvent(new InputEvent('input', { bubbles: true, data: answerText }));
        chosen.dispatchEvent(new Event('change', { bubbles: true }));
      } else {
        var proto = chosen.tagName === 'TEXTAREA'
          ? HTMLTextAreaElement.prototype
          : HTMLInputElement.prototype;
        var descriptor = Object.getOwnPropertyDescriptor(proto, 'value');
        if (descriptor && descriptor.set) {
          descriptor.set.call(chosen, answerText);
        } else {
          chosen.value = answerText;
        }
        chosen.dispatchEvent(new InputEvent('input', { bubbles: true, data: answerText }));
        chosen.dispatchEvent(new Event('change', { bubbles: true }));
      }
      return true;
    } catch (_err) {
      return false;
    }
  }

  async function captureTabClean() {
    if (!ui) return null;
    ui.host.style.visibility = 'hidden';
    await new Promise(function (r) { setTimeout(r, 70); });
    var cap = await sendBg({ type: 'CAPTURE_TAB_FRAME' });
    ui.host.style.visibility = 'visible';
    return cap && cap.ok ? cap.dataUrl : null;
  }

  async function runCapturePipeline(manualAppend, forcedActionMode, silentMode) {
    if (state.isBusy) return;
    if (manualAppend && !state.lastExtracted) {
      manualAppend = false;
    }
    state.isBusy = true;

    var effectiveActionMode = forcedActionMode || state.actionMode;
    var reqMode = state.extractionMode;
    var accumulated = manualAppend ? state.lastExtracted : null;
    var frameDataUrls = [];
    var hasDiagram = false;
    var scrollContainer = findScrollableContainer();

    try {
      setStatus('Memindai halaman soal...', false);
      for (var step = 0; step <= MAX_AUTO_SCROLL_STEPS; step++) {
        var domExt = extractDomQuestion(reqMode);
        if (detectVisualMediaInViewport()) {
          hasDiagram = true;
        }
        if (effectiveActionMode !== 'copy' && frameDataUrls.length < 3) {
          var shot = await captureTabClean();
          if (shot) frameDataUrls.push(shot);
        }

        accumulated = accumulated
          ? QuickNoteParser.merge(accumulated, domExt, reqMode)
          : domExt;

        var optCount = accumulated && accumulated.options ? accumulated.options.length : 0;
        var hasEssayInput = Boolean(document.querySelector('textarea, [contenteditable="true"]'));
        var complete = (optCount >= 5) || (optCount === 0 && hasEssayInput && accumulated.question.length > 15);
        if (manualAppend || complete || step >= MAX_AUTO_SCROLL_STEPS || isFlutterWebApp()) {
          break;
        }

        var prevScroll = scrollContainer ? scrollContainer.scrollTop : window.scrollY;
        if (scrollContainer) {
          scrollContainer.scrollBy(0, Math.round(scrollContainer.clientHeight * 0.65));
        } else {
          window.scrollBy(0, Math.round(window.innerHeight * 0.65));
        }
        await new Promise(function (r) { setTimeout(r, 340); });
        var nextScroll = scrollContainer ? scrollContainer.scrollTop : window.scrollY;
        if (Math.abs(nextScroll - prevScroll) < 12) {
          break;
        }
      }

      if (!accumulated || (!accumulated.formattedText && !hasDiagram)) {
        setStatus('Teks soal tidak ditemukan di layar', true);
        return;
      }

      state.lastExtracted = accumulated;
      refreshPanelControls();

      if (!silentMode && accumulated.formattedText) {
        writeClipboardSafe(accumulated.formattedText);
      }

      if (effectiveActionMode === 'copy') {
        var msgCopy = accumulated.options.length >= 2
          ? 'PG disalin (' + accumulated.options.length + ' opsi)'
          : 'Pertanyaan disalin';
        setStatus(msgCopy, false);
        ui.previewBadge.textContent = accumulated.detectedType + ' · Disalin';
        ui.previewBody.textContent = accumulated.formattedText;
        ui.copyPgBtn.hidden = accumulated.options.length === 0;
        ui.copyEssayBtn.hidden = !accumulated.question;
        state.previewVisible = true;
        refreshPanelControls();

        await sendBg({
          type: 'SAVE_CAPTURE_RECORD',
          record: {
            id: String(Date.now()),
            timestamp: Date.now(),
            requestedMode: reqMode,
            detectedType: accumulated.detectedType,
            question: accumulated.question,
            options: accumulated.options,
            formattedText: accumulated.formattedText,
            rawText: accumulated.rawText,
            flagSecureBlocked: false,
            copied: true,
            aiAnswer: '',
            aiReasoning: '',
            cachedTokens: 0,
            promptTokens: 0,
            autoActionStatus: 'Disalin'
          }
        });
        return;
      }

      setStatus('Meminta jawaban model...', false);
      var solveRes = await sendBg({
        type: 'SOLVE_QUESTION',
        extracted: accumulated,
        requestedMode: reqMode,
        hasVisualDiagram: hasDiagram,
        frameDataUrls: frameDataUrls
      });

      if (!solveRes || !solveRes.ok || !solveRes.result || !solveRes.result.success) {
        var errMsg = (solveRes && solveRes.result && solveRes.result.errorMessage) ||
          (solveRes && solveRes.error) || 'Permintaan model gagal';
        setStatus('Gagal: ' + errMsg, true);
        if (!silentMode) {
          ui.aiBox.hidden = false;
          ui.aiBox.dataset.error = 'true';
          ui.aiTitle.textContent = 'Gagal Meminta Jawaban';
          ui.aiReason.textContent = errMsg;
          ui.aiApplyBtn.hidden = true;
        }
        return;
      }

      var ai = solveRes.result;
      state.lastAiResult = ai;
      var isPg = ai.questionType === 'pg' && Boolean(ai.answerOption);
      var summaryTitle = isPg ? ('Jawaban: Opsi ' + ai.answerOption) : 'Jawaban Uraian Siap';

      ui.aiBox.hidden = false;
      ui.aiBox.dataset.error = 'false';
      ui.aiTitle.textContent = summaryTitle + (ai.usedVision ? ' · Gambar' : '');
      ui.aiReason.textContent = isPg ? (ai.explanation || 'Opsi ' + ai.answerOption) : ai.essayAnswer;
      ui.aiApplyBtn.hidden = false;
      ui.aiApplyBtn.textContent = isPg ? ('Pilih ' + ai.answerOption) : 'Isi Kolom';
      ui.aiApplyBtn.onclick = function () {
        applyAnswerToPage(ai, accumulated, false);
      };

      ui.previewBadge.textContent = accumulated.detectedType + (ai.usedVision ? ' · Gambar' : '');
      ui.previewBody.textContent = accumulated.formattedText || '[Isi soal diproses dari tangkapan layar]';
      ui.copyPgBtn.hidden = accumulated.options.length === 0;
      ui.copyEssayBtn.hidden = !accumulated.question;

      var actionStatus = 'Tanya AI selesai';
      if (effectiveActionMode === 'auto_answer') {
        actionStatus = applyAnswerToPage(ai, accumulated, silentMode);
      } else {
        if (!isPg && ai.essayAnswer && !silentMode) {
          writeClipboardSafe(ai.essayAnswer);
        }
        setStatus(summaryTitle, false);
      }

      await sendBg({
        type: 'SAVE_CAPTURE_RECORD',
        record: {
          id: String(Date.now()),
          timestamp: Date.now(),
          requestedMode: reqMode,
          detectedType: isPg ? 'Pilihan Ganda' : 'Essay',
          question: accumulated.question,
          options: accumulated.options,
          formattedText: accumulated.formattedText,
          rawText: accumulated.rawText,
          flagSecureBlocked: false,
          copied: !silentMode,
          aiAnswer: isPg ? (ai.answerOption + ': ' + ai.explanation) : ai.essayAnswer,
          aiReasoning: ai.reasoning || '',
          cachedTokens: Number(ai.cachedTokens || 0),
          promptTokens: Number(ai.promptTokens || 0),
          autoActionStatus: actionStatus
        }
      });
    } finally {
      state.isBusy = false;
    }
  }

  function applyAnswerToPage(ai, extracted, silentMode) {
    var isPg = ai.questionType === 'pg' && Boolean(ai.answerOption);
    if (isPg) {
      var optBody = extracted && extracted.optionsMap ? extracted.optionsMap[ai.answerOption] : '';
      var okPg = clickDomOption(ai.answerOption, optBody);
      var msgPg = okPg
        ? ('Opsi ' + ai.answerOption + ' dipilih otomatis')
        : ('Jawaban: ' + ai.answerOption + ' (pilih manual)');
      setStatus(msgPg, !okPg);
      return msgPg;
    }
    var okEssay = fillWebEssayField(ai.essayAnswer || '');
    if (!okEssay && !silentMode && ai.essayAnswer) {
      writeClipboardSafe(ai.essayAnswer);
    }
    var msgEssay = okEssay
      ? 'Jawaban Essay otomatis diisi!'
      : 'Kolom uraian tidak ditemukan';
    setStatus(msgEssay, !okEssay);
    return msgEssay;
  }

  if (typeof chrome !== 'undefined' && chrome.storage && chrome.storage.onChanged) {
    chrome.storage.onChanged.addListener(function () {
      syncFromBackground();
    });
  }

  syncFromBackground();
})();
