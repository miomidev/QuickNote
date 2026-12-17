import assert from 'node:assert/strict';
import { execSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import vm from 'node:vm';

const extDir = path.resolve('chrome-extension');

function loadExtensionScript(relPath, extraGlobals = {}) {
  const code = fs.readFileSync(path.join(extDir, relPath), 'utf8');
  const context = {
    self: null,
    window: null,
    crypto: globalThis.crypto,
    TextEncoder: globalThis.TextEncoder,
    TextDecoder: globalThis.TextDecoder,
    atob: globalThis.atob,
    btoa: globalThis.btoa,
    fetch: globalThis.fetch,
    AbortController: globalThis.AbortController,
    setTimeout: globalThis.setTimeout,
    clearTimeout: globalThis.clearTimeout,
    ...extraGlobals,
  };
  context.self = context;
  context.window = context;
  vm.runInNewContext(code, context, { filename: relPath });
  return context;
}

test('Manifest V3 rules: strictly local JS, valid version 1.1, and zero em/en dashes', () => {
  const manifest = JSON.parse(fs.readFileSync(path.join(extDir, 'manifest.json'), 'utf8'));
  assert.equal(manifest.manifest_version, 3);
  assert.equal(manifest.name, 'QuickNote');
  assert.equal(manifest.version, '1.1');
  assert.ok(manifest.permissions.includes('storage'));
  assert.ok(manifest.permissions.includes('activeTab'));
  assert.ok(manifest.permissions.includes('clipboardWrite'));

  const html = fs.readFileSync(path.join(extDir, 'popup.html'), 'utf8');
  assert.equal(/<script[^>]+src=["']https?:/i.test(html), false);
  assert.equal(/<script>(?![\s]*$)/i.test(html), false);

  const checkFiles = [
    'manifest.json',
    'popup.html',
    'popup.css',
    'popup.js',
    'content.js',
    'background.js',
    'shared/activation.js',
    'shared/question_parser.js',
    'shared/ai_client.js',
  ];
  for (const rel of checkFiles) {
    const content = fs.readFileSync(path.join(extDir, rel), 'utf8');
    assert.equal(content.includes('\u2014'), false, `${rel} contains em dash`);
    assert.equal(content.includes('\u2013'), false, `${rel} contains en dash`);
  }
});

test('QuickNoteParser cleans Bimbel RBS lines, preserves "A menyebabkan", and merges multi-scroll scans', () => {
  const ctx = loadExtensionScript('shared/question_parser.js');
  const parser = ctx.QuickNoteParser;

  const rawPg =
    'TES KOGNITIF C... 01:16\n' +
    'Berdasarkan informasi di atas, manakah\n' +
    'pernyataan di bawah ini yang BENAR?\n' +
    'A. Penurunan kualitas hidup masyarakat\n' +
    'B. Tidak adanya demo masyarakat\n' +
    'C. Kesejahteraan masyarakat meningkat\n' +
    'D\n' +
    'Eksploitasi minyak bumi di Provinsi\n' +
    'A menyebabkan penurunan kualitas hidup\n' +
    'E. Masyarakat tidak puas\n' +
    '< Sebelumnya Berikutnya >';

  const parsed = parser.parse(rawPg, 'auto');
  assert.equal(parsed.detectedType, 'Pilihan Ganda');
  assert.equal(parsed.options.length, 5);
  assert.equal(parsed.options[3], 'D. Eksploitasi minyak bumi di Provinsi A menyebabkan penurunan kualitas hidup');

  const top = parser.parse('Pertanyaan panjang tentang fotosintesis pada tumbuhan hijau?\nA. Klorofil', 'auto');
  const bottom = parser.parse('tumbuhan hijau?\nB. Mitokondria\nC. Ribosom', 'auto');
  const merged = parser.merge(top, bottom, 'auto');
  assert.equal(merged.options.length, 3);
  assert.equal((merged.question.match(/tumbuhan hijau\?/g) || []).length, 1);
});

test('QuickNoteAiClient enforces humanizer-id essay post-processing and parses reasoning + cached tokens', () => {
  const ctx = loadExtensionScript('shared/ai_client.js');
  const ai = ctx.QuickNoteAiClient;

  const messyEssay =
    'Tentu saja! Berikut adalah jawaban:\n' +
    '**Respirasi Aerob:** proses pemecahan glukosa menggunakan oksigen — menghasilkan sekitar 36 sampai 38 ATP.\n' +
    '- Respirasi Anaerob dilakukan tanpa oksigen.\n' +
    'Semoga membantu!';
  const cleaned = ai.humanizeEssayPostProcess(messyEssay);
  assert.equal(cleaned.startsWith('Tentu'), false);
  assert.equal(cleaned.includes('Semoga membantu'), false);
  assert.equal(cleaned.includes('\u2014'), false);
  assert.equal(cleaned.includes('**'), false);
  assert.ok(cleaned.includes('Respirasi Aerob: proses pemecahan glukosa'));

  const parsed = ai.parseAiContent(
    '<think>Cek premis logika.</think>\n{"question_type":"pg","answer_option":"D","essay_answer":"","reasoning":"Langkah 1: cek fakta.","short_explanation":"Opsi D sesuai teks."}',
    '',
    true,
    'deepseek/deepseek-chat',
    false,
    420,
    610
  );
  assert.equal(parsed.success, true);
  assert.equal(parsed.answerOption, 'D');
  assert.equal(parsed.cachedTokens, 420);
  assert.ok(parsed.reasoning.includes('Langkah 1: cek fakta.'));
});

test('QuickNoteActivation verifies tokens via WebCrypto ECDSA P-256 and rejects invalid tokens', async () => {
  const ctx = loadExtensionScript('shared/activation.js');
  const act = ctx.QuickNoteActivation;

  const emptyRes = await act.verify('');
  assert.equal(emptyRes.activated, false);

  const badRes = await act.verify('QN1.eyJzdWIiOiJGYWtlIn0.AAAA');
  assert.equal(badRes.activated, false);

  const privKeyPath = path.resolve('keys/activation_private.key');
  if (fs.existsSync(privKeyPath)) {
    const minted = execSync('java tool/generate_token.java mint "TIM-RBS"', { encoding: 'utf8' }).trim();
    const okRes = await act.verify(minted);
    assert.equal(okRes.activated, true);
    assert.equal(okRes.subject, 'TIM-RBS');
  }
});
