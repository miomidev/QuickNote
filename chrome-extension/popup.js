(function () {
  'use strict';

  var DEFAULT_SYSTEM_PROMPT =
    'Kamu adalah asisten akademik berbahasa Indonesia yang teliti. ' +
    'Analisis setiap soal secara objektif berdasarkan fakta, rumus, atau konteks bacaan yang tersedia. ' +
    'Untuk soal uraian, tulis jawaban alami seperti tulisan manusia tanpa pembuka atau penutup gaya chatbot.';

  var SAMPLE_PG_RAW =
    'TES KOGNITIF C... 01:16\n' +
    'Berdasarkan informasi di atas, manakah\n' +
    'pernyataan di bawah ini yang BENAR?\n' +
    'A. Penurunan kualitas hidup\n' +
    'masyarakat menyebabkan demo\n' +
    'masyarakat terhadap penolakan\n' +
    'eksploitasi minyak bumi\n' +
    'B. Tidak adanya demo masyarakat terhadap penolakan eksploitasi\n' +
    'C. Kesejahteraan masyarakat meningkat pesat setelah eksploitasi\n' +
    'D\n' +
    'Eksploitasi minyak bumi di Provinsi\n' +
    'A menyebabkan penurunan kualitas\n' +
    'hidup masyarakat setempat\n' +
    'E\n' +
    'Masyarakat tidak puas dengan kesejahteraan hidup mereka\n' +
    '< Sebelumnya Berikutnya >';

  var SAMPLE_ESSAY_RAW =
    'TES BIOLOGI 14:22\n' +
    'Jelaskan secara singkat dan tepat perbedaan antara\n' +
    'respirasi aerob dan respirasi anaerob dilihat dari\n' +
    'kebutuhan oksigen serta jumlah ATP yang dihasilkan!\n' +
    '< Sebelumnya Berikutnya >';

  var appState = {
    activated: false,
    subject: '',
    expiresAt: 0,
    appVersion: '1.1',
    themeMode: 'light',
    badgeVisible: false,
    extractionMode: 'auto',
    actionMode: 'ask_ai',
    apiKeyConfigured: false,
    editorType: 'Pilihan Ganda',
    reasoningEffort: 'medium',
    visionRouting: 'hybrid',
    selectedTab: 'sheet',
    history: [],
    expandedReasoningIds: {}
  };

  function el(id) {
    return document.getElementById(id);
  }

  function sendBg(msg) {
    return new Promise(function (resolve) {
      chrome.runtime.sendMessage(msg, function (res) {
        if (chrome.runtime.lastError) {
          resolve({ ok: false, error: chrome.runtime.lastError.message });
          return;
        }
        resolve(res || { ok: false });
      });
    });
  }

  function sanitizeDashes(text) {
    return String(text || '').replace(/ \u2014 /g, ': ').replace(/\u2014/g, ':');
  }

  function formattedToday() {
    var months = ['Jan', 'Feb', 'Mar', 'Apr', 'Mei', 'Jun', 'Jul', 'Agu', 'Sep', 'Okt', 'Nov', 'Des'];
    var d = new Date();
    return d.getDate() + ' ' + months[d.getMonth()] + ' ' + d.getFullYear();
  }

  var toastTimer = null;
  function showToast(msg, isError) {
    var bar = el('toast-bar');
    bar.textContent = sanitizeDashes(msg);
    bar.dataset.error = String(Boolean(isError));
    bar.hidden = false;
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () {
      bar.hidden = true;
    }, 3200);
  }

  function applyTheme(mode) {
    appState.themeMode = mode === 'dark' ? 'dark' : 'light';
    document.documentElement.dataset.theme = appState.themeMode;
    var darkIcon = el('theme-icon-dark');
    var lightIcon = el('theme-icon-light');
    var btn = el('theme-toggle-btn');
    if (appState.themeMode === 'dark') {
      darkIcon.hidden = true;
      lightIcon.hidden = false;
      btn.title = 'Tema kertas terang';
      btn.setAttribute('aria-label', 'Ganti ke tema kertas terang');
    } else {
      darkIcon.hidden = false;
      lightIcon.hidden = true;
      btn.title = 'Tema malam gelap';
      btn.setAttribute('aria-label', 'Ganti ke tema malam gelap');
    }
  }

  function setSegmentSelection(containerId, value) {
    var group = el(containerId);
    if (!group) return;
    var buttons = group.querySelectorAll('.seg-btn');
    for (var i = 0; i < buttons.length; i++) {
      buttons[i].dataset.selected = String(buttons[i].dataset.value === value);
    }
  }

  function updateEffortHint() {
    var hintMap = {
      low: 'Rendah (low): penalaran 1 sampai 2 langkah inti, respons tercepat dan paling hemat token.',
      medium: 'Sedang (medium): keseimbangan kecepatan dan ketelitian dengan 2 sampai 4 langkah analisis.',
      high: 'Tinggi (high): penjabaran rumus, logika mendalam, dan evaluasi pengecoh untuk soal kompleks.'
    };
    el('reasoning-effort-hint').textContent = hintMap[appState.reasoningEffort] || hintMap.medium;
  }

  function renderHeader() {
    el('topbar-subtitle').textContent = 'Buku catatan v' + appState.appVersion + ' · ' + formattedToday();
    var chip = el('topbar-status-chip');
    if (!appState.activated) {
      chip.textContent = 'Terkunci';
      chip.dataset.active = 'false';
    } else if (appState.badgeVisible) {
      chip.textContent = 'Lencana tampil';
      chip.dataset.active = 'true';
    } else {
      chip.textContent = 'Siaga';
      chip.dataset.active = 'false';
    }
  }

  function renderScreens() {
    el('loading-view').hidden = true;
    renderHeader();
    if (!appState.activated) {
      el('activation-view').hidden = false;
      el('workspace-shell').hidden = true;
      return;
    }
    el('activation-view').hidden = true;
    el('workspace-shell').hidden = false;
    switchTab(appState.selectedTab);
    renderFocalControls();
    renderEditorType();
    renderArchive();
  }

  function switchTab(tab) {
    appState.selectedTab = tab;
    var navBtns = document.querySelectorAll('.nav-tab-btn');
    for (var i = 0; i < navBtns.length; i++) {
      navBtns[i].setAttribute('aria-selected', String(navBtns[i].dataset.tab === tab));
    }
    el('tab-sheet').hidden = tab !== 'sheet';
    el('tab-archive').hidden = tab !== 'archive';
    el('tab-settings').hidden = tab !== 'settings';
  }

  function renderFocalControls() {
    var active = appState.badgeVisible;
    el('focal-badge-title').textContent = active
      ? 'Lencana tangkapan QN sedang tampil'
      : 'Lencana tangkapan layar';
    el('toggle-badge-btn').textContent = active ? 'Sembunyikan Lencana QN' : 'Tampilkan Lencana QN';
    el('missing-key-banner').hidden = appState.actionMode === 'copy' || appState.apiKeyConfigured;
    setSegmentSelection('action-mode-seg', appState.actionMode);
    setSegmentSelection('extraction-mode-seg', appState.extractionMode);
  }

  function renderEditorType() {
    setSegmentSelection('editor-type-seg', appState.editorType);
    var isPg = appState.editorType === 'Pilihan Ganda';
    el('editor-options-wrap').hidden = !isPg;
    el('copy-editor-btn').textContent = isPg ? 'Salin Soal & Pilihan' : 'Salin Teks Pertanyaan';
  }

  function renderSessionCache(session) {
    if (session && session.hasActiveSession) {
      el('session-title-text').textContent =
        'Sesi aktif (' + session.turnCount + ' soal · reset otomatis dalam ' + session.remainingMinutes + ' menit)';
      if (session.cachedTokens > 0) {
        el('session-sub-text').textContent =
          'Token terhemat dari cache penyedia: ' + session.cachedTokens + ' dari ' + session.promptTokens + ' token input.';
      } else if (session.promptTokens > 0) {
        el('session-sub-text').textContent =
          'Total pemakaian sesi berjalan: ' + session.promptTokens + ' token input.';
      } else {
        el('session-sub-text').textContent =
          'Sesi tersambung dan siap memakai ulang prefix konteks soal berikutnya.';
      }
    } else {
      el('session-title-text').textContent = 'Belum ada sesi aktif';
      el('session-sub-text').textContent =
        'Sesi cache 30 menit dimulai otomatis saat soal pertama diproses.';
    }
  }

  function renderArchive() {
    var list = appState.history || [];
    if (list.length === 0) {
      el('archive-empty-view').hidden = false;
      el('archive-content-view').hidden = true;
      return;
    }
    el('archive-empty-view').hidden = true;
    el('archive-content-view').hidden = false;
    el('archive-count-text').textContent = list.length + ' entri tersimpan di perangkat ini';

    var container = el('archive-list');
    container.textContent = '';

    for (var i = 0; i < list.length; i++) {
      (function (idx, item) {
        var card = document.createElement('article');
        card.className = 'archive-entry';

        var meta = document.createElement('div');
        meta.className = 'archive-meta';
        var left = document.createElement('div');
        left.className = 'archive-meta-left';

        var num = document.createElement('span');
        num.className = 'serif-title';
        num.textContent = String(idx + 1).padStart(2, '0');

        var badge = document.createElement('span');
        badge.className = 'entry-badge';
        badge.textContent = item.detectedType || 'Essay';

        left.appendChild(num);
        left.appendChild(badge);
        if (item.autoActionStatus) {
          var stSpan = document.createElement('span');
          stSpan.className = 'brand-subtitle';
          stSpan.textContent = sanitizeDashes(item.autoActionStatus);
          left.appendChild(stSpan);
        }

        var dt = new Date(item.timestamp || Date.now());
        var timeEl = document.createElement('span');
        timeEl.className = 'brand-subtitle';
        timeEl.textContent = String(dt.getHours()).padStart(2, '0') + ':' + String(dt.getMinutes()).padStart(2, '0');

        meta.appendChild(left);
        meta.appendChild(timeEl);
        card.appendChild(meta);

        var cleanAns = sanitizeDashes(String(item.aiAnswer || '').trim());
        if (cleanAns) {
          var quote = document.createElement('div');
          quote.className = 'answer-quote';
          quote.textContent = 'Jawaban: ' + cleanAns;
          card.appendChild(quote);
        }

        var cleanReason = sanitizeDashes(String(item.aiReasoning || '').trim());
        if (cleanReason) {
          var well = document.createElement('div');
          well.className = 'reasoning-well';

          var rHead = document.createElement('div');
          rHead.className = 'reasoning-header';
          var rLabel = document.createElement('strong');
          rLabel.style.fontSize = '12px';
          rLabel.textContent = 'Penalaran Model';
          rHead.appendChild(rLabel);

          if (item.cachedTokens > 0) {
            var cBadge = document.createElement('span');
            cBadge.className = 'cache-badge';
            cBadge.textContent = 'Cache hemat ' + item.cachedTokens + ' token';
            rHead.appendChild(cBadge);
          }
          well.appendChild(rHead);

          var rBody = document.createElement('p');
          var needsToggle = cleanReason.length > 180 || (cleanReason.match(/\n/g) || []).length >= 3;
          var expanded = Boolean(appState.expandedReasoningIds[item.id]);
          rBody.className = 'reasoning-text' + (needsToggle && !expanded ? ' clamped' : '');
          rBody.textContent = cleanReason;
          well.appendChild(rBody);

          if (needsToggle) {
            var toggleBtn = document.createElement('button');
            toggleBtn.type = 'button';
            toggleBtn.className = 'btn-inline';
            toggleBtn.style.marginTop = '8px';
            toggleBtn.textContent = expanded ? 'Ringkas penalaran' : 'Lihat penalaran lengkap';
            toggleBtn.addEventListener('click', function () {
              appState.expandedReasoningIds[item.id] = !expanded;
              renderArchive();
            });
            well.appendChild(toggleBtn);
          }
          card.appendChild(well);
        }

        var qPreview = document.createElement('p');
        qPreview.className = 'question-preview';
        qPreview.textContent = item.formattedText || 'Isi soal diproses langsung dari tangkapan layar.';
        card.appendChild(qPreview);

        var actions = document.createElement('div');
        actions.className = 'btn-wrap';
        if (item.formattedText) {
          var openBtn = document.createElement('button');
          openBtn.type = 'button';
          openBtn.className = 'btn-outline';
          openBtn.textContent = 'Buka di Lembar';
          openBtn.addEventListener('click', function () {
            appState.editorType = item.detectedType === 'Pilihan Ganda' ? 'Pilihan Ganda' : 'Essay';
            el('editor-question').value = item.question || '';
            el('editor-options').value = Array.isArray(item.options) ? item.options.join('\n') : '';
            renderEditorType();
            switchTab('sheet');
          });
          actions.appendChild(openBtn);
        }

        var copyQBtn = document.createElement('button');
        copyQBtn.type = 'button';
        copyQBtn.className = 'btn-outline';
        copyQBtn.textContent = 'Salin Soal';
        copyQBtn.addEventListener('click', function () {
          navigator.clipboard.writeText(item.formattedText || cleanAns).then(function () {
            showToast('Teks arsip disalin ke papan klip.');
          });
        });
        actions.appendChild(copyQBtn);

        if (cleanReason) {
          var copyRBtn = document.createElement('button');
          copyRBtn.type = 'button';
          copyRBtn.className = 'btn-outline';
          copyRBtn.textContent = 'Salin Penalaran';
          copyRBtn.addEventListener('click', function () {
            navigator.clipboard.writeText(cleanReason).then(function () {
              showToast('Penalaran soal disalin ke papan klip.');
            });
          });
          actions.appendChild(copyRBtn);
        }

        card.appendChild(actions);
        container.appendChild(card);
      })(i, list[i]);
    }
  }

  function applyStatePayload(payload) {
    var st = payload.state;
    appState.activated = Boolean(st.activation && st.activation.activated);
    appState.subject = (st.activation && st.activation.subject) || '';
    appState.expiresAt = (st.activation && st.activation.expiresAt) || 0;
    appState.appVersion = st.appVersion || '1.1';
    appState.badgeVisible = Boolean(st.badgeVisible);
    appState.extractionMode = st.extractionMode || 'auto';
    appState.actionMode = st.actionMode || 'ask_ai';
    appState.apiKeyConfigured = Boolean(st.apiKeyConfigured);
    appState.history = payload.history || [];

    var cfg = st.aiConfig || {};
    el('cfg-base-url').value = cfg.baseUrl || '';
    el('cfg-api-key').value = cfg.apiKey || '';
    el('cfg-text-model').value = cfg.textModel || '';
    el('cfg-vision-model').value = cfg.visionModel || '';
    el('cfg-system-prompt').value = cfg.systemPrompt || DEFAULT_SYSTEM_PROMPT;
    appState.visionRouting = cfg.visionRouting || 'hybrid';
    appState.reasoningEffort = cfg.reasoningEffort || 'medium';

    setSegmentSelection('vision-routing-seg', appState.visionRouting);
    setSegmentSelection('reasoning-effort-seg', appState.reasoningEffort);
    updateEffortHint();
    renderSessionCache(st.sessionCache);

    el('license-heading').textContent = 'Status Aktivasi & Versi (v' + appState.appVersion + ')';
    el('license-status-text').textContent = appState.expiresAt > 0
      ? ('Aktif untuk ' + (appState.subject || 'Tim') + ' (berlaku terbatas)')
      : ('Aktif permanen untuk ' + (appState.subject || 'Tim'));

    applyTheme(st.themeMode);
    renderScreens();
  }

  function collectSettings() {
    var rawPrompt = el('cfg-system-prompt').value.trim();
    return {
      baseUrl: el('cfg-base-url').value.trim(),
      apiKey: el('cfg-api-key').value.trim(),
      textModel: el('cfg-text-model').value.trim(),
      visionModel: el('cfg-vision-model').value.trim(),
      visionRouting: appState.visionRouting,
      actionMode: appState.actionMode,
      systemPrompt: rawPrompt || DEFAULT_SYSTEM_PROMPT,
      reasoningEffort: appState.reasoningEffort
    };
  }

  async function refreshAll() {
    var res = await sendBg({ type: 'GET_FULL_STATE' });
    if (res && res.ok && res.state) {
      applyStatePayload(res);
    } else {
      el('loading-view').hidden = true;
      showToast('Gagal memuat status aplikasi.', true);
    }
  }

  function bindEvents() {
    if (new URLSearchParams(window.location.search).get('full') === '1') {
      document.body.classList.add('full-mode');
      el('open-full-tab-btn').hidden = true;
    }

    el('open-full-tab-btn').addEventListener('click', function () {
      chrome.tabs.create({ url: chrome.runtime.getURL('popup.html?full=1') });
    });

    el('theme-toggle-btn').addEventListener('click', async function () {
      var next = appState.themeMode === 'dark' ? 'light' : 'dark';
      applyTheme(next);
      await sendBg({ type: 'SET_THEME_MODE', mode: next });
    });

    el('activate-submit-btn').addEventListener('click', async function () {
      var token = el('activation-token-input').value.trim();
      if (!token) {
        el('activation-error-box').textContent = 'Masukkan token aktivasi terlebih dahulu.';
        el('activation-error-box').hidden = false;
        return;
      }
      el('activate-submit-btn').disabled = true;
      el('activate-submit-btn').textContent = 'Memeriksa...';
      var res = await sendBg({ type: 'ACTIVATE_TOKEN', token: token });
      el('activate-submit-btn').disabled = false;
      el('activate-submit-btn').textContent = 'Aktivasi Sekarang';

      if (!res || !res.activation || !res.activation.activated) {
        el('activation-error-box').textContent =
          (res && res.activation && res.activation.error) || 'Token aktivasi tidak valid.';
        el('activation-error-box').hidden = false;
        return;
      }
      el('activation-error-box').hidden = true;
      el('activation-token-input').value = '';
      await refreshAll();
      showToast('Aktivasi berhasil untuk ' + res.activation.subject + '.');
    });

    el('paste-token-btn').addEventListener('click', function () {
      navigator.clipboard.readText().then(function (txt) {
        el('activation-token-input').value = String(txt || '').trim();
        el('activation-error-box').hidden = true;
      }).catch(function () {
        showToast('Tidak dapat membaca papan klip otomatis.', true);
      });
    });

    var tabButtons = document.querySelectorAll('.nav-tab-btn');
    for (var i = 0; i < tabButtons.length; i++) {
      tabButtons[i].addEventListener('click', function (e) {
        switchTab(e.currentTarget.dataset.tab);
      });
    }

    el('go-to-settings-key-btn').addEventListener('click', function () {
      switchTab('settings');
    });

    el('empty-back-sheet-btn').addEventListener('click', function () {
      switchTab('sheet');
    });

    el('action-mode-seg').addEventListener('click', async function (e) {
      var btn = e.target.closest('.seg-btn');
      if (!btn) return;
      appState.actionMode = btn.dataset.value;
      renderFocalControls();
      await sendBg({ type: 'SAVE_AI_CONFIG', config: collectSettings() });
    });

    el('extraction-mode-seg').addEventListener('click', async function (e) {
      var btn = e.target.closest('.seg-btn');
      if (!btn) return;
      appState.extractionMode = btn.dataset.value;
      renderFocalControls();
      await sendBg({ type: 'SET_EXTRACTION_MODE', mode: appState.extractionMode });
    });

    el('toggle-badge-btn').addEventListener('click', async function () {
      var next = !appState.badgeVisible;
      var res = await sendBg({ type: 'SET_BADGE_VISIBLE', visible: next });
      if (res && res.ok) {
        appState.badgeVisible = Boolean(res.badgeVisible);
        renderHeader();
        renderFocalControls();
        showToast(appState.badgeVisible ? 'Lencana QN tampil di halaman web.' : 'Lencana QN disembunyikan.');
      }
    });

    el('editor-type-seg').addEventListener('click', function (e) {
      var btn = e.target.closest('.seg-btn');
      if (!btn) return;
      appState.editorType = btn.dataset.value;
      renderEditorType();
    });

    el('toggle-raw-importer-btn').addEventListener('click', function () {
      var box = el('raw-importer-box');
      box.hidden = !box.hidden;
      el('toggle-raw-importer-btn').textContent = box.hidden
        ? 'Uji pengurai dari teks mentah'
        : 'Tutup pengurai teks mentah';
    });

    function runRawParse() {
      var raw = el('raw-ocr-input').value.trim();
      if (!raw) {
        showToast('Tempel teks mentah atau muat salah satu sampel terlebih dahulu.', true);
        return;
      }
      var parsed = QuickNoteParser.parse(raw, 'auto');
      appState.editorType = parsed.detectedType === 'Pilihan Ganda' ? 'Pilihan Ganda' : 'Essay';
      el('editor-question').value = parsed.question;
      el('editor-options').value = parsed.options.join('\n');
      renderEditorType();
      showToast('Teks dirapikan sebagai ' + parsed.detectedType + '.');
    }

    el('parse-raw-btn').addEventListener('click', runRawParse);
    el('sample-pg-btn').addEventListener('click', function () {
      el('raw-ocr-input').value = SAMPLE_PG_RAW;
      runRawParse();
    });
    el('sample-essay-btn').addEventListener('click', function () {
      el('raw-ocr-input').value = SAMPLE_ESSAY_RAW;
      runRawParse();
    });

    el('copy-editor-btn').addEventListener('click', function () {
      var q = el('editor-question').value.trim();
      var opt = el('editor-options').value.trim();
      if (!q) {
        showToast('Tulis atau muat teks pertanyaan terlebih dahulu.', true);
        return;
      }
      var formatted = QuickNoteParser.formatOutput(q, opt, appState.editorType === 'Pilihan Ganda');
      navigator.clipboard.writeText(formatted).then(function () {
        showToast(appState.editorType === 'Pilihan Ganda' && opt
          ? 'Pertanyaan beserta pilihan jawaban disalin.'
          : 'Teks pertanyaan disalin ke papan klip.');
      });
    });

    el('clear-sheet-btn').addEventListener('click', function () {
      el('raw-ocr-input').value = '';
      el('editor-question').value = '';
      el('editor-options').value = '';
      showToast('Lembar catatan dikosongkan.');
    });

    el('clear-archive-btn').addEventListener('click', async function () {
      await sendBg({ type: 'CLEAR_HISTORY' });
      appState.history = [];
      renderArchive();
      showToast('Seluruh arsip tangkapan dihapus.');
    });

    el('reset-session-btn').addEventListener('click', async function () {
      var res = await sendBg({ type: 'RESET_SESSION_CACHE' });
      if (res && res.ok) {
        renderSessionCache(res.sessionCache);
        showToast('Sesi cache 30 menit direset.');
      }
    });

    var presetBtns = document.querySelectorAll('.preset-btn');
    for (var p = 0; p < presetBtns.length; p++) {
      presetBtns[p].addEventListener('click', function (e) {
        var b = e.currentTarget;
        el('cfg-base-url').value = b.dataset.url;
        el('cfg-text-model').value = b.dataset.text;
        el('cfg-vision-model').value = b.dataset.vision;
        appState.visionRouting = b.dataset.routing;
        setSegmentSelection('vision-routing-seg', appState.visionRouting);
        el('api-test-status').hidden = true;
        showToast('Paket penyedia dimuat. Isi kunci API lalu tekan Simpan Setelan.');
      });
    }

    el('toggle-api-key-btn').addEventListener('click', function () {
      var input = el('cfg-api-key');
      var hidden = input.type === 'password';
      input.type = hidden ? 'text' : 'password';
      el('toggle-api-key-btn').textContent = hidden ? 'Tutup' : 'Lihat';
      el('toggle-api-key-btn').setAttribute('aria-label', hidden ? 'Sembunyikan kunci API' : 'Tampilkan kunci API');
    });

    el('vision-routing-seg').addEventListener('click', function (e) {
      var btn = e.target.closest('.seg-btn');
      if (!btn) return;
      appState.visionRouting = btn.dataset.value;
      setSegmentSelection('vision-routing-seg', appState.visionRouting);
    });

    el('reasoning-effort-seg').addEventListener('click', function (e) {
      var btn = e.target.closest('.seg-btn');
      if (!btn) return;
      appState.reasoningEffort = btn.dataset.value;
      setSegmentSelection('reasoning-effort-seg', appState.reasoningEffort);
      updateEffortHint();
    });

    el('restore-prompt-btn').addEventListener('click', function () {
      el('cfg-system-prompt').value = DEFAULT_SYSTEM_PROMPT;
      showToast('Instruksi sistem dikembalikan ke bawaan.');
    });

    el('save-settings-btn').addEventListener('click', async function () {
      await sendBg({ type: 'SAVE_AI_CONFIG', config: collectSettings() });
      await refreshAll();
      showToast('Setelan model berhasil disimpan.');
    });

    el('test-api-btn').addEventListener('click', async function () {
      var stBox = el('api-test-status');
      stBox.className = 'alert-box';
      stBox.textContent = 'Menghubungi endpoint model...';
      stBox.hidden = false;
      el('test-api-btn').disabled = true;

      var res = await sendBg({ type: 'TEST_AI_CONNECTION', config: collectSettings() });
      el('test-api-btn').disabled = false;
      var ok = Boolean(res && res.ok && res.result && res.result.success);
      var msg = (res && res.result && res.result.message) || (res && res.error) || 'Sambungan gagal';
      stBox.className = 'alert-box ' + (ok ? 'alert-ready' : 'alert-error');
      stBox.textContent = sanitizeDashes(msg);
      await refreshAll();
    });

    el('lock-token-btn').addEventListener('click', async function () {
      await sendBg({ type: 'DEACTIVATE_TOKEN' });
      await refreshAll();
      showToast('Akses perangkat dikunci kembali.');
    });
  }

  document.addEventListener('DOMContentLoaded', function () {
    bindEvents();
    refreshAll();
  });
})();
