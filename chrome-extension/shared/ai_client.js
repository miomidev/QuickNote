(function (root) {
  'use strict';

  var SESSION_STORAGE_KEY = 'quicknote_session_cache_v1';
  var IDLE_TIMEOUT_MS = 30 * 60 * 1000;
  var MAX_CACHED_TURNS = 12;

  var DEFAULT_SYSTEM_PROMPT =
    'Kamu adalah asisten akademik berbahasa Indonesia yang teliti. ' +
    'Analisis setiap soal secara objektif berdasarkan fakta, rumus, atau konteks bacaan yang tersedia. ' +
    'Untuk soal uraian, tulis jawaban alami seperti tulisan manusia tanpa pembuka atau penutup gaya chatbot.';

  var DEFAULT_CONFIG = {
    baseUrl: 'https://openrouter.ai/api/v1',
    apiKey: '',
    textModel: 'deepseek/deepseek-chat',
    visionModel: 'google/gemini-2.5-flash',
    visionRouting: 'hybrid',
    actionMode: 'ask_ai',
    systemPrompt: DEFAULT_SYSTEM_PROMPT,
    reasoningEffort: 'medium'
  };

  function buildChatCompletionsUrl(rawBaseUrl) {
    var cleaned = String(rawBaseUrl || '').trim().replace(/\/+$/, '');
    if (!cleaned) return 'https://openrouter.ai/api/v1/chat/completions';
    if (/\/chat\/completions$/i.test(cleaned)) return cleaned;
    if (/(\/v1|\/openai|\/api\/v\d+)$/i.test(cleaned)) return cleaned + '/chat/completions';
    return cleaned + '/v1/chat/completions';
  }

  function newSessionId() {
    var arr = new Uint8Array(8);
    crypto.getRandomValues(arr);
    var hex = '';
    for (var i = 0; i < arr.length; i++) {
      hex += arr[i].toString(16).padStart(2, '0');
    }
    return 'qn_' + hex;
  }

  function emptySessionState() {
    return {
      sessionId: newSessionId(),
      modelSignature: '',
      lastActivityMs: 0,
      turns: [],
      cumulativeCachedTokens: 0,
      cumulativePromptTokens: 0
    };
  }

  async function loadSessionState() {
    if (typeof chrome === 'undefined' || !chrome.storage || !chrome.storage.local) {
      return emptySessionState();
    }
    var got = await chrome.storage.local.get(SESSION_STORAGE_KEY);
    return got[SESSION_STORAGE_KEY] || emptySessionState();
  }

  async function saveSessionState(state) {
    if (typeof chrome === 'undefined' || !chrome.storage || !chrome.storage.local) {
      return;
    }
    var obj = {};
    obj[SESSION_STORAGE_KEY] = state;
    await chrome.storage.local.set(obj);
  }

  async function getSessionStatus() {
    var state = await loadSessionState();
    var now = Date.now();
    if (state.lastActivityMs > 0 && now - state.lastActivityMs > IDLE_TIMEOUT_MS) {
      state = emptySessionState();
      await saveSessionState(state);
    }
    var remainingMs = state.lastActivityMs === 0
      ? 0
      : Math.max(0, IDLE_TIMEOUT_MS - (now - state.lastActivityMs));
    var remainingMinutes = Math.floor((remainingMs + 59999) / 60000);
    return {
      hasActiveSession: state.lastActivityMs > 0 && state.turns.length > 0,
      sessionId: state.sessionId,
      turnCount: state.turns.length,
      remainingMinutes: remainingMinutes,
      cachedTokens: state.cumulativeCachedTokens || 0,
      promptTokens: state.cumulativePromptTokens || 0
    };
  }

  async function resetSessionCache() {
    var fresh = emptySessionState();
    await saveSessionState(fresh);
    return getSessionStatus();
  }

  async function prepareSession(modelSignature) {
    var state = await loadSessionState();
    var now = Date.now();
    var expired = state.lastActivityMs > 0 && now - state.lastActivityMs > IDLE_TIMEOUT_MS;
    var sigChanged = state.modelSignature && state.modelSignature !== modelSignature;
    if (expired || sigChanged) {
      state = emptySessionState();
    }
    state.modelSignature = modelSignature;
    state.lastActivityMs = now;
    await saveSessionState(state);
    return state;
  }

  async function recordCompletedTurn(expectedSessionId, userText, assistantJson, promptTokens, cachedTokens) {
    var state = await loadSessionState();
    if (state.sessionId !== expectedSessionId) return;
    state.lastActivityMs = Date.now();
    if (promptTokens > 0) state.cumulativePromptTokens = (state.cumulativePromptTokens || 0) + promptTokens;
    if (cachedTokens > 0) state.cumulativeCachedTokens = (state.cumulativeCachedTokens || 0) + cachedTokens;
    state.turns.push({
      userText: String(userText || '').slice(0, 1800),
      assistantJson: String(assistantJson || '').slice(0, 900)
    });
    while (state.turns.length > MAX_CACHED_TURNS) {
      state.turns.shift();
    }
    await saveSessionState(state);
  }

  // Deterministic cleanup reflecting humanizer-id SKILL.md without altering factual content.
  function humanizeEssayPostProcess(raw) {
    var text = String(raw || '').trim();
    if (!text) return '';

    text = text.replace(
      /^(?:(?:tentu(?:\s+saja)?|baik|siap|pertanyaan\s+bagus|kamu\s+benar\s+sekali)[!.,:\s]*)?(?:berikut(?:\s+adalah)?(?:\s+jawaban(?:nya)?)?|jawaban(?:\s+(?:uraian|singkat|lengkap))?)\s*[:\-]\s*/i,
      ''
    ).trim();

    text = text.replace(
      /(?:\n+\s*(?:semoga\s+(?:membantu|bermanfaat)|beri\s+tahu\s+saya\s+jika|apakah\s+kamu\s+ingin|mau\s+saya\s+lanjutkan|jangan\s+ragu\s+untuk\s+bertanya)[^\n]*)$/i,
      ''
    ).trim();

    text = text
      .replace(/\u2014/g, ', ')
      .replace(/\u2013/g, ', ')
      .replace(/ -- /g, ', ')
      .replace(/[\u201C\u201D]/g, '"')
      .replace(/[\u2018\u2019]/g, "'")
      .replace(/\*\*([^*\n]+)\*\*/g, '$1')
      .replace(/^[ \t]*[-*]\s+/gm, '')
      .replace(/[ \t]{2,}/g, ' ')
      .replace(/\s+,/g, ',')
      .trim();

    return text;
  }

  function extractCachedTokenCount(usage) {
    if (!usage) return 0;
    if (typeof usage.prompt_cache_hit_tokens === 'number' && usage.prompt_cache_hit_tokens > 0) {
      return usage.prompt_cache_hit_tokens;
    }
    if (usage.prompt_tokens_details && typeof usage.prompt_tokens_details.cached_tokens === 'number') {
      return usage.prompt_tokens_details.cached_tokens;
    }
    return 0;
  }

  function extractNativeReasoningField(messageObj) {
    if (!messageObj) return '';
    var rContent = String(messageObj.reasoning_content || '').trim();
    if (rContent && rContent !== 'null') return rContent;
    var rDirect = String(messageObj.reasoning || '').trim();
    if (rDirect && rDirect !== 'null') return rDirect;
    return '';
  }

  function parseAiContent(rawContent, apiNativeReasoning, defaultPg, usedModel, usedVision, cachedTokens, promptTokens) {
    var thinkRegex = /<think>([\s\S]*?)<\/think>/gi;
    var thinks = [];
    var match;
    while ((match = thinkRegex.exec(rawContent)) !== null) {
      if (match[1] && match[1].trim()) thinks.push(match[1].trim());
    }
    var withoutThink = rawContent.replace(thinkRegex, '').trim();
    var nativeThought = apiNativeReasoning || thinks.join('\n\n');

    var firstBrace = withoutThink.indexOf('{');
    var lastBrace = withoutThink.lastIndexOf('}');
    if (firstBrace >= 0 && lastBrace > firstBrace) {
      var candidate = withoutThink.slice(firstBrace, lastBrace + 1);
      try {
        var obj = JSON.parse(candidate);
        var qTypeRaw = String(obj.question_type || (defaultPg ? 'pg' : 'essay')).toLowerCase();
        var optRaw = String(obj.answer_option || '').trim().toUpperCase();
        var optMatch = /^[A-E]/.exec(optRaw);
        var validOpt = optMatch ? optMatch[0] : '';
        var essayAns = String(obj.essay_answer || '').trim();
        var jsonReasoning = String(obj.reasoning || '').trim();
        var shortExp = String(obj.short_explanation || '').trim();

        var combinedReasoning = shortExp;
        if (nativeThought && jsonReasoning && nativeThought.indexOf(jsonReasoning.slice(0, 30)) === -1) {
          combinedReasoning = jsonReasoning + '\n\nProses berpikir model:\n' + nativeThought;
        } else if (nativeThought) {
          combinedReasoning = nativeThought;
        } else if (jsonReasoning) {
          combinedReasoning = jsonReasoning;
        }

        var finalExplanation = shortExp || (jsonReasoning.split('\n')[0] || '').trim();
        var finalType = validOpt && qTypeRaw !== 'essay' ? 'pg' : 'essay';
        var rawEssay = finalType === 'essay' && !essayAns ? finalExplanation : essayAns;
        var finalEssay = finalType === 'essay' ? humanizeEssayPostProcess(rawEssay) : '';

        return {
          success: true,
          questionType: finalType,
          answerOption: validOpt,
          essayAnswer: finalEssay,
          explanation: finalExplanation,
          reasoning: combinedReasoning,
          usedModel: usedModel,
          usedVision: usedVision,
          cachedTokens: cachedTokens,
          promptTokens: promptTokens,
          errorMessage: ''
        };
      } catch (_err) {
        // Fallback to plain-text parsing
      }
    }

    var optionMatch =
      /(?:jawaban|answer|opsi|pilihan)\s*[:=-]?\s*\**([A-E])\b/i.exec(withoutThink) ||
      /^\s*\**([A-E])[.)\s]/.exec(withoutThink);

    if (defaultPg && optionMatch) {
      return {
        success: true,
        questionType: 'pg',
        answerOption: optionMatch[1].toUpperCase(),
        essayAnswer: '',
        explanation: withoutThink.slice(0, 240),
        reasoning: nativeThought || withoutThink,
        usedModel: usedModel,
        usedVision: usedVision,
        cachedTokens: cachedTokens,
        promptTokens: promptTokens,
        errorMessage: ''
      };
    }

    var cleanedEssay = humanizeEssayPostProcess(withoutThink);
    return {
      success: Boolean(cleanedEssay),
      questionType: 'essay',
      answerOption: '',
      essayAnswer: cleanedEssay,
      explanation: '',
      reasoning: nativeThought || withoutThink,
      usedModel: usedModel,
      usedVision: usedVision,
      cachedTokens: cachedTokens,
      promptTokens: promptTokens,
      errorMessage: cleanedEssay ? '' : 'Respons model kosong'
    };
  }

  async function postJson(endpoint, apiKey, payload, timeoutMs, sessionId) {
    var controller = new AbortController();
    var timer = setTimeout(function () { controller.abort(); }, timeoutMs);
    var headers = {
      'Content-Type': 'application/json; charset=utf-8',
      'Accept': 'application/json',
      'Authorization': 'Bearer ' + apiKey,
      'HTTP-Referer': 'https://quicknote.app',
      'X-Title': 'QuickNote'
    };
    if (sessionId) {
      headers['X-Session-Id'] = sessionId;
    }

    try {
      var res = await fetch(endpoint, {
        method: 'POST',
        headers: headers,
        body: JSON.stringify(payload),
        signal: controller.signal
      });
      var text = await res.text();
      if (!res.ok) {
        var msg = text.slice(0, 140);
        try {
          var errObj = JSON.parse(text);
          if (errObj && errObj.error && errObj.error.message) {
            msg = errObj.error.message;
          }
        } catch (_e) {}
        var err = new Error('HTTP ' + res.status + ': ' + msg);
        err.httpStatus = res.status;
        throw err;
      }
      return JSON.parse(text);
    } finally {
      clearTimeout(timer);
    }
  }

  async function executeWithReasoningEffort(endpoint, apiKey, sessionId, basePayload, chosenModel, effort) {
    var isOpenRouter = /openrouter\.ai/i.test(endpoint);
    var looksLikeReasoning = /(?:reasoner|\br1\b|thinking|\bo1\b|\bo3\b|\bo4\b|qwq|gemini-2\.5)/i.test(chosenModel);

    var payloadWithEffort = Object.assign({}, basePayload);
    var attached = false;
    if (isOpenRouter) {
      payloadWithEffort.reasoning = { effort: effort };
      attached = true;
    } else if (looksLikeReasoning) {
      payloadWithEffort.reasoning_effort = effort;
      attached = true;
    }

    try {
      return await postJson(endpoint, apiKey, payloadWithEffort, 55000, sessionId);
    } catch (err) {
      if (attached && err && err.httpStatus === 400) {
        return await postJson(endpoint, apiKey, basePayload, 55000, sessionId);
      }
      throw err;
    }
  }

  async function testConnection(config) {
    var apiKey = String(config.apiKey || '').trim();
    if (!apiKey) return { success: false, message: 'Kunci API masih kosong' };
    var model = String(config.textModel || config.visionModel || '').trim();
    if (!model) return { success: false, message: 'Nama model belum diisi' };

    try {
      var endpoint = buildChatCompletionsUrl(config.baseUrl);
      var json = await postJson(endpoint, apiKey, {
        model: model,
        messages: [{ role: 'user', content: 'Balas hanya dengan kata: OK' }],
        max_tokens: 16,
        temperature: 0.0
      }, 20000, '');
      var content = String(
        (json.choices && json.choices[0] && json.choices[0].message && json.choices[0].message.content) || ''
      ).trim();
      return { success: true, message: 'Terhubung ke ' + model + ' (' + content.slice(0, 24) + ')' };
    } catch (err) {
      return { success: false, message: (err && err.message) || 'Sambungan gagal' };
    }
  }

  async function solveQuestion(config, extracted, requestedMode, hasVisualDiagram, frameDataUrls) {
    var apiKey = String(config.apiKey || '').trim();
    if (!apiKey) {
      return {
        success: false,
        questionType: '',
        answerOption: '',
        essayAnswer: '',
        explanation: '',
        reasoning: '',
        usedModel: '',
        usedVision: false,
        cachedTokens: 0,
        promptTokens: 0,
        errorMessage: 'Kunci API belum diisi di halaman Setelan'
      };
    }

    var routing = String(config.visionRouting || 'hybrid').toLowerCase();
    var frames = Array.isArray(frameDataUrls) ? frameDataUrls.slice(0, 3) : [];
    var hasVisionModel = Boolean(String(config.visionModel || '').trim());
    var textSparse = String(extracted.question || '').length < 12 && (!extracted.options || extracted.options.length === 0);
    var shouldUseVision = false;

    if (routing === 'always_vision') {
      shouldUseVision = hasVisionModel && frames.length > 0;
    } else if (routing === 'text_only') {
      shouldUseVision = false;
    } else {
      shouldUseVision = (Boolean(hasVisualDiagram) || textSparse) && hasVisionModel && frames.length > 0;
    }

    var chosenModel = shouldUseVision
      ? String(config.visionModel || config.textModel || '').trim()
      : String(config.textModel || config.visionModel || '').trim();

    if (!chosenModel) {
      return {
        success: false,
        questionType: '',
        answerOption: '',
        essayAnswer: '',
        explanation: '',
        reasoning: '',
        usedModel: '',
        usedVision: shouldUseVision,
        cachedTokens: 0,
        promptTokens: 0,
        errorMessage: 'Model belum dikonfigurasi'
      };
    }

    var effort = config.reasoningEffort === 'low' || config.reasoningEffort === 'high'
      ? config.reasoningEffort
      : 'medium';
    var customDirective = String(config.systemPrompt || '').trim() || DEFAULT_SYSTEM_PROMPT;

    var systemPrompt = customDirective + '\n\n' +
      'Aturan wajib gaya tulisan untuk "essay_answer" (adaptasi humanizer-id):\n' +
      '1. Langsung jawab inti pertanyaan secara faktual dan ringkas. Dilarang menulis pembuka atau penutup chatbot ("Tentu", "Berikut adalah", "Mari kita bahas", "Semoga membantu", "Pertanyaan bagus") maupun penutup satu baris yang mengulang poin.\n' +
      '2. Dilarang memakai kontras palsu ("bukan X, melainkan Y", "tidak hanya X, tetapi juga Y"), tiga serangkai yang dipaksakan, pembuka kalimat berulang, atau kalimat puitis kosong ("pada hakikatnya", "sejatinya", "cermin dari").\n' +
      '3. Dilarang memakai kosakata AI berlebihan ("krusial", "esensial", "signifikan" non-statistik, "lanskap", "holistik", "komprehensif", "transformatif", "sinergi", "mulus", "tak terbantahkan") dan frasa birokratis ("dalam rangka", "guna memastikan", "perlu diketahui bahwa", "tidak dapat dipungkiri bahwa").\n' +
      '4. Gunakan kata kerja lugas seperti "adalah", "merupakan", "ada", dan "punya" alih-alih "berperan sebagai", "hadir sebagai", atau "mengusung". Jangan menerjemahkan istilah umum dalam kurung.\n' +
      '5. Dilarang memakai tanda pisah panjang (em/en dash atau "--"), tanda kutip lengkung, emoji, atau format tebal Markdown (**...**); pakai tanda kutip lurus ("...") dan variasikan panjang kalimat secara alami.\n\n' +
      'Kontrak keluaran wajib (balas HANYA dalam JSON valid tanpa teks di luar kurung kurawal):\n' +
      '{\n' +
      '  "question_type": "pg" atau "essay",\n' +
      '  "answer_option": "A" atau "B" atau "C" atau "D" atau "E" (kosongkan "" jika essay),\n' +
      '  "essay_answer": "jawaban uraian alami siap tempel sesuai aturan humanizer-id di atas (kosongkan "" jika pg)",\n' +
      '  "reasoning": "langkah penalaran analisis soal secara jelas dalam Bahasa Indonesia",\n' +
      '  "short_explanation": "ringkasan 1 kalimat inti jawaban"\n' +
      '}';

    var reqMode = String(requestedMode || 'auto').toLowerCase();
    var optionCount = (extracted.options && extracted.options.length) || 0;
    var forcedTypeHint = reqMode === 'pg'
      ? 'Tipe soal: Pilihan Ganda (pilih satu huruf A sampai E).'
      : (reqMode === 'essay'
        ? 'Tipe soal: Uraian/Essay.'
        : (optionCount >= 2
          ? 'Tipe soal: Pilihan Ganda (pilih satu huruf dari opsi A sampai E).'
          : 'Tentukan apakah soal Pilihan Ganda atau Uraian dari isi soal.'));

    var depthHint = effort === 'low'
      ? 'Kedalaman penalaran: ringkas (1-2 langkah inti saja, hemat token).'
      : (effort === 'high'
        ? 'Kedalaman penalaran: mendalam (jabarkan langkah analisis, rumus/logika, dan verifikasi pengecoh).'
        : 'Kedalaman penalaran: sedang (jabarkan 2-4 langkah penalaran yang jelas dan terstruktur).');

    var textPrompt = forcedTypeHint + '\n' + depthHint + '\n' +
      (extracted.formattedText
        ? '\nSoal saat ini:\n' + extracted.formattedText
        : 'Baca soal beserta opsi langsung dari tangkapan gambar terlampir.');

    var endpoint = buildChatCompletionsUrl(config.baseUrl);
    var signature = endpoint + '|' + chosenModel + '|' + customDirective;
    var sessionState = await prepareSession(signature);

    var messages = [{ role: 'system', content: systemPrompt }];
    for (var i = 0; i < sessionState.turns.length; i++) {
      messages.push({ role: 'user', content: sessionState.turns[i].userText });
      messages.push({ role: 'assistant', content: sessionState.turns[i].assistantJson });
    }

    if (shouldUseVision && frames.length > 0) {
      var parts = [{ type: 'text', text: textPrompt }];
      for (var f = 0; f < frames.length; f++) {
        parts.push({ type: 'image_url', image_url: { url: frames[f] } });
      }
      messages.push({ role: 'user', content: parts });
    } else {
      messages.push({ role: 'user', content: textPrompt });
    }

    var maxTokens = effort === 'low' ? 650 : (effort === 'high' ? 2400 : 1250);
    var basePayload = {
      model: chosenModel,
      messages: messages,
      temperature: 0.1,
      max_tokens: maxTokens,
      user: sessionState.sessionId
    };

    try {
      var rootJson = await executeWithReasoningEffort(
        endpoint,
        apiKey,
        sessionState.sessionId,
        basePayload,
        chosenModel,
        effort
      );
      var usage = rootJson.usage || {};
      var promptTokens = Number(usage.prompt_tokens || 0);
      var cachedTokens = extractCachedTokenCount(usage);
      var msgObj = (rootJson.choices && rootJson.choices[0] && rootJson.choices[0].message) || {};
      var rawContent = String(msgObj.content || '').trim();
      var apiNativeReasoning = extractNativeReasoningField(msgObj);

      var parsed = parseAiContent(
        rawContent,
        apiNativeReasoning,
        optionCount >= 2 && reqMode !== 'essay',
        chosenModel,
        shouldUseVision,
        cachedTokens,
        promptTokens
      );

      if (parsed.success) {
        var compactUser = (shouldUseVision && !extracted.formattedText)
          ? forcedTypeHint + '\n[Soal bergambar sebelumnya]'
          : textPrompt;
        var compactAssistant = JSON.stringify({
          question_type: parsed.questionType,
          answer_option: parsed.answerOption,
          essay_answer: parsed.essayAnswer,
          short_explanation: parsed.explanation
        });
        await recordCompletedTurn(sessionState.sessionId, compactUser, compactAssistant, promptTokens, cachedTokens);
      }

      return parsed;
    } catch (err) {
      return {
        success: false,
        questionType: '',
        answerOption: '',
        essayAnswer: '',
        explanation: '',
        reasoning: '',
        usedModel: chosenModel,
        usedVision: shouldUseVision,
        cachedTokens: 0,
        promptTokens: 0,
        errorMessage: (err && err.message) || 'Gagal memanggil API model'
      };
    }
  }

  root.QuickNoteAiClient = {
    DEFAULT_SYSTEM_PROMPT: DEFAULT_SYSTEM_PROMPT,
    DEFAULT_CONFIG: DEFAULT_CONFIG,
    buildChatCompletionsUrl: buildChatCompletionsUrl,
    humanizeEssayPostProcess: humanizeEssayPostProcess,
    parseAiContent: parseAiContent,
    getSessionStatus: getSessionStatus,
    resetSessionCache: resetSessionCache,
    testConnection: testConnection,
    solveQuestion: solveQuestion
  };
})(typeof self !== 'undefined' ? self : window);
