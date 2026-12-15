import 'dart:collection';
import 'dart:math' as math;

class ParsedQuestion {
  const ParsedQuestion({
    required this.detectedType,
    required this.questionParagraphs,
    required this.optionsMap,
    required this.question,
    required this.options,
    required this.formattedText,
  });

  final String detectedType;
  final List<String> questionParagraphs;
  final Map<String, String> optionsMap;
  final String question;
  final List<String> options;
  final String formattedText;
}

class QuestionParser {
  // Explicit option prefix MUST have punctuation (., ), ], :) or parentheses (A) - NEVER bare "A menyebabkan..."
  static final RegExp _explicitOptionPrefixRegex = RegExp(
    r'^(?:\(([A-Ea-e])\)\s*|([A-Ea-e])[.\]:)]\s*)(.+)$',
  );
  static final RegExp _standaloneBadgePunctRegex = RegExp(r'^\(?([A-Ea-e])\)?[.\]:)]$');
  static final RegExp _standaloneBadgeUpperRegex = RegExp(r'^\(?([A-E])\)?$');
  static final RegExp _listItemStartRegex = RegExp(r'^(?:\(\d+\)|\d+[.)]|[-•])\s+');
  static final RegExp _standaloneTimerRegex = RegExp(r'^(?:[^\w\s]\s*)?\d{1,2}:\d{2}(?::\d{2})?$');
  static final RegExp _navTokenCleanupRegex = RegExp(
    r'^[<>«»←→‹›•\-_|\s]+|[<>«»←→‹›•\-_|\s]+$',
  );
  static final RegExp _navPhraseRegex = RegExp(
    r'^(?:sebelumnya|berikutnya|selanjutnya|ragu(?:-ragu)?|soal\s+\d+\s+(?:dari|/)\s+\d+(?:\s+\S?\s*ragu(?:-ragu)?)?|selesai|lewati|kembali|kirim(?:\s+jawaban)?|simpan(?:\s+jawaban)?|kumpulkan|lihat\s+pembahasan|pembahasan|tandai(?:\s+soal)?|sebelumnya\s+(?:berikutnya|selanjutnya|selesai)|(?:ragu(?:-ragu)?\s+)?(?:berikutnya|selanjutnya))$',
    caseSensitive: false,
  );

  static const String sampleMultipleChoiceRaw = '''
TES KOGNITIF C... 01:16
Berdasarkan informasi di atas, manakah
pernyataan di bawah ini yang BENAR?

A
Penurunan kualitas hidup
masyarakat menyebabkan demo
masyarakat terhadap penolakan
eksploitasi minyak bumi

B
Tidak adanya demo masyarakat
terhadap penolakan eksploitasi
minyak bumi di Provinsi A

C
Kesejahteraan masyarakat meningkat
pesat setelah adanya eksploitasi

D
Eksploitasi minyak bumi di Provinsi
A menyebabkan penurunan kualitas
hidup masyarakat setempat

E
Masyarakat tidak puas dengan
kesejahteraan hidup mereka
walaupun terjadi eksploitasi minyak
bumi di Provinsi A
< Sebelumnya Berikutnya >
''';

  static const String sampleEssayRaw = '''
Latihan Uraian - Soal 3
Jelaskan secara singkat perbedaan antara
respirasi aerob dan respirasi anaerob dilihat
dari kebutuhan oksigen dan jumlah ATP yang dihasilkan!
< Sebelumnya Berikutnya >
''';

  static bool _isNoiseLine(String line, {required bool isNearTop}) {
    final trimmed = line.trim();
    if (trimmed.isEmpty) return true;
    if (_standaloneTimerRegex.hasMatch(trimmed)) return true;

    if (isNearTop &&
        (trimmed.endsWith('...') ||
            trimmed.endsWith('…') ||
            RegExp(r'\b\d{1,2}:\d{2}\b').hasMatch(trimmed)) &&
        trimmed.length <= 36) {
      return true;
    }

    final cleanedNav = trimmed
        .replaceAll(_navTokenCleanupRegex, '')
        .replaceAll(RegExp(r'\s+'), ' ')
        .trim();
    if (cleanedNav.isEmpty) return true;
    return _navPhraseRegex.hasMatch(cleanedNav);
  }

