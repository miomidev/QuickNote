import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:quicknote/main.dart';
import 'package:quicknote/models/capture_record.dart';
import 'package:quicknote/services/question_parser.dart';
import 'package:quicknote/theme/quicknote_theme.dart';

class _MockNativeState {
  String themeMode = 'light';
  String lastClipboardText = '';
  bool activated = true;
  String activationSubject = 'TIM-RBS';
  bool serviceRunning = false;
  bool accGranted = false;
  bool failHistoryOnce = false;
  Map<String, dynamic> aiCfg = {
    'baseUrl': 'https://openrouter.ai/api/v1',
    'apiKey': '',
    'textModel': 'deepseek/deepseek-chat',
    'visionModel': 'google/gemini-2.5-flash',
    'visionRouting': 'hybrid',
    'actionMode': 'ask_ai',
    'systemPrompt': AiSettingsModel.defaultSystemPrompt,
    'reasoningEffort': 'medium',
  };
  Map<String, dynamic> sessionStatus = {
    'hasActiveSession': true,
    'sessionId': 'qn_testsession30m',
    'turnCount': 3,
    'remainingMinutes': 28,
    'cachedTokens': 840,
    'promptTokens': 1250,
  };
  List<Map<String, dynamic>> history = [
    {
      'id': '1700000001',
      'timestamp': DateTime(2026, 12, 15, 14, 30).millisecondsSinceEpoch,
      'requestedMode': 'auto',
      'detectedType': 'Pilihan Ganda',
      'question': 'Berdasarkan informasi di atas, manakah pernyataan di bawah ini yang BENAR?',
      'options': [
        'A. Penurunan kualitas hidup masyarakat menyebabkan demo',
        'B. Tidak adanya demo masyarakat terhadap penolakan eksploitasi',
        'C. Kesejahteraan masyarakat meningkat pesat',
        'D. Eksploitasi minyak bumi di Provinsi A menyebabkan penurunan kualitas hidup masyarakat setempat',
        'E. Masyarakat tidak puas dengan kesejahteraan hidup mereka',
      ],
      'formattedText':
          'Berdasarkan informasi di atas, manakah pernyataan di bawah ini yang BENAR?\n\n'
          'A. Penurunan kualitas hidup masyarakat menyebabkan demo\n'
          'B. Tidak adanya demo masyarakat terhadap penolakan eksploitasi\n'
          'C. Kesejahteraan masyarakat meningkat pesat\n'
          'D. Eksploitasi minyak bumi di Provinsi A menyebabkan penurunan kualitas hidup masyarakat setempat\n'
          'E. Masyarakat tidak puas dengan kesejahteraan hidup mereka',
      'rawText': QuestionParser.sampleMultipleChoiceRaw,
      'flagSecureBlocked': false,
      'copied': true,
      'aiAnswer': 'D: Teks menyatakan eksploitasi di Provinsi A menurunkan kualitas hidup warga.',
      'aiReasoning':
          'Langkah 1: Identifikasi premis utama mengenai dampak eksploitasi minyak bumi di Provinsi A.\n'
          'Langkah 2: Evaluasi opsi A, B, dan C yang bertentangan langsung dengan fakta penurunan kualitas hidup.\n'
          'Langkah 3: Verifikasi opsi D yang merangkum hubungan sebab-akibat secara akurat sesuai bacaan.\n'
          'Langkah 4: Eliminasi opsi E karena menyimpulkan ketidakpuasan di luar konteks kalimat utama.\n'
          'Kesimpulan akhir: Opsi D adalah satu-satunya pernyataan yang konsisten dengan teks.',
      'cachedTokens': 420,
      'promptTokens': 610,
      'autoActionStatus': 'Opsi D dipilih otomatis',
    },
  ];
}

