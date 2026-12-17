importScripts('shared/activation.js', 'shared/question_parser.js', 'shared/ai_client.js');

(function () {
  'use strict';

  var KEYS = {
    AI_CONFIG: 'quicknote_ai_config',
    HISTORY: 'quicknote_capture_history',
    THEME: 'quicknote_theme_mode',
    BADGE_VISIBLE: 'quicknote_badge_visible',
    EXTRACTION_MODE: 'quicknote_extraction_mode'
  };

  async function getActivatedState() {
    var storeKey = QuickNoteActivation.storageKey();
    var got = await chrome.storage.local.get(storeKey);
    var savedToken = got[storeKey];
    if (!savedToken) {
      return { activated: false, subject: '', issuedAt: 0, expiresAt: 0, error: '' };
    }
    return QuickNoteActivation.verify(savedToken);
  }

  async function loadAiConfig() {
    var got = await chrome.storage.local.get(KEYS.AI_CONFIG);
    var saved = got[KEYS.AI_CONFIG] || {};
    return Object.assign({}, QuickNoteAiClient.DEFAULT_CONFIG, saved);
  }

  async function saveAiConfig(nextCfg) {
    var current = await loadAiConfig();
    var merged = Object.assign({}, current, nextCfg || {});
    if (!merged.systemPrompt || !String(merged.systemPrompt).trim()) {
      merged.systemPrompt = QuickNoteAiClient.DEFAULT_SYSTEM_PROMPT;
    }
    if (
      merged.systemPrompt !== current.systemPrompt ||
      merged.textModel !== current.textModel ||
      merged.visionModel !== current.visionModel ||
      merged.baseUrl !== current.baseUrl
    ) {
      await QuickNoteAiClient.resetSessionCache();
    }
    var obj = {};
    obj[KEYS.AI_CONFIG] = merged;
    await chrome.storage.local.set(obj);
    return merged;
  }

  async function getHistory() {
    var got = await chrome.storage.local.get(KEYS.HISTORY);
    var list = got[KEYS.HISTORY];
    return Array.isArray(list) ? list : [];
  }

  async function saveHistoryRecord(record) {
    var list = await getHistory();
    list.unshift(record);
    if (list.length > 60) {
      list = list.slice(0, 60);
    }
    var obj = {};
    obj[KEYS.HISTORY] = list;
    await chrome.storage.local.set(obj);
    return list;
  }

  async function getFullStatus() {
    var act = await getActivatedState();
    var cfg = await loadAiConfig();
    var got = await chrome.storage.local.get([KEYS.THEME, KEYS.BADGE_VISIBLE, KEYS.EXTRACTION_MODE]);
    var sessionCache = await QuickNoteAiClient.getSessionStatus();
    var manifest = chrome.runtime.getManifest();
    return {
      activation: act,
      appVersion: manifest.version || '1.1',
      themeMode: got[KEYS.THEME] === 'dark' ? 'dark' : 'light',
      badgeVisible: act.activated && got[KEYS.BADGE_VISIBLE] === true,
      extractionMode: got[KEYS.EXTRACTION_MODE] || 'auto',
      actionMode: cfg.actionMode || 'ask_ai',
      apiKeyConfigured: Boolean(String(cfg.apiKey || '').trim()),
      aiConfig: cfg,
      sessionCache: sessionCache
    };
  }

  chrome.runtime.onMessage.addListener(function (msg, sender, sendResponse) {
    (async function () {
      var type = msg && msg.type;
      switch (type) {
        case 'GET_FULL_STATE': {
          sendResponse({ ok: true, state: await getFullStatus(), history: await getHistory() });
          return;
        }
        case 'ACTIVATE_TOKEN': {
          var check = await QuickNoteActivation.verify(msg.token);
          if (check.activated) {
            var storeObj = {};
            storeObj[QuickNoteActivation.storageKey()] = QuickNoteActivation.normalizeToken(msg.token);
            await chrome.storage.local.set(storeObj);
          }
          sendResponse({ ok: true, activation: check });
          return;
        }
        case 'DEACTIVATE_TOKEN': {
          var remObj = {};
          remObj[KEYS.BADGE_VISIBLE] = false;
          await chrome.storage.local.remove(QuickNoteActivation.storageKey());
          await chrome.storage.local.set(remObj);
          sendResponse({ ok: true, activation: { activated: false, subject: '', issuedAt: 0, expiresAt: 0, error: '' } });
          return;
        }
        case 'SET_BADGE_VISIBLE': {
          var act = await getActivatedState();
          if (!act.activated) {
            var lockObj = {};
            lockObj[KEYS.BADGE_VISIBLE] = false;
            await chrome.storage.local.set(lockObj);
            sendResponse({ ok: false, error: 'QuickNote belum diaktivasi.' });
            return;
          }
          var visObj = {};
          visObj[KEYS.BADGE_VISIBLE] = Boolean(msg.visible);
          await chrome.storage.local.set(visObj);
          sendResponse({ ok: true, badgeVisible: Boolean(msg.visible) });
          return;
        }
        case 'SET_EXTRACTION_MODE': {
          var modeObj = {};
          modeObj[KEYS.EXTRACTION_MODE] = msg.mode || 'auto';
          await chrome.storage.local.set(modeObj);
          sendResponse({ ok: true });
          return;
        }
        case 'SET_THEME_MODE': {
          var themeObj = {};
          themeObj[KEYS.THEME] = msg.mode === 'dark' ? 'dark' : 'light';
          await chrome.storage.local.set(themeObj);
          sendResponse({ ok: true });
          return;
        }
        case 'SAVE_AI_CONFIG': {
          var savedCfg = await saveAiConfig(msg.config);
          sendResponse({ ok: true, aiConfig: savedCfg });
          return;
        }
        case 'TEST_AI_CONNECTION': {
          var cfgForTest = await saveAiConfig(msg.config);
          var res = await QuickNoteAiClient.testConnection(cfgForTest);
          sendResponse({ ok: true, result: res });
          return;
        }
        case 'RESET_SESSION_CACHE': {
          var freshSession = await QuickNoteAiClient.resetSessionCache();
          sendResponse({ ok: true, sessionCache: freshSession });
          return;
        }
        case 'CLEAR_HISTORY': {
          var clr = {};
          clr[KEYS.HISTORY] = [];
          await chrome.storage.local.set(clr);
          sendResponse({ ok: true, history: [] });
          return;
        }
        case 'SAVE_CAPTURE_RECORD': {
          var list = await saveHistoryRecord(msg.record);
          sendResponse({ ok: true, history: list });
          return;
        }
        case 'CAPTURE_TAB_FRAME': {
          var actCap = await getActivatedState();
          if (!actCap.activated) {
            sendResponse({ ok: false, error: 'Belum aktivasi' });
            return;
          }
          var winId = sender && sender.tab ? sender.tab.windowId : undefined;
          var dataUrl = await chrome.tabs.captureVisibleTab(winId, { format: 'jpeg', quality: 78 });
          sendResponse({ ok: true, dataUrl: dataUrl });
          return;
        }
        case 'SOLVE_QUESTION': {
          var actSolve = await getActivatedState();
          if (!actSolve.activated) {
            sendResponse({ ok: false, error: 'QuickNote belum diaktivasi.' });
            return;
          }
          var cfgSolve = await loadAiConfig();
          var aiResult = await QuickNoteAiClient.solveQuestion(
            cfgSolve,
            msg.extracted || {},
            msg.requestedMode || 'auto',
            Boolean(msg.hasVisualDiagram),
            msg.frameDataUrls || []
          );
          var sessionNow = await QuickNoteAiClient.getSessionStatus();
          sendResponse({ ok: true, result: aiResult, sessionCache: sessionNow });
          return;
        }
        default:
          sendResponse({ ok: false, error: 'Unknown action: ' + type });
      }
    })().catch(function (err) {
      sendResponse({ ok: false, error: (err && err.message) || 'Terjadi galat pada background worker' });
    });
    return true;
  });
})();