  static ParsedQuestion parse(String rawText, {String requestedMode = 'auto'}) {
    final rawLines = rawText.split(RegExp(r'\r?\n'));
    // Group into paragraphs separated by blank lines while filtering UI noise
    final blocks = <List<String>>[];
    var currentBlock = <String>[];

    for (var idx = 0; idx < rawLines.length; idx++) {
      final line = rawLines[idx].trim();
      if (line.isEmpty) {
        if (currentBlock.isNotEmpty) {
          blocks.add(currentBlock);
          currentBlock = <String>[];
        }
        continue;
      }
      if (_isNoiseLine(line, isNearTop: idx <= 1)) {
        continue;
      }
      currentBlock.add(line);
    }
    if (currentBlock.isNotEmpty) {
      blocks.add(currentBlock);
    }

    if (blocks.isEmpty) {
      return ParsedQuestion(
        detectedType: requestedMode.toLowerCase() == 'pg' ? 'Pilihan Ganda' : 'Essay',
        questionParagraphs: const [],
        optionsMap: const {},
        question: '',
        options: const [],
        formattedText: '',
      );
    }

    final questionParagraphs = <String>[];
    final optionsMap = SplayTreeMap<String, String>();
    String? activeLetter;
    var foundAnyOption = false;

    for (final block in blocks) {
      // Split within a block when explicit option prefixes or standalone badges appear
      var i = 0;
      var paragraphBuffer = <String>[];

      void flushBuffer() {
        if (paragraphBuffer.isEmpty) return;
        final joined = _joinWrappedLines(paragraphBuffer);
        paragraphBuffer = <String>[];
        if (joined.isEmpty) return;
        if (!foundAnyOption) {
          questionParagraphs.add(joined);
        } else if (activeLetter != null) {
          final prev = optionsMap[activeLetter];
          optionsMap[activeLetter] = prev == null || prev.isEmpty ? joined : '$prev $joined';
        }
      }

      while (i < block.length) {
        final line = block[i];
        final standalone = _matchStandaloneBadge(line);
        if (standalone != null &&
            i + 1 < block.length &&
            _isExpectedOptionLetter(standalone, optionsMap.keys.toList())) {
          flushBuffer();
          foundAnyOption = true;
          activeLetter = standalone;
          i++;
          paragraphBuffer.add(block[i]);
          i++;
          continue;
        }

        final explicit = _matchExplicitOption(line);
        if (explicit != null &&
            _isExpectedOptionLetter(explicit.letter, optionsMap.keys.toList())) {
          flushBuffer();
          foundAnyOption = true;
          activeLetter = explicit.letter;
          paragraphBuffer.add(explicit.text);
          i++;
          continue;
        }

        if (!foundAnyOption && _listItemStartRegex.hasMatch(line)) {
          flushBuffer();
        }
        paragraphBuffer.add(line);
        i++;
      }
      flushBuffer();
    }

    return _buildParsedResult(
      questionParagraphs: questionParagraphs,
      optionsMap: optionsMap,
      requestedMode: requestedMode,
    );
  }

  static ParsedQuestion merge(
    ParsedQuestion previous,
    ParsedQuestion next, {
    String requestedMode = 'auto',
  }) {
    final mergedOptions = SplayTreeMap<String, String>();
    for (final entry in previous.optionsMap.entries) {
      if (entry.value.trim().isNotEmpty) {
        mergedOptions[entry.key] = entry.value.trim();
      }
    }
    for (final entry in next.optionsMap.entries) {
      final incoming = entry.value.trim();
      if (incoming.isEmpty) continue;
      final existing = mergedOptions[entry.key];
      mergedOptions[entry.key] =
          existing == null ? incoming : _mergeOverlappingText(existing, incoming);
    }

    final mergedParagraphs = <String>[];
    for (final p in previous.questionParagraphs) {
      _addOrMergeParagraph(mergedParagraphs, p);
    }
    for (final p in next.questionParagraphs) {
      _addOrMergeParagraph(mergedParagraphs, p);
    }

    if (mergedOptions.isNotEmpty) {
      final normOpts = mergedOptions.values.map(_normalizeForCompare).toList();
      mergedParagraphs.removeWhere((p) {
        final normP = _normalizeForCompare(p);
        return normP.length >= 10 && normOpts.any((opt) => opt.contains(normP));
      });
    }

    return _buildParsedResult(
      questionParagraphs: mergedParagraphs,
      optionsMap: mergedOptions,
      requestedMode: requestedMode,
    );
  }

  static ParsedQuestion _buildParsedResult({
    required List<String> questionParagraphs,
    required Map<String, String> optionsMap,
    required String requestedMode,
  }) {
    final normalizedMode = requestedMode.toLowerCase();
    final hasValidPg =
        optionsMap.length >= 2 || (optionsMap.length == 1 && normalizedMode == 'pg');
    final detectedType = hasValidPg ? 'Pilihan Ganda' : 'Essay';

    final finalQuestion = _formatQuestionParagraphs(questionParagraphs);
    final formattedOptions = hasValidPg
        ? optionsMap.entries.map((e) => '${e.key}. ${e.value}').toList()
        : <String>[];

    final usePgOutput = switch (normalizedMode) {
      'essay' => false,
      'pg' => formattedOptions.isNotEmpty,
      _ => hasValidPg,
    };

    final formattedText = formatOutput(
      question: finalQuestion,
      optionsText: formattedOptions.join('\n'),
      includeOptions: usePgOutput && formattedOptions.isNotEmpty,
    );

    return ParsedQuestion(
      detectedType: detectedType,
      questionParagraphs: questionParagraphs,
      optionsMap: Map.unmodifiable(optionsMap),
      question: finalQuestion,
      options: formattedOptions,
      formattedText: formattedText,
    );
  }