_MockNativeState _setupMockOverlayChannel({_MockNativeState? initial}) {
  final state = initial ?? _MockNativeState();
  const channel = MethodChannel('com.example.quicknote/overlay');
  const eventsMethod = MethodChannel('com.example.quicknote/events');
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(eventsMethod, (call) async => null);

  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(SystemChannels.platform, (call) async {
    if (call.method == 'Clipboard.setData') {
      final args = call.arguments as Map?;
      state.lastClipboardText = (args?['text'] as String?) ?? '';
      return null;
    }
    if (call.method == 'Clipboard.getData') {
      return <String, dynamic>{'text': state.lastClipboardText};
    }
    return null;
  });

  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(channel, (call) async {
    switch (call.method) {
      case 'getThemeMode':
        return state.themeMode;
      case 'setThemeMode':
        state.themeMode = (call.arguments as Map)['mode'] as String;
        return true;
      case 'getStatus':
        return {
          'overlayGranted': state.accGranted,
          'accessibilityGranted': state.accGranted,
          'notificationGranted': true,
          'mediaProjectionReady': state.accGranted,
          'serviceRunning': state.serviceRunning,
          'mode': 'auto',
          'actionMode': state.aiCfg['actionMode'],
          'apiKeyConfigured': (state.aiCfg['apiKey'] as String).isNotEmpty,
          'appVersion': '1.1',
        };
      case 'getAiConfig':
        return state.aiCfg;
      case 'saveAiConfig':
        state.aiCfg = Map<String, dynamic>.from(call.arguments as Map);
        return true;
      case 'testAiConnection':
        final map = Map<String, dynamic>.from(call.arguments as Map);
        final key = (map['apiKey'] as String?) ?? '';
        if (key.isEmpty) {
          return {'success': false, 'message': 'Kunci API masih kosong'};
        }
        return {'success': true, 'message': 'Terhubung ke ${map['textModel']}'};
      case 'startFloatingService':
        if (!state.accGranted) return false;
        state.serviceRunning = true;
        return true;
      case 'stopFloatingService':
        state.serviceRunning = false;
        return true;
      case 'setExtractionMode':
        return true;
      case 'requestAccessibilityPermission':
        state.accGranted = true;
        return true;
      case 'clearHistory':
        state.history = [];
        return true;
      case 'getHistory':
        if (state.failHistoryOnce) {
          state.failHistoryOnce = false;
          throw PlatformException(code: 'IO_ERR', message: 'Simulasi galat baca penyimpanan');
        }
        return jsonEncode(state.history);
      case 'getSessionCacheStatus':
        return state.sessionStatus;
      case 'resetSessionCache':
        state.sessionStatus = {
          'hasActiveSession': false,
          'sessionId': 'qn_freshsession',
          'turnCount': 0,
          'remainingMinutes': 0,
          'cachedTokens': 0,
          'promptTokens': 0,
        };
        return state.sessionStatus;
      case 'getActivationStatus':
        return {
          'activated': state.activated,
          'subject': state.activationSubject,
          'issuedAt': 1797330000,
          'expiresAt': 0,
          'error': '',
        };
      case 'activateToken':
        final raw = ((call.arguments as Map?)?['token'] as String? ?? '').trim();
        if (raw == 'QN1.VALID_TIM_RBS.SIG') {
          state.activated = true;
          state.activationSubject = 'TIM-RBS';
          return {
            'activated': true,
            'subject': 'TIM-RBS',
            'issuedAt': 1797330000,
            'expiresAt': 0,
            'error': '',
          };
        }
        return {
          'activated': false,
          'subject': '',
          'issuedAt': 0,
          'expiresAt': 0,
          'error': 'Token aktivasi ditolak atau bukan dari pemilik aplikasi.',
        };
      case 'deactivateToken':
        state.activated = false;
        state.serviceRunning = false;
        return {
          'activated': false,
          'subject': '',
          'issuedAt': 0,
          'expiresAt': 0,
          'error': '',
        };
      default:
        return null;
    }
  });
  return state;
}

