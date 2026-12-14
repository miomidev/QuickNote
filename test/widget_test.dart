import 'package:flutter_test/flutter_test.dart';
import 'package:quicknote/main.dart';
import 'package:quicknote/services/question_parser.dart';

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

  testWidgets('QuickNoteApp renders Simulator, Pengaturan AI, Editor, and Riwayat tabs', (tester) async {
    await tester.pumpWidget(const QuickNoteApp());
    await tester.pumpAndSettle();

    expect(find.text('QuickNote'), findsOneWidget);
    expect(find.text('Aktifkan Floating QuickNote'), findsOneWidget);

    await tester.scrollUntilVisible(
      find.text('Aksesibilitas (Auto-Scroll & Auto-Jawab)'),
      200,
    );
    expect(find.text('Aksesibilitas (Auto-Scroll & Auto-Jawab)'), findsOneWidget);

    await tester.tap(find.text('Pengaturan AI'));
    await tester.pumpAndSettle();

    expect(find.text('Preset Provider Pihak Ketiga'), findsOneWidget);
    expect(find.text('Konfigurasi API & Model'), findsOneWidget);

    await tester.tap(find.text('Editor & Uji'));
    await tester.pumpAndSettle();

    expect(find.text('Uji Parser OCR (PG vs Essay)'), findsOneWidget);

    await tester.tap(find.text('Contoh PG'));
    await tester.pumpAndSettle();

    expect(find.text('Salin Soal + Pilihan Ganda'), findsOneWidget);
  });
}
