(function (root) {
  'use strict';

  var NOISE_LINE_REGEX = new RegExp(
    '^(?:\\d{1,2}[:.]\\d{2}|tes\\s+kognitif.*|simulasi.*|tryout.*|soal\\s+\\d+.*|ragu-ragu|\\d+\\s+dari\\s+\\d+|sebelumnya|berikutnya|<\\s*sebelumnya.*|berikutnya\\s*>|simpan\\s*&\\s*lanjut|selesai|ragu|google\\s+formulir|google\\s+forms|kosongkan\\s+formulir|clear\\s+form|wajib\\s+diisi|required|\\*\\s*menunjukkan\\s+pertanyaan.*|\\*\\s*indicates\\s+required.*)$',
    'i'
  );
  var INLINE_OPTION_REGEX = /^([A-E])[\.\)\:\-]\s+(.+)$/;
  var INLINE_SPACE_OPTION_REGEX = /^([A-E])\s+([A-Z0-9"(\[].+)$/;
  var STANDALONE_LETTER_REGEX = /^([A-E])\.?$/;

  function cleanNoiseLines(rawText) {
    var lines = String(rawText || '').replace(/\r\n/g, '\n').split('\n');
    var kept = [];
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim().replace(/\s{2,}/g, ' ');
      if (!line) continue;
      if (/^<?\s*sebelumnya\s*>?\s*<?\s*berikutnya\s*>?$/i.test(line)) continue;
      if (NOISE_LINE_REGEX.test(line)) continue;
      kept.push(line);
    }
    return kept;
  }

  function joinWrapped(lines) {
    var out = '';
    for (var i = 0; i < lines.length; i++) {
      var piece = String(lines[i] || '').trim();
      if (!piece) continue;
      if (!out) {
        out = piece;
      } else if (out.endsWith('-')) {
        out = out.slice(0, -1) + piece;
      } else {
        out += ' ' + piece;
      }
    }
    return out.trim();
  }

  function parseOptionFromLine(line, currentLetters) {
    var m1 = INLINE_OPTION_REGEX.exec(line);
    if (m1) {
      return { letter: m1[1], body: m1[2].trim() };
    }
    var m2 = INLINE_SPACE_OPTION_REGEX.exec(line);
    if (m2) {
      var letter = m2[1];
      var rest = m2[2].trim();
      var lowerRest = rest.toLowerCase();
      var isPrepositionPhrase = letter === 'A' &&
        (lowerRest.startsWith('menyebabkan') ||
          lowerRest.startsWith('adalah') ||
          lowerRest.startsWith('dan ') ||
          lowerRest.startsWith('ke ') ||
          lowerRest.startsWith('di '));
      if (!isPrepositionPhrase && (currentLetters.length === 0 || currentLetters.indexOf(letter) === -1)) {
        return { letter: letter, body: rest };
      }
    }
    return null;
  }

  function buildFromParts(question, optionsMap, rawText, requestedMode) {
    var letters = ['A', 'B', 'C', 'D', 'E'];
    var options = [];
    for (var i = 0; i < letters.length; i++) {
      var k = letters[i];
      if (optionsMap[k]) {
        options.push(k + '. ' + optionsMap[k]);
      }
    }
    var isPg = options.length >= 2;
    var detectedType = isPg ? 'Pilihan Ganda' : 'Essay';
    var mode = String(requestedMode || 'auto').toLowerCase();
    var formatted = question;
    if (mode !== 'essay' && isPg) {
      formatted = (question ? question + '\n\n' : '') + options.join('\n');
    }
    return {
      detectedType: detectedType,
      question: question,
      options: options,
      optionsMap: optionsMap,
      formattedText: formatted.trim(),
      rawText: rawText || ''
    };
  }

  function parse(rawText, requestedMode) {
    var lines = cleanNoiseLines(rawText);
    var questionLines = [];
    var optionsMap = {};
    var order = [];
    var activeLetter = null;
    var activeBodyLines = [];

    function flushActiveOption() {
      if (activeLetter) {
        var joined = joinWrapped(activeBodyLines);
        if (joined) {
          optionsMap[activeLetter] = joined;
        }
        activeLetter = null;
        activeBodyLines = [];
      }
    }

    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      var standalone = STANDALONE_LETTER_REGEX.exec(line);
      if (standalone) {
        flushActiveOption();
        activeLetter = standalone[1];
        if (order.indexOf(activeLetter) === -1) order.push(activeLetter);
        continue;
      }

      var inlineOpt = parseOptionFromLine(line, order);
      if (inlineOpt) {
        flushActiveOption();
        activeLetter = inlineOpt.letter;
        if (order.indexOf(activeLetter) === -1) order.push(activeLetter);
        activeBodyLines.push(inlineOpt.body);
        continue;
      }

      if (activeLetter) {
        activeBodyLines.push(line);
      } else {
        questionLines.push(line);
      }
    }
    flushActiveOption();

    return buildFromParts(joinWrapped(questionLines), optionsMap, rawText, requestedMode);
  }

  function mergeQuestionText(first, second) {
    var a = String(first || '').trim();
    var b = String(second || '').trim();
    if (!a) return b;
    if (!b || a === b || a.indexOf(b) !== -1) return a;
    if (b.indexOf(a) !== -1) return b;

    var maxOverlap = Math.min(a.length, b.length, 160);
    for (var len = maxOverlap; len >= 18; len--) {
      if (a.endsWith(b.slice(0, len))) {
        return (a + b.slice(len)).trim();
      }
    }
    return a + ' ' + b;
  }

  function merge(first, second, requestedMode) {
    if (!first) return second;
    if (!second) return first;

    var mergedQuestion = mergeQuestionText(first.question, second.question);
    var mergedMap = {};
    var letters = ['A', 'B', 'C', 'D', 'E'];
    for (var i = 0; i < letters.length; i++) {
      var k = letters[i];
      var o1 = (first.optionsMap && first.optionsMap[k]) || '';
      var o2 = (second.optionsMap && second.optionsMap[k]) || '';
      var best = o2.length > o1.length ? o2 : o1;
      if (best) mergedMap[k] = best;
    }

    var combinedRaw = [first.rawText || '', second.rawText || '']
      .filter(Boolean)
      .join('\n---SCROLL---\n');

    return buildFromParts(mergedQuestion, mergedMap, combinedRaw, requestedMode);
  }

  function formatOutput(question, optionsText, includeOptions) {
    var q = String(question || '').trim();
    var opt = String(optionsText || '').trim();
    if (!includeOptions || !opt) return q;
    return q + '\n\n' + opt;
  }

  root.QuickNoteParser = {
    parse: parse,
    merge: merge,
    buildFromParts: buildFromParts,
    formatOutput: formatOutput
  };
})(typeof self !== 'undefined' ? self : window);
