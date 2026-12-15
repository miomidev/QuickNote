import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:quicknote/main.dart';
import 'package:quicknote/services/question_parser.dart';
import 'package:quicknote/theme/quicknote_theme.dart';

void _setupMockOverlayChannel() {
  const channel = MethodChannel('com.example.quicknote/overlay');
  const eventsMethod = MethodChannel('com.example.quicknote/events');
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(eventsMethod, (call) async => null);
  var themeMode = 'light';
  var serviceRunning = false;
  var accGranted = true;
  var aiCfg = <String, dynamic>{
    'baseUrl': 'https://openrouter.ai/api/v1',
    'apiKey': '',
    'textModel': 'deepseek/deepseek-chat',
    'visionModel': 'google/gemini-2.5-flash',
    'visionRouting': 'hybrid',
    'actionMode': 'ask_ai',
  };

  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(channel, (call) async {
    switch (call.method) {
      case 'getThemeMode':
        return themeMode;
      case 'setThemeMode':
        themeMode = (call.arguments as Map)['mode'] as String;
        return true;
      case 'getStatus':
        return {
          'overlayGranted': accGranted,
          'accessibilityGranted': accGranted,
          'notificationGranted': true,
          'mediaProjectionReady': accGranted,
          'serviceRunning': serviceRunning,
          'mode': 'auto',
          'actionMode': aiCfg['actionMode'],
          'apiKeyConfigured': (aiCfg['apiKey'] as String).isNotEmpty,
        };
      case 'getAiConfig':
        return aiCfg;
      case 'saveAiConfig':
        aiCfg = Map<String, dynamic>.from(call.arguments as Map);
        return true;
      case 'testAiConnection':
        final map = Map<String, dynamic>.from(call.arguments as Map);
        final key = (map['apiKey'] as String?) ?? '';
        if (key.isEmpty) {
          return {'success': false, 'message': 'Kunci API masih kosong'};
        }
        return {'success': true, 'message': 'Terhubung ke ${map['textModel']}'};
      case 'startFloatingService':
        serviceRunning = true;
        return true;
      case 'stopFloatingService':
        serviceRunning = false;
        return true;
      case 'setExtractionMode':
      case 'requestAccessibilityPermission':
      case 'clearHistory':
        return true;
      case 'getHistory':
        return '[]';
      default:
        return null;
    }
  });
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

  group('QuickNoteApp UI, Theme, Breakpoints, and Click-Through', () {
    setUp(_setupMockOverlayChannel);

    testWidgets('exercises every interactive control across Lembar, Arsip, Setelan, and Light/Dark themes on mobile', (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      await tester.pumpWidget(const QuickNoteApp());
      await tester.pumpAndSettle();

      expect(find.byType(NavigationBar), findsOneWidget);
      expect(find.byType(NavigationRail), findsNothing);
      expect(find.text('QuickNote'), findsOneWidget);

      // Theme toggle: Light -> Dark -> Light
      await tester.tap(find.byTooltip('Tema malam gelap'));
      await tester.pumpAndSettle();
      final darkScaffold = tester.widget<Scaffold>(find.byType(Scaffold));
      expect(darkScaffold.backgroundColor, QuickNotePalette.dark.canvas);

      await tester.tap(find.byTooltip('Tema kertas terang'));
      await tester.pumpAndSettle();
      final lightScaffold = tester.widget<Scaffold>(find.byType(Scaffold));
      expect(lightScaffold.backgroundColor, QuickNotePalette.light.canvas);

      // Action mode & detection mode segments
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

      // Empty copy validation on Lembar
      await tester.ensureVisible(find.text('Salin Soal & Pilihan'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Salin Soal & Pilihan'));
      await tester.pumpAndSettle();
      expect(find.text('Tulis atau muat teks pertanyaan terlebih dahulu.'), findsOneWidget);
      ScaffoldMessenger.of(tester.element(find.byType(Scaffold))).clearSnackBars();
      await tester.pumpAndSettle();

      // Raw OCR importer accordion & samples
      await tester.ensureVisible(find.text('Uji pengurai dari teks OCR mentah'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Uji pengurai dari teks OCR mentah'));
      await tester.pumpAndSettle();
      expect(find.text('Muat Sampel PG'), findsOneWidget);

      await tester.ensureVisible(find.text('Muat Sampel PG'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Muat Sampel PG'));
      await tester.pumpAndSettle();
      expect(find.textContaining('manakah pernyataan di bawah ini'), findsWidgets);

      await tester.ensureVisible(find.text('Muat Sampel Uraian'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Muat Sampel Uraian'));
      await tester.pumpAndSettle();
      expect(find.text('Salin Teks Pertanyaan'), findsOneWidget);

      await tester.ensureVisible(find.text('Kosongkan Lembar'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Kosongkan Lembar'));
      await tester.pumpAndSettle();

      // Arsip empty state & CTA back to Lembar
      await tester.tap(find.text('Arsip'));
      await tester.pumpAndSettle();
      expect(find.text('Arsip catatan masih kosong'), findsOneWidget);
      await tester.tap(find.text('Buka Lembar Utama'));
      await tester.pumpAndSettle();
      expect(find.text('Lembar Catatan'), findsOneWidget);

      // Setelan presets, API key eye toggle, routing segments, connection test, and save
      await tester.tap(find.text('Setelan'));
      await tester.pumpAndSettle();
      expect(find.text('Izin Layanan Android'), findsOneWidget);

      await tester.ensureVisible(find.text('OpenRouter (DeepSeek + Qwen-VL)'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('OpenRouter (DeepSeek + Qwen-VL)'));
      await tester.pumpAndSettle();
      expect(find.text('qwen/qwen2.5-vl-72b-instruct'), findsOneWidget);

      await tester.ensureVisible(find.byTooltip('Tampilkan kunci API'));
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('Tampilkan kunci API'));
      await tester.pumpAndSettle();
      expect(find.byTooltip('Sembunyikan kunci API'), findsOneWidget);

      await tester.ensureVisible(find.text('Selalu Gambar'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Selalu Gambar'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Otomatis'));
      await tester.pumpAndSettle();

      await tester.ensureVisible(find.text('Uji Sambungan API'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Uji Sambungan API'));
      await tester.pumpAndSettle();
      expect(find.text('Kunci API masih kosong'), findsOneWidget);

      await tester.ensureVisible(find.text('Simpan Setelan'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Simpan Setelan'));
      await tester.pumpAndSettle();

      // Return to Lembar, scroll back to top, and toggle Lencana QN on and off
      await tester.tap(find.text('Lembar'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Tampilkan Lencana QN'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Tampilkan Lencana QN'));
      await tester.pumpAndSettle();
      expect(find.text('Sembunyikan Lencana QN'), findsOneWidget);
      await tester.tap(find.text('Sembunyikan Lencana QN'));
      await tester.pumpAndSettle();
      expect(find.text('Tampilkan Lencana QN'), findsOneWidget);
    });

    testWidgets('reflows across tablet (768px) and wide (1100px) breakpoints and holds at 200% text zoom without overflow', (tester) async {
      // Tablet state: NavigationRail with labels, no bottom NavigationBar
      tester.view.physicalSize = const Size(768, 1024);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      await tester.pumpWidget(const QuickNoteApp());
      await tester.pumpAndSettle();
      expect(find.byType(NavigationRail), findsOneWidget);
      expect(find.byType(NavigationBar), findsNothing);

      // Wide desktop state: extended NavigationRail
      tester.view.physicalSize = const Size(1100, 820);
      await tester.pumpAndSettle();
      final rail = tester.widget<NavigationRail>(find.byType(NavigationRail));
      expect(rail.extended, isTrue);

      // Narrow phone at 200% text zoom (WCAG 1.4.4)
      tester.view.physicalSize = const Size(390, 844);
      await tester.pumpWidget(
        MediaQuery(
          data: const MediaQueryData(
            size: Size(390, 844),
            textScaler: TextScaler.linear(2.0),
          ),
          child: const QuickNoteApp(),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('QuickNote'), findsOneWidget);
    });
  });
}