  static String formatOutput({
    required String question,
    required String optionsText,
    required bool includeOptions,
  }) {
    final trimmedQuestion = question.trim();
    final trimmedOptions = optionsText.trim();
    if (!includeOptions || trimmedOptions.isEmpty) {
      return trimmedQuestion;
    }
    if (trimmedQuestion.isEmpty) {
      return trimmedOptions;
    }
    return '$trimmedQuestion\n\n$trimmedOptions';
  }

  static String _joinWrappedLines(List<String> lines) {
    final buffer = StringBuffer();
    for (final raw in lines) {
      final t = raw.trim();
      if (t.isEmpty) continue;
      final current = buffer.toString();
      if (current.isEmpty) {
        buffer.write(t);
      } else if (current.endsWith('-') &&
          current.length > 1 &&
          RegExp(r'[A-Za-z]').hasMatch(current[current.length - 2])) {
        buffer.write(t);
      } else {
        buffer.write(' ');
        buffer.write(t);
      }
    }
    return buffer.toString().replaceAll(RegExp(r'\s+'), ' ').trim();
  }

  static String _formatQuestionParagraphs(List<String> paragraphs) {
    if (paragraphs.isEmpty) return '';
    final buffer = StringBuffer();
    for (final p in paragraphs) {
      final trimmed = p.trim();
      if (trimmed.isEmpty) continue;
      if (buffer.isEmpty) {
        buffer.write(trimmed);
      } else if (_listItemStartRegex.hasMatch(trimmed)) {
        buffer.write('\n');
        buffer.write(trimmed);
      } else {
        buffer.write('\n\n');
        buffer.write(trimmed);
      }
    }
    return buffer.toString().trim();
  }

  static String? _matchStandaloneBadge(String line) {
    final punct = _standaloneBadgePunctRegex.firstMatch(line);
    if (punct != null) return punct.group(1)!.toUpperCase();
    final upper = _standaloneBadgeUpperRegex.firstMatch(line);
    if (upper != null) return upper.group(1)!.toUpperCase();
    return null;
  }

  static ({String letter, String text})? _matchExplicitOption(String line) {
    final match = _explicitOptionPrefixRegex.firstMatch(line);
    if (match == null) return null;
    final letter = (match.group(1) ?? match.group(2))!.toUpperCase();
    final body = match.group(3)!.trim();
    if (body.isEmpty) return null;
    return (letter: letter, text: body);
  }

  static bool _isExpectedOptionLetter(String letter, List<String> existingKeys) {
    final code = letter.codeUnitAt(0);
    if (code < 'A'.codeUnitAt(0) || code > 'E'.codeUnitAt(0)) return false;
    if (existingKeys.isEmpty) {
      // Allow starting at A..D in case top options were scrolled off screen
      return code >= 'A'.codeUnitAt(0) && code <= 'D'.codeUnitAt(0);
    }
    final prevCode = existingKeys.last.codeUnitAt(0);
    return code > prevCode && (code - prevCode) <= 2;
  }

  static void _addOrMergeParagraph(List<String> target, String candidateRaw) {
    final candidate = candidateRaw.trim();
    if (candidate.isEmpty) return;
    final normCand = _normalizeForCompare(candidate);
    if (normCand.isEmpty) return;

    for (var i = 0; i < target.length; i++) {
      final normExisting = _normalizeForCompare(target[i]);
      if (normExisting.contains(normCand)) return;
      if (normCand.contains(normExisting)) {
        target[i] = candidate;
        return;
      }
    }

    if (target.isNotEmpty) {
      final stitched = _tryStitchOverlap(target.last, candidate);
      if (stitched != null) {
        target[target.length - 1] = stitched;
        return;
      }
    }

    target.add(candidate);
  }

  static String _mergeOverlappingText(String first, String second) {
    final normFirst = _normalizeForCompare(first);
    final normSecond = _normalizeForCompare(second);
    if (normFirst.contains(normSecond)) return first;
    if (normSecond.contains(normFirst)) return second;
    final stitchedAB = _tryStitchOverlap(first, second);
    if (stitchedAB != null) return stitchedAB;
    final stitchedBA = _tryStitchOverlap(second, first);
    if (stitchedBA != null) return stitchedBA;
    return second.length >= first.length ? second : first;
  }

  static String? _tryStitchOverlap(String a, String b) {
    final wordsA = a.split(RegExp(r'\s+')).where((w) => w.isNotEmpty).toList();
    final wordsB = b.split(RegExp(r'\s+')).where((w) => w.isNotEmpty).toList();
    final maxK = math.min(wordsA.length, wordsB.length);
    for (var k = maxK; k >= 3; k--) {
      final suffixA = wordsA.sublist(wordsA.length - k).map(_normalizeForCompare).join(' ');
      final prefixB = wordsB.sublist(0, k).map(_normalizeForCompare).join(' ');
      if (suffixA.length >= 12 && suffixA == prefixB) {
        final restB = wordsB.sublist(k).join(' ');
        return restB.isEmpty ? a : '$a $restB';
      }
    }
    return null;
  }

  static String _normalizeForCompare(String text) {
    return text.toLowerCase().replaceAll(RegExp(r'[^a-z0-9]+'), ' ').trim();
  }
}