Future<void> _clearSnacks(WidgetTester tester) async {
  ScaffoldMessenger.of(tester.element(find.byType(Scaffold))).clearSnackBars();
  await tester.pumpAndSettle();
}

Future<void> _scrollInList(
  WidgetTester tester,
  Key listKey,
  Finder target,
) async {
  final scrollable = find
      .descendant(
        of: find.byKey(listKey),
        matching: find.byType(Scrollable),
      )
      .first;
  if (target.evaluate().isEmpty) {
    final state = tester.state<ScrollableState>(scrollable);
    if (state.position.pixels > 0) {
      state.position.jumpTo(0);
      await tester.pumpAndSettle();
    }
  }
  if (target.evaluate().isEmpty) {
    await tester.scrollUntilVisible(
      target,
      160,
      scrollable: scrollable,
    );
  }
  await tester.ensureVisible(target);
  await tester.pumpAndSettle();
}

void main() {
  group('QuestionParser', () {
    test('cleans wrapped lines, strips Bimbel RBS header/footer, and preserves "A menyebabkan"', () {
      final parsed = QuestionParser.parse(
        QuestionParser.sampleMultipleChoiceRaw,
        requestedMode: 'auto',
      );

      expect(parsed.detectedType, 'Pilihan Ganda');
      expect(parsed.options.length, 5);
      expect(
        parsed.question,
        'Berdasarkan informasi di atas, manakah pernyataan di bawah ini yang BENAR?',
      );
      expect(
        parsed.options[0],
        'A. Penurunan kualitas hidup masyarakat menyebabkan demo masyarakat terhadap penolakan eksploitasi minyak bumi',
      );
      expect(
        parsed.options[3],
        'D. Eksploitasi minyak bumi di Provinsi A menyebabkan penurunan kualitas hidup masyarakat setempat',
      );
      expect(parsed.formattedText, isNot(contains('TES KOGNITIF')));
      expect(parsed.formattedText, isNot(contains('Sebelumnya')));
      expect(parsed.formattedText, isNot(contains('Berikutnya')));
    });

    test('detects essay and joins wrapped lines cleanly', () {
      final parsed = QuestionParser.parse(
        QuestionParser.sampleEssayRaw,
        requestedMode: 'auto',
      );

      expect(parsed.detectedType, 'Essay');
      expect(parsed.options, isEmpty);
      expect(
        parsed.formattedText,
        contains('perbedaan antara respirasi aerob dan respirasi anaerob dilihat dari'),
      );
      expect(parsed.formattedText, isNot(contains('Sebelumnya')));
    });

    test('merges multi-scroll scans without duplicating overlapping question or options', () {
      const topScreenRaw = '''
TES KOGNITIF C... 01:16
Eksploitasi minyak bumi di Provinsi A memicu perdebatan panjang mengenai dampak sosial dan ekonomi warga sekitar.

Berdasarkan informasi di atas, manakah pernyataan di bawah ini yang BENAR?

A. Penurunan kualitas hidup masyarakat menyebabkan demo masyarakat terhadap penolakan eksploitasi minyak bumi
B. Tidak adanya demo masyarakat terhadap penolakan
''';

      const bottomScreenRaw = '''
TES KOGNITIF C... 01:14
pernyataan di bawah ini yang BENAR?

B. Tidak adanya demo masyarakat terhadap penolakan eksploitasi minyak bumi di Provinsi A
C. Kesejahteraan masyarakat meningkat pesat setelah adanya eksploitasi
D. Eksploitasi minyak bumi di Provinsi A menyebabkan penurunan kualitas hidup masyarakat setempat
E. Masyarakat tidak puas dengan kesejahteraan hidup mereka walaupun terjadi eksploitasi minyak bumi di Provinsi A
< Sebelumnya Berikutnya >
''';

      final first = QuestionParser.parse(topScreenRaw);
      final second = QuestionParser.parse(bottomScreenRaw);
      final merged = QuestionParser.merge(first, second);

      expect(merged.detectedType, 'Pilihan Ganda');
      expect(merged.options.length, 5);
      expect(merged.question, contains('Eksploitasi minyak bumi di Provinsi A memicu perdebatan'));
      expect(
        'pernyataan di bawah ini yang BENAR?'.allMatches(merged.question).length,
        1,
      );
      expect(
        merged.options[1],
        'B. Tidak adanya demo masyarakat terhadap penolakan eksploitasi minyak bumi di Provinsi A',
      );
      expect(merged.options[4], startsWith('E. Masyarakat tidak puas'));
    });

    test('essay requestedMode copies question only even when options exist', () {
      final parsed = QuestionParser.parse(
        QuestionParser.sampleMultipleChoiceRaw,
        requestedMode: 'essay',
      );

      expect(parsed.detectedType, 'Pilihan Ganda');
      expect(parsed.formattedText, isNot(contains('A. Penurunan')));
      expect(parsed.formattedText, contains('manakah pernyataan di bawah ini yang BENAR?'));
    });
  });

  group('QuickNoteApp UI, Theme, Breakpoints, and Full Element Click-Through', () {
    late _MockNativeState mockState;

    setUp(() {
      mockState = _setupMockOverlayChannel();
    });

    testWidgets('exercises every interactive control across Lembar, Arsip, Setelan, and Light/Dark themes on mobile', (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      await tester.pumpWidget(const QuickNoteApp());
      await tester.pumpAndSettle();

      expect(find.byType(NavigationBar), findsOneWidget);
      expect(find.byType(NavigationRail), findsNothing);
      expect(find.text('QuickNote'), findsOneWidget);

      // 1. Theme toggle: Light -> Dark -> Light
      await tester.tap(find.byTooltip('Tema malam gelap'));
      await tester.pumpAndSettle();
      expect(
        tester.widget<Scaffold>(find.byType(Scaffold)).backgroundColor,
        QuickNotePalette.dark.canvas,
      );

      await tester.tap(find.byTooltip('Tema kertas terang'));
      await tester.pumpAndSettle();
      expect(
        tester.widget<Scaffold>(find.byType(Scaffold)).backgroundColor,
        QuickNotePalette.light.canvas,
      );

      // 2. Accessibility banner button ('Buka Izin') & missing API key CTA ('Isi Kunci')
      expect(find.text('Buka Izin'), findsOneWidget);
      await tester.tap(find.text('Buka Izin'));
      await tester.pumpAndSettle();
      expect(mockState.accGranted, isTrue);

      expect(find.text('Isi Kunci'), findsOneWidget);
      await tester.tap(find.text('Isi Kunci'));
      await tester.pumpAndSettle();
      expect(find.text('Izin Layanan Android'), findsOneWidget);

      // Return to Lembar tab via bottom NavigationBar
      await tester.tap(find.text('Lembar'));
      await tester.pumpAndSettle();

      // 3. Action mode & detection mode segments
      await tester.tap(find.text('Salin Teks'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Isi Otomatis'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Tanya AI'));
      await tester.pumpAndSettle();

      await tester.tap(find.text('PG'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Deteksi Otomatis'));
      await tester.pumpAndSettle();

      // 4. Toggle floating QN badge on and off
      await tester.tap(find.text('Tampilkan Lencana QN'));
      await tester.pumpAndSettle();
      expect(find.text('Sembunyikan Lencana QN'), findsOneWidget);
      expect(find.text('Lencana tampil'), findsOneWidget);
      await _clearSnacks(tester);

      await tester.tap(find.text('Sembunyikan Lencana QN'));
      await tester.pumpAndSettle();
      expect(find.text('Tampilkan Lencana QN'), findsOneWidget);
      await _clearSnacks(tester);

      // 5. Arsip tab: verify reasoning display, cache token badge, expand/collapse, copy, open in Lembar, clear -> empty state
      await tester.tap(find.text('Arsip'));
      await tester.pumpAndSettle();
      expect(find.text('Arsip Tangkapan'), findsOneWidget);
      expect(find.text('Penalaran Model'), findsOneWidget);
      expect(find.text('Cache hemat 420 token'), findsOneWidget);

      // Expand & collapse full reasoning
      await _scrollInList(tester, const Key('archive_list'), find.text('Lihat penalaran lengkap'));
      await tester.tap(find.text('Lihat penalaran lengkap'));
      await tester.pumpAndSettle();
      expect(find.text('Ringkas penalaran'), findsOneWidget);

      await _scrollInList(tester, const Key('archive_list'), find.text('Ringkas penalaran'));
      await tester.tap(find.text('Ringkas penalaran'));
      await tester.pumpAndSettle();
      expect(find.text('Lihat penalaran lengkap'), findsOneWidget);

      // Copy reasoning & copy question
      await _scrollInList(tester, const Key('archive_list'), find.text('Salin Penalaran'));
      await tester.tap(find.text('Salin Penalaran'));
      await tester.pumpAndSettle();
      expect(find.text('Penalaran soal disalin ke papan klip.'), findsOneWidget);
      expect(mockState.lastClipboardText, contains('Langkah 1:'));
      await _clearSnacks(tester);

      await _scrollInList(tester, const Key('archive_list'), find.text('Salin Soal'));
      await tester.tap(find.text('Salin Soal'));
      await tester.pumpAndSettle();
      expect(find.text('Teks arsip disalin ke papan klip.'), findsOneWidget);
      expect(mockState.lastClipboardText, contains('D. Eksploitasi minyak bumi'));
      await _clearSnacks(tester);

      // 'Buka di Lembar' loads archived question into Lembar editor
      await _scrollInList(tester, const Key('archive_list'), find.text('Buka di Lembar'));
      await tester.tap(find.text('Buka di Lembar'));
      await tester.pumpAndSettle();
      await _scrollInList(tester, const Key('sheet_list'), find.text('Teks Pertanyaan atau Catatan'));
      expect(find.textContaining('manakah pernyataan di bawah ini'), findsWidgets);

      // Clear sheet & test empty form validation + raw OCR importer samples
      await _scrollInList(tester, const Key('sheet_list'), find.text('Kosongkan Lembar'));
      await tester.tap(find.text('Kosongkan Lembar'));
      await tester.pumpAndSettle();
      await _clearSnacks(tester);

      await _scrollInList(tester, const Key('sheet_list'), find.text('Salin Soal & Pilihan'));
      await tester.tap(find.text('Salin Soal & Pilihan'));
      await tester.pumpAndSettle();
      expect(find.text('Tulis atau muat teks pertanyaan terlebih dahulu.'), findsOneWidget);
      await _clearSnacks(tester);

      await _scrollInList(
        tester,
        const Key('sheet_list'),
        find.text('Uji pengurai dari teks OCR mentah'),
      );
      await tester.tap(find.text('Uji pengurai dari teks OCR mentah'));
      await tester.pumpAndSettle();

      await _scrollInList(tester, const Key('sheet_list'), find.text('Pisahkan Soal & Opsi'));
      await tester.tap(find.text('Pisahkan Soal & Opsi'));
      await tester.pumpAndSettle();
      expect(
        find.text('Tempel teks mentah atau muat salah satu sampel terlebih dahulu.'),
        findsOneWidget,
      );
      await _clearSnacks(tester);

      await _scrollInList(tester, const Key('sheet_list'), find.text('Muat Sampel PG'));
      await tester.tap(find.text('Muat Sampel PG'));
      await tester.pumpAndSettle();
      await _clearSnacks(tester);

      await _scrollInList(tester, const Key('sheet_list'), find.text('Muat Sampel Uraian'));
      await tester.tap(find.text('Muat Sampel Uraian'));
      await tester.pumpAndSettle();
      await _clearSnacks(tester);

      await _scrollInList(tester, const Key('sheet_list'), find.text('Salin Teks Pertanyaan'));
      expect(find.text('Salin Teks Pertanyaan'), findsOneWidget);
      await tester.tap(find.text('Salin Teks Pertanyaan'));
      await tester.pumpAndSettle();
      expect(find.text('Teks pertanyaan disalin ke papan klip.'), findsOneWidget);
      await _clearSnacks(tester);

      // Return to Arsip, clear archive -> verify Empty State & 'Buka Lembar Utama'
      await tester.tap(find.text('Arsip'));
      await tester.pumpAndSettle();
      await _scrollInList(
        tester,
        const Key('archive_list'),
        find.text('Kosongkan Arsip'),
      );
      await tester.tap(find.text('Kosongkan Arsip'));
      await tester.pumpAndSettle();
      expect(find.text('Arsip catatan masih kosong'), findsOneWidget);
      await _clearSnacks(tester);

      await tester.tap(find.text('Buka Lembar Utama'));
      await tester.pumpAndSettle();
      await _scrollInList(
        tester,
        const Key('sheet_list'),
        find.text('Lembar Catatan'),
      );
      expect(find.text('Lembar Catatan'), findsOneWidget);

      // 6. Setelan tab: 30-minute session cache reset, provider presets, API key toggle,
      //    vision routing, reasoning effort (Rendah/Sedang/Tinggi), custom system prompt + reset default, test & save
      await tester.tap(find.text('Setelan'));
      await tester.pumpAndSettle();
      await _scrollInList(tester, const Key('settings_list'), find.text('Mulai Sesi Baru'));
      expect(
        find.text('Sesi aktif (3 soal · reset otomatis dalam 28 menit)'),
        findsOneWidget,
      );
      expect(
        find.text('Token terhemat dari cache penyedia: 840 dari 1250 token input.'),
        findsOneWidget,
      );

      await tester.tap(find.text('Mulai Sesi Baru'));
      await tester.pumpAndSettle();
      expect(find.text('Belum ada sesi aktif'), findsOneWidget);
      await _clearSnacks(tester);

      await _scrollInList(
        tester,
        const Key('settings_list'),
        find.text('OpenRouter (DeepSeek + Qwen-VL)'),
      );
      await tester.tap(find.text('OpenRouter (DeepSeek + Qwen-VL)'));
      await tester.pumpAndSettle();
      await _clearSnacks(tester);

      await _scrollInList(
        tester,
        const Key('settings_list'),
        find.byTooltip('Tampilkan kunci API'),
      );
      await tester.tap(find.byTooltip('Tampilkan kunci API'));
      await tester.pumpAndSettle();
      expect(find.byTooltip('Sembunyikan kunci API'), findsOneWidget);

      // Vision routing segments
      await _scrollInList(tester, const Key('settings_list'), find.text('Selalu Gambar'));
      await tester.tap(find.text('Selalu Gambar'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Hanya Teks'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Otomatis'));
      await tester.pumpAndSettle();

      // Reasoning effort segments: Rendah -> Tinggi -> Sedang -> Tinggi
      await _scrollInList(tester, const Key('settings_list'), find.text('Rendah'));
      await tester.tap(find.text('Rendah'));
      await tester.pumpAndSettle();
      expect(find.textContaining('Rendah (low):'), findsOneWidget);

      await tester.tap(find.text('Tinggi'));
      await tester.pumpAndSettle();
      expect(find.textContaining('Tinggi (high):'), findsOneWidget);

      await tester.tap(find.text('Sedang'));
      await tester.pumpAndSettle();
      expect(find.textContaining('Sedang (medium):'), findsOneWidget);

      await tester.tap(find.text('Tinggi'));
      await tester.pumpAndSettle();

      // System prompt edit & restore default
      await _scrollInList(
        tester,
        const Key('settings_list'),
        find.byKey(const Key('system_prompt_field')),
      );
      await tester.enterText(
        find.byKey(const Key('system_prompt_field')),
        'Gunakan bahasa Indonesia baku dan cantumkan rumus inti.',
      );
      await tester.pumpAndSettle();

      await _scrollInList(
        tester,
        const Key('settings_list'),
        find.text('Kembalikan Instruksi Bawaan'),
      );
      await tester.tap(find.text('Kembalikan Instruksi Bawaan'));
      await tester.pumpAndSettle();
      final restoredPromptField = tester.widget<TextField>(
        find.byKey(const Key('system_prompt_field')),
      );
      expect(restoredPromptField.controller?.text, AiSettingsModel.defaultSystemPrompt);
      await _clearSnacks(tester);

      // Enter custom system prompt again, test API connection (empty -> fail, filled -> pass), and save
      await tester.enterText(
        find.byKey(const Key('system_prompt_field')),
        'Fokus pada analisis konsep fisika dan matematika secara ringkas.',
      );
      await tester.pumpAndSettle();

      await _scrollInList(tester, const Key('settings_list'), find.text('Uji Sambungan API'));
      await tester.tap(find.text('Uji Sambungan API'));
      await tester.pumpAndSettle();
      expect(find.text('Kunci API masih kosong'), findsOneWidget);

      await _scrollInList(
        tester,
        const Key('settings_list'),
        find.byTooltip('Sembunyikan kunci API'),
      );
      final apiKeyField = find.ancestor(
        of: find.byTooltip('Sembunyikan kunci API'),
        matching: find.byType(TextField),
      );
      await tester.enterText(apiKeyField, 'sk-or-v1-testkey');
      await tester.pumpAndSettle();

      await _scrollInList(tester, const Key('settings_list'), find.text('Uji Sambungan API'));
      await tester.tap(find.text('Uji Sambungan API'));
      await tester.pumpAndSettle();
      expect(find.textContaining('Terhubung ke'), findsOneWidget);

      await _scrollInList(tester, const Key('settings_list'), find.text('Simpan Setelan'));
      await tester.tap(find.text('Simpan Setelan'));
      await tester.pumpAndSettle();
      await _clearSnacks(tester);

      expect(mockState.aiCfg['reasoningEffort'], 'high');
      expect(
        mockState.aiCfg['systemPrompt'],
        'Fokus pada analisis konsep fisika dan matematika secara ringkas.',
      );

      // Lock & re-test Activation Gate end-to-end
      await _scrollInList(tester, const Key('settings_list'), find.text('Kunci & Ganti Token'));
      await tester.tap(find.text('Kunci & Ganti Token'));
      await tester.pumpAndSettle();
      await _clearSnacks(tester);
      expect(find.text('Aktivasi QuickNote'), findsOneWidget);
      expect(find.byType(NavigationBar), findsNothing);
    });

    testWidgets('blocks workspace behind Activation Gate until valid token is entered and allows theme switching on lock screen', (tester) async {
      final lockedState = _MockNativeState()
        ..activated = false
        ..lastClipboardText = 'QN1.VALID_TIM_RBS.SIG';
      _setupMockOverlayChannel(initial: lockedState);

      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      await tester.pumpWidget(const QuickNoteApp());
      await tester.pumpAndSettle();

      expect(find.text('Aktivasi QuickNote'), findsOneWidget);
      expect(find.text('Terkunci'), findsOneWidget);
      expect(find.byType(NavigationBar), findsNothing);
      expect(find.text('Lembar Catatan'), findsNothing);

      // Theme toggle works even while locked
      await tester.tap(find.byTooltip('Tema malam gelap'));
      await tester.pumpAndSettle();
      expect(
        tester.widget<Scaffold>(find.byType(Scaffold)).backgroundColor,
        QuickNotePalette.dark.canvas,
      );
      await tester.tap(find.byTooltip('Tema kertas terang'));
      await tester.pumpAndSettle();

      // Empty submit validation
      await tester.tap(find.byKey(const Key('activate_submit_button')));
      await tester.pumpAndSettle();
      expect(find.text('Masukkan token aktivasi terlebih dahulu.'), findsOneWidget);

      // Invalid token error
      await tester.enterText(find.byKey(const Key('activation_token_field')), 'TOKEN-ASAL');
      await tester.tap(find.byKey(const Key('activate_submit_button')));
      await tester.pumpAndSettle();
      expect(
        find.text('Token aktivasi ditolak atau bukan dari pemilik aplikasi.'),
        findsOneWidget,
      );

      // Paste valid token from clipboard & unlock workspace
      await tester.tap(find.text('Tempel Token'));
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const Key('activate_submit_button')));
      await tester.pumpAndSettle();

      expect(find.text('Aktivasi QuickNote'), findsNothing);
      expect(find.byType(NavigationBar), findsOneWidget);
      expect(find.text('Lencana tangkapan layar'), findsOneWidget);
      await _scrollInList(tester, const Key('sheet_list'), find.text('Lembar Catatan'));
      expect(find.text('Lembar Catatan'), findsOneWidget);
      expect(lockedState.activated, isTrue);
    });

    testWidgets('renders Archive error state and recovers via Muat Ulang Arsip, and holds across 768px, 1100px, Dark Mode, and 200% text zoom', (tester) async {
      final errState = _MockNativeState()
        ..accGranted = true
        ..failHistoryOnce = true
        ..themeMode = 'dark';
      _setupMockOverlayChannel(initial: errState);

      // Tablet 768px in Dark Mode
      tester.view.physicalSize = const Size(768, 1024);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      await tester.pumpWidget(const QuickNoteApp());
      await tester.pumpAndSettle();

      expect(find.byType(NavigationRail), findsOneWidget);
      expect(find.byType(NavigationBar), findsNothing);
      expect(
        tester.widget<Scaffold>(find.byType(Scaffold)).backgroundColor,
        QuickNotePalette.dark.canvas,
      );

      // Navigate to Arsip -> sees Error State -> taps 'Muat Ulang Arsip' -> recovers populated 2-column ledger
      await tester.tap(find.text('Arsip'));
      await tester.pumpAndSettle();
      expect(find.text('Arsip gagal dimuat'), findsOneWidget);

      await tester.tap(find.text('Muat Ulang Arsip'));
      await tester.pumpAndSettle();
      expect(find.text('Arsip Tangkapan'), findsOneWidget);
      expect(find.text('Penalaran Model'), findsOneWidget);

      // Wide desktop 1100px: extended NavigationRail
      tester.view.physicalSize = const Size(1100, 820);
      await tester.pumpAndSettle();
      expect(
        tester.widget<NavigationRail>(find.byType(NavigationRail)).extended,
        isTrue,
      );

      // Narrow phone 390px at 200% text zoom (WCAG 1.4.4) across Lembar, Arsip, and Setelan
      tester.view.physicalSize = const Size(390, 844);
      await tester.pumpWidget(
        const MediaQuery(
          data: MediaQueryData(
            size: Size(390, 844),
            textScaler: TextScaler.linear(2.0),
          ),
          child: QuickNoteApp(),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('QuickNote'), findsOneWidget);

      await tester.tap(find.text('Arsip'));
      await tester.pumpAndSettle();
      await _scrollInList(tester, const Key('archive_list'), find.text('Penalaran Model'));
      expect(find.text('Penalaran Model'), findsOneWidget);

      await tester.tap(find.text('Setelan'));
      await tester.pumpAndSettle();
      expect(find.text('Izin Layanan Android'), findsOneWidget);
    });
  });
}
