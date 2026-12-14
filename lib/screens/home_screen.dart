import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/capture_record.dart';
import '../services/overlay_bridge.dart';
import '../services/question_parser.dart';

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key, this.bridge});

  final OverlayBridge? bridge;

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> with WidgetsBindingObserver {
  late final OverlayBridge _bridge = widget.bridge ?? OverlayBridge();
  StreamSubscription<Map<String, dynamic>>? _eventSub;

  int _selectedTab = 0;
  OverlayStatus _status = OverlayStatus.empty();
  String _selectedMode = 'auto';
  String _selectedActionMode = 'ask_ai';
  List<CaptureRecord> _history = [];
  bool _isBusy = false;

  // AI Settings controllers & state
  final TextEditingController _baseUrlController = TextEditingController();
  final TextEditingController _apiKeyController = TextEditingController();
  final TextEditingController _textModelController = TextEditingController();
  final TextEditingController _visionModelController = TextEditingController();
  String _visionRouting = 'hybrid';
  bool _obscureApiKey = true;
  bool _isTestingAi = false;
  String? _aiTestMessage;
  bool _aiTestSuccess = false;

  // Editor & Tester controllers
  final TextEditingController _rawOcrController = TextEditingController();
  final TextEditingController _questionController = TextEditingController();
  final TextEditingController _optionsController = TextEditingController();
  String _editorQuestionType = 'Pilihan Ganda';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _listenEvents();
    _initLoad();
  }

  Future<void> _initLoad() async {
    await _loadAiConfig();
    await _refreshAll();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshAll();
    }
  }

  void _listenEvents() {
    _eventSub = _bridge.events.listen((event) {
      if (!mounted) return;
      final type = event['type'] as String?;
      setState(() {
        _status = _status.copyWith(
          serviceRunning: event['isRunning'] == true
              ? true
              : (event['isRunning'] == false ? false : null),
          mediaProjectionReady: event['hasMediaProjection'] == true
              ? true
              : (event['hasMediaProjection'] == false ? false : null),
          mode: event['mode'] as String?,
          actionMode: event['actionMode'] as String?,
        );
        if (event['mode'] is String) {
          _selectedMode = event['mode'] as String;
        }
        if (event['actionMode'] is String) {
          _selectedActionMode = event['actionMode'] as String;
        }
      });

      if (type == 'capture_result') {
        final recordJson = event['record'] as String?;
        if (recordJson != null) {
          final record = CaptureRecord.fromJsonString(recordJson);
          setState(() {
            _history = [record, ..._history];
            if (!record.flagSecureBlocked && record.question.isNotEmpty) {
              _loadRecordIntoEditor(record, switchTab: false);
            }
          });
        } else {
          _loadHistory();
        }
      }
    });
  }

  Future<void> _loadAiConfig() async {
    final cfg = await _bridge.getAiConfig();
    if (!mounted) return;
    setState(() {
      _baseUrlController.text = cfg.baseUrl;
      _apiKeyController.text = cfg.apiKey;
      _textModelController.text = cfg.textModel;
      _visionModelController.text = cfg.visionModel;
      _visionRouting = cfg.visionRouting;
      _selectedActionMode = cfg.actionMode;
    });
  }

  AiSettingsModel _collectCurrentAiSettings({String? overrideActionMode}) {
    return AiSettingsModel(
      baseUrl: _baseUrlController.text.trim(),
      apiKey: _apiKeyController.text.trim(),
      textModel: _textModelController.text.trim(),
      visionModel: _visionModelController.text.trim(),
      visionRouting: _visionRouting,
      actionMode: overrideActionMode ?? _selectedActionMode,
    );
  }

  Future<void> _saveAiSettings({bool silent = false}) async {
    final settings = _collectCurrentAiSettings();
    await _bridge.saveAiConfig(settings);
    await _refreshAll();
    if (!silent) {
      _showSnack('Pengaturan AI berhasil disimpan');
    }
  }

  Future<void> _testAiConnection() async {
    setState(() {
      _isTestingAi = true;
      _aiTestMessage = null;
    });
    final settings = _collectCurrentAiSettings();
    final res = await _bridge.testAiConnection(settings);
    await _refreshAll();
    if (!mounted) return;
    setState(() {
      _isTestingAi = false;
      _aiTestSuccess = res.success;
      _aiTestMessage = res.message;
    });
    _showSnack(res.message, isError: !res.success);
  }

  void _applyProviderPreset({
    required String baseUrl,
    required String textModel,
    required String visionModel,
    required String routing,
  }) {
    setState(() {
      _baseUrlController.text = baseUrl;
      _textModelController.text = textModel;
      _visionModelController.text = visionModel;
      _visionRouting = routing;
      _aiTestMessage = null;
    });
    _showSnack('Preset diterapkan — masukkan API Key lalu klik Simpan');
  }

  Future<void> _refreshAll() async {
    final status = await _bridge.getStatus();
    final history = await _bridge.getHistory();
    if (!mounted) return;
    setState(() {
      _status = status;
      _selectedMode = status.mode;
      _selectedActionMode = status.actionMode;
      _history = history;
    });
  }

  Future<void> _loadHistory() async {
    final history = await _bridge.getHistory();
    if (!mounted) return;
    setState(() {
      _history = history;
    });
  }

  Future<void> _toggleFloatingService() async {
    setState(() => _isBusy = true);
    try {
      if (_status.serviceRunning) {
        await _bridge.stopFloatingService();
        _showSnack('Floating QuickNote dimatikan');
      } else {
        var overlayOk = _status.overlayGranted;
        if (!overlayOk) {
          overlayOk = await _bridge.requestOverlayPermission();
        }
        if (!overlayOk) {
          _showSnack('Aktifkan izin "Tampil di atas aplikasi lain" terlebih dahulu', isError: true);
          return;
        }
        if (!_status.notificationGranted) {
          await _bridge.requestNotificationPermission();
        }
        await _bridge.saveAiConfig(_collectCurrentAiSettings());
        final started = await _bridge.startFloatingService(mode: _selectedMode);
        if (started) {
          _showSnack('Floating QuickNote AI aktif! Buka Bimbel RBS untuk mulai simulasi.');
        }
      }
    } finally {
      await _refreshAll();
      if (mounted) {
        setState(() => _isBusy = false);
      }
    }
  }

  Future<void> _requestMediaProjection() async {
    final granted = await _bridge.requestMediaProjection();
    await _refreshAll();
    if (!mounted) return;
    _showSnack(
      granted
          ? 'Screen capture siap digunakan oleh floating button'
          : 'Izin screen capture dibatalkan',
      isError: !granted,
    );
  }

  Future<void> _changeMode(String mode) async {
    setState(() => _selectedMode = mode);
    await _bridge.setExtractionMode(mode);
    await _refreshAll();
  }

  Future<void> _changeActionMode(String actionMode) async {
    setState(() => _selectedActionMode = actionMode);
    await _bridge.saveAiConfig(_collectCurrentAiSettings(overrideActionMode: actionMode));
    await _refreshAll();
  }

  void _parseRawTextIntoEditor() {
    final raw = _rawOcrController.text.trim();
    if (raw.isEmpty) {
      _showSnack('Tempel teks OCR mentah atau muat contoh soal terlebih dahulu', isError: true);
      return;
    }
    final parsed = QuestionParser.parse(raw, requestedMode: 'auto');
    setState(() {
      _editorQuestionType = parsed.detectedType;
      _questionController.text = parsed.question;
      _optionsController.text = parsed.options.join('\n');
    });
    _showSnack('Terdeteksi sebagai ${parsed.detectedType}');
  }

  void _loadSample(bool multipleChoice) {
    final sample = multipleChoice
        ? QuestionParser.sampleMultipleChoiceRaw.trim()
        : QuestionParser.sampleEssayRaw.trim();
    _rawOcrController.text = sample;
    _parseRawTextIntoEditor();
  }

  void _loadRecordIntoEditor(CaptureRecord record, {bool switchTab = true}) {
    setState(() {
      _rawOcrController.text = record.rawText;
      _editorQuestionType = record.detectedType == 'Pilihan Ganda' ? 'Pilihan Ganda' : 'Essay';
      _questionController.text = record.question;
      _optionsController.text = record.options.join('\n');
      if (switchTab) {
        _selectedTab = 2;
      }
    });
  }

  Future<void> _copyEditorQuestion() async {
    final question = _questionController.text.trim();
    final options = _optionsController.text.trim();

    if (question.isEmpty) {
      _showSnack('Masukkan teks pertanyaan terlebih dahulu', isError: true);
      return;
    }

    final result = QuestionParser.formatOutput(
      question: question,
      optionsText: options,
      includeOptions: _editorQuestionType == 'Pilihan Ganda',
    );

    await Clipboard.setData(ClipboardData(text: result));
    if (!mounted) return;

    final label = _editorQuestionType == 'Pilihan Ganda' && options.isNotEmpty
        ? 'Soal + Pilihan Ganda berhasil disalin!'
        : 'Soal Essay berhasil disalin!';
    _showSnack(label);
  }

  void _showSnack(String message, {bool isError = false}) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(message),
        backgroundColor: isError ? const Color(0xFFDC2626) : const Color(0xFF2563EB),
        behavior: SnackBarBehavior.floating,
      ),
    );
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _eventSub?.cancel();
    _baseUrlController.dispose();
    _apiKeyController.dispose();
    _textModelController.dispose();
    _visionModelController.dispose();
    _rawOcrController.dispose();
    _questionController.dispose();
    _optionsController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: const Color(0xFFF5F7FB),
      appBar: AppBar(
        backgroundColor: Colors.white,
        surfaceTintColor: Colors.white,
        elevation: 0,
        titleSpacing: 20,
        title: Row(
          children: [
            Container(
              width: 34,
              height: 34,
              decoration: BoxDecoration(
                color: const Color(0xFF2563EB),
                borderRadius: BorderRadius.circular(10),
              ),
              child: const Icon(Icons.edit_note_rounded, color: Colors.white, size: 20),
            ),
            const SizedBox(width: 12),
            const Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'QuickNote',
                  style: TextStyle(
                    fontSize: 18,
                    fontWeight: FontWeight.w700,
                    color: Color(0xFF0F172A),
                  ),
                ),
                Text(
                  'AI & Security Testing Simulator',
                  style: TextStyle(
                    fontSize: 11,
                    color: Color(0xFF64748B),
                    fontWeight: FontWeight.w500,
                  ),
                ),
              ],
            ),
          ],
        ),
        actions: [
          Container(
            margin: const EdgeInsets.only(right: 16),
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
            decoration: BoxDecoration(
              color: _status.serviceRunning
                  ? const Color(0xFFDCFCE7)
                  : const Color(0xFFF1F5F9),
              borderRadius: BorderRadius.circular(20),
            ),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(
                  Icons.circle,
                  size: 8,
                  color: _status.serviceRunning
                      ? const Color(0xFF16A34A)
                      : const Color(0xFF94A3B8),
                ),
                const SizedBox(width: 6),
                Text(
                  _status.serviceRunning ? 'Aktif' : 'Standby',
                  style: TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                    color: _status.serviceRunning
                        ? const Color(0xFF15803D)
                        : const Color(0xFF475569),
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
      body: IndexedStack(
        index: _selectedTab,
        children: [
          _buildSimulatorTab(),
          _buildAiSettingsTab(),
          _buildEditorTab(),
          _buildHistoryTab(),
        ],
      ),
      bottomNavigationBar: NavigationBar(
        backgroundColor: Colors.white,
        indicatorColor: const Color(0xFFEFF6FF),
        selectedIndex: _selectedTab,
        onDestinationSelected: (index) => setState(() => _selectedTab = index),
        destinations: const [
          NavigationDestination(
            icon: Icon(Icons.layers_outlined),
            selectedIcon: Icon(Icons.layers, color: Color(0xFF2563EB)),
            label: 'Simulator',
          ),
          NavigationDestination(
            icon: Icon(Icons.psychology_outlined),
            selectedIcon: Icon(Icons.psychology, color: Color(0xFF2563EB)),
            label: 'Pengaturan AI',
          ),
          NavigationDestination(
            icon: Icon(Icons.text_snippet_outlined),
            selectedIcon: Icon(Icons.text_snippet, color: Color(0xFF2563EB)),
            label: 'Editor & Uji',
          ),
          NavigationDestination(
            icon: Icon(Icons.history_outlined),
            selectedIcon: Icon(Icons.history, color: Color(0xFF2563EB)),
            label: 'Riwayat',
          ),
        ],
      ),
    );
  }

  Widget _buildSimulatorTab() {
    final needsApiKey = _selectedActionMode != 'copy' && !_status.apiKeyConfigured;
    return RefreshIndicator(
      onRefresh: _refreshAll,
      child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          _buildHeroControlCard(),
          if (needsApiKey) ...[
            const SizedBox(height: 12),
            InkWell(
              onTap: () => setState(() => _selectedTab = 1),
              borderRadius: BorderRadius.circular(14),
              child: Container(
                padding: const EdgeInsets.all(12),
                decoration: BoxDecoration(
                  color: const Color(0xFFFEF3C7),
                  borderRadius: BorderRadius.circular(14),
                  border: Border.all(color: const Color(0xFFFDE68A)),
                ),
                child: const Row(
                  children: [
                    Icon(Icons.key_rounded, color: Color(0xFFB45309), size: 20),
                    SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        'API Key AI belum diisi. Ketuk di sini untuk mengatur API Key DeepSeek / OpenRouter.',
                        style: TextStyle(
                          fontSize: 12,
                          fontWeight: FontWeight.w600,
                          color: Color(0xFF92400E),
                        ),
                      ),
                    ),
                    Icon(Icons.chevron_right, color: Color(0xFFB45309)),
                  ],
                ),
              ),
            ),
          ],
          const SizedBox(height: 16),
          _buildModeSelectorCard(),
          const SizedBox(height: 16),
          _buildPermissionsCard(),
          const SizedBox(height: 16),
          _buildTestingGuideCard(),
        ],
      ),
    );
  }

  Widget _buildHeroControlCard() {
    final active = _status.serviceRunning;
    return Container(
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        color: Colors.white,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(
          color: active ? const Color(0xFFBFDBFE) : const Color(0xFFE2E8F0),
        ),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Container(
                padding: const EdgeInsets.all(10),
                decoration: BoxDecoration(
                  color: active ? const Color(0xFFEFF6FF) : const Color(0xFFF1F5F9),
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Icon(
                  active ? Icons.bubble_chart : Icons.bubble_chart_outlined,
                  color: active ? const Color(0xFF2563EB) : const Color(0xFF64748B),
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      active ? 'Floating QuickNote AI Aktif' : 'Floating QuickNote Nonaktif',
                      style: const TextStyle(
                        fontSize: 16,
                        fontWeight: FontWeight.w700,
                        color: Color(0xFF0F172A),
                      ),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      active
                          ? 'Buka Bimbel RBS lalu ketuk bubble QN untuk auto-scroll baca soal & eksekusi AI.'
                          : 'Aktifkan floating overlay dan izin Aksesibilitas untuk simulasi penuh.',
                      style: const TextStyle(fontSize: 12.5, color: Color(0xFF64748B)),
                    ),
                  ],
                ),
              ),
            ],
          ),
          const SizedBox(height: 16),
          SizedBox(
            width: double.infinity,
            height: 48,
            child: FilledButton.icon(
              onPressed: _isBusy ? null : _toggleFloatingService,
              style: FilledButton.styleFrom(
                backgroundColor: active ? const Color(0xFFDC2626) : const Color(0xFF2563EB),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
              ),
              icon: Icon(active ? Icons.stop_circle_outlined : Icons.play_arrow_rounded),
              label: Text(
                active ? 'Matikan Floating QuickNote' : 'Aktifkan Floating QuickNote',
                style: const TextStyle(fontWeight: FontWeight.w600),
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildModeSelectorCard() {
    return Container(
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: Colors.white,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: const Color(0xFFE2E8F0)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'Mode Aksi Floating Panel',
            style: TextStyle(
              fontSize: 14,
              fontWeight: FontWeight.w700,
              color: Color(0xFF0F172A),
            ),
          ),
          const SizedBox(height: 4),
          const Text(
            'Bisa diganti kapan saja langsung dari panel mengambang QN di atas Bimbel RBS.',
            style: TextStyle(fontSize: 12, color: Color(0xFF64748B)),
          ),
          const SizedBox(height: 10),
          SegmentedButton<String>(
            segments: const [
              ButtonSegment(value: 'copy', label: Text('Salin')),
              ButtonSegment(value: 'ask_ai', label: Text('Tanya AI')),
              ButtonSegment(value: 'auto_answer', label: Text('Auto-Jawab')),
            ],
            selected: {_selectedActionMode},
            onSelectionChanged: (values) => _changeActionMode(values.first),
          ),
          const SizedBox(height: 16),
          const Text(
            'Deteksi Tipe Soal',
            style: TextStyle(
              fontSize: 13.5,
              fontWeight: FontWeight.w700,
              color: Color(0xFF0F172A),
            ),
          ),
          const SizedBox(height: 8),
          SegmentedButton<String>(
            segments: const [
              ButtonSegment(value: 'auto', label: Text('Auto'), icon: Icon(Icons.auto_awesome, size: 16)),
              ButtonSegment(value: 'pg', label: Text('PG'), icon: Icon(Icons.checklist, size: 16)),
              ButtonSegment(value: 'essay', label: Text('Essay'), icon: Icon(Icons.notes, size: 16)),
            ],
            selected: {_selectedMode},
            onSelectionChanged: (values) => _changeMode(values.first),
          ),
        ],
      ),
    );
  }

  Widget _buildPermissionsCard() {
    return Container(
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: Colors.white,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: const Color(0xFFE2E8F0)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Text(
            'Izin Sistem Android',
            style: TextStyle(
              fontSize: 14,
              fontWeight: FontWeight.w700,
              color: Color(0xFF0F172A),
            ),
          ),
          const SizedBox(height: 12),
          _PermissionRow(
            title: 'Tampil di Atas Aplikasi',
            subtitle: 'SYSTEM_ALERT_WINDOW untuk floating bubble QN',
            granted: _status.overlayGranted,
            buttonLabel: 'Beri Izin',
            onTap: () async {
              await _bridge.requestOverlayPermission();
              await _refreshAll();
            },
          ),
          const Divider(height: 20, color: Color(0xFFF1F5F9)),
          _PermissionRow(
            title: 'Aksesibilitas (Auto-Scroll & Auto-Jawab)',
            subtitle: 'Wajib untuk baca opsi B–E di bawah layar & klik/isi jawaban otomatis',
            granted: _status.accessibilityGranted,
            buttonLabel: 'Aktifkan',
            onTap: () async {
              await _bridge.requestAccessibilityPermission();
            },
          ),
          const Divider(height: 20, color: Color(0xFFF1F5F9)),
          _PermissionRow(
            title: 'Notifikasi Layanan',
            subtitle: 'Foreground service Android 13+',
            granted: _status.notificationGranted,
            buttonLabel: 'Izinkan',
            onTap: () async {
              await _bridge.requestNotificationPermission();
              await _refreshAll();
            },
          ),
          const Divider(height: 20, color: Color(0xFFF1F5F9)),
          _PermissionRow(
            title: 'Screen Capture (OCR & Vision)',
            subtitle: 'MediaProjection untuk memotret halaman soal & gambar',
            granted: _status.mediaProjectionReady,
            buttonLabel: 'Aktifkan',
            onTap: _requestMediaProjection,
          ),
        ],
      ),
    );
  }

  Widget _buildTestingGuideCard() {
    return Container(
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: const Color(0xFFEFF6FF),
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: const Color(0xFFBFDBFE)),
      ),
      child: const Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(Icons.shield_outlined, size: 18, color: Color(0xFF1D4ED8)),
              SizedBox(width: 8),
              Text(
                'Alur Simulasi Auto-Scroll & Auto-Jawab',
                style: TextStyle(
                  fontSize: 13.5,
                  fontWeight: FontWeight.w700,
                  color: Color(0xFF1E3A8A),
                ),
              ),
            ],
          ),
          SizedBox(height: 8),
          Text(
            '1. Aktifkan izin Aksesibilitas ("QuickNote Testing Assistant") untuk fitur auto-scroll & auto-jawab.\n'
            '2. Isi API Key provider pihak ketiga (misal OpenRouter) di tab Pengaturan AI.\n'
            '3. Buka aplikasi apa pun (Bimbel RBS, Chrome / Google Form, dll.) → ketuk bubble QN → pilih "Salin", "Tanya AI", atau "Auto-Jawab".\n'
            '4. QuickNote otomatis menyesuaikan dengan layar aktif yang sedang kamu buka.',
            style: TextStyle(fontSize: 12, height: 1.5, color: Color(0xFF1E40AF)),
          ),
        ],
      ),
    );
  }

  Widget _buildAiSettingsTab() {
    return ListView(
      padding: const EdgeInsets.all(16),
      children: [
        Container(
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: Colors.white,
            borderRadius: BorderRadius.circular(16),
            border: Border.all(color: const Color(0xFFE2E8F0)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Preset Provider Pihak Ketiga',
                style: TextStyle(
                  fontSize: 15,
                  fontWeight: FontWeight.w700,
                  color: Color(0xFF0F172A),
                ),
              ),
              const SizedBox(height: 4),
              const Text(
                'Gunakan OpenRouter agar 1 API Key bisa memakai DeepSeek (super murah untuk soal teks) sekaligus model Vision murah saat ada soal bergambar.',
                style: TextStyle(fontSize: 12, color: Color(0xFF64748B)),
              ),
              const SizedBox(height: 12),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  FilledButton.tonalIcon(
                    onPressed: () => _applyProviderPreset(
                      baseUrl: 'https://openrouter.ai/api/v1',
                      textModel: 'deepseek/deepseek-chat',
                      visionModel: 'google/gemini-2.5-flash',
                      routing: 'hybrid',
                    ),
                    icon: const Icon(Icons.bolt, size: 16),
                    label: const Text('OpenRouter (DeepSeek + Gemini Flash)'),
                  ),
                  OutlinedButton(
                    onPressed: () => _applyProviderPreset(
                      baseUrl: 'https://openrouter.ai/api/v1',
                      textModel: 'deepseek/deepseek-chat',
                      visionModel: 'qwen/qwen2.5-vl-72b-instruct',
                      routing: 'hybrid',
                    ),
                    child: const Text('OpenRouter (DeepSeek + Qwen-VL)'),
                  ),
                  OutlinedButton(
                    onPressed: () => _applyProviderPreset(
                      baseUrl: 'https://api.deepseek.com/v1',
                      textModel: 'deepseek-chat',
                      visionModel: '',
                      routing: 'text_only',
                    ),
                    child: const Text('DeepSeek Direct (Teks Saja)'),
                  ),
                ],
              ),
            ],
          ),
        ),
        const SizedBox(height: 16),
        Container(
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: Colors.white,
            borderRadius: BorderRadius.circular(16),
            border: Border.all(color: const Color(0xFFE2E8F0)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Konfigurasi API & Model',
                style: TextStyle(
                  fontSize: 15,
                  fontWeight: FontWeight.w700,
                  color: Color(0xFF0F172A),
                ),
              ),
              const SizedBox(height: 14),
              _buildLabeledField(
                label: 'Base URL (OpenAI-Compatible)',
                controller: _baseUrlController,
                hint: 'https://openrouter.ai/api/v1',
              ),
              const SizedBox(height: 12),
              const Text(
                'API Key',
                style: TextStyle(fontSize: 12.5, fontWeight: FontWeight.w600, color: Color(0xFF334155)),
              ),
              const SizedBox(height: 6),
              TextField(
                controller: _apiKeyController,
                obscureText: _obscureApiKey,
                decoration: InputDecoration(
                  hintText: 'sk-or-v1-... atau sk-...',
                  filled: true,
                  fillColor: const Color(0xFFF8FAFC),
                  contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
                  border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
                  enabledBorder: OutlineInputBorder(
                    borderRadius: BorderRadius.circular(12),
                    borderSide: const BorderSide(color: Color(0xFFE2E8F0)),
                  ),
                  suffixIcon: IconButton(
                    icon: Icon(_obscureApiKey ? Icons.visibility_off : Icons.visibility, size: 19),
                    onPressed: () => setState(() => _obscureApiKey = !_obscureApiKey),
                  ),
                ),
              ),
              const SizedBox(height: 12),
              _buildLabeledField(
                label: 'Model Teks (Soal Teks Murah)',
                controller: _textModelController,
                hint: 'deepseek/deepseek-chat',
              ),
              const SizedBox(height: 12),
              _buildLabeledField(
                label: 'Model Vision (Soal Bergambar / Grafik / Rumus)',
                controller: _visionModelController,
                hint: 'google/gemini-2.5-flash',
              ),
              const SizedBox(height: 14),
              const Text(
                'Strategi Penanganan Gambar',
                style: TextStyle(fontSize: 12.5, fontWeight: FontWeight.w600, color: Color(0xFF334155)),
              ),
              const SizedBox(height: 8),
              SegmentedButton<String>(
                segments: const [
                  ButtonSegment(value: 'hybrid', label: Text('Hybrid Auto')),
                  ButtonSegment(value: 'always_vision', label: Text('Selalu Vision')),
                  ButtonSegment(value: 'text_only', label: Text('Teks Saja')),
                ],
                selected: {_visionRouting},
                onSelectionChanged: (v) => setState(() => _visionRouting = v.first),
              ),
              if (_aiTestMessage != null) ...[
                const SizedBox(height: 14),
                Container(
                  width: double.infinity,
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: _aiTestSuccess ? const Color(0xFFDCFCE7) : const Color(0xFFFEF2F2),
                    borderRadius: BorderRadius.circular(10),
                  ),
                  child: Text(
                    _aiTestMessage!,
                    style: TextStyle(
                      fontSize: 12,
                      fontWeight: FontWeight.w600,
                      color: _aiTestSuccess ? const Color(0xFF15803D) : const Color(0xFFDC2626),
                    ),
                  ),
                ),
              ],
              const SizedBox(height: 18),
              Row(
                children: [
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: _isTestingAi ? null : _testAiConnection,
                      style: OutlinedButton.styleFrom(
                        minimumSize: const Size.fromHeight(46),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                      ),
                      icon: _isTestingAi
                          ? const SizedBox(
                              width: 16,
                              height: 16,
                              child: CircularProgressIndicator(strokeWidth: 2),
                            )
                          : const Icon(Icons.wifi_tethering, size: 18),
                      label: Text(_isTestingAi ? 'Menguji...' : 'Tes Koneksi'),
                    ),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: FilledButton.icon(
                      onPressed: () => _saveAiSettings(),
                      style: FilledButton.styleFrom(
                        backgroundColor: const Color(0xFF2563EB),
                        minimumSize: const Size.fromHeight(46),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                      ),
                      icon: const Icon(Icons.save_outlined, size: 18),
                      label: const Text('Simpan'),
                    ),
                  ),
                ],
              ),
            ],
          ),
        ),
      ],
    );
  }

  Widget _buildLabeledField({
    required String label,
    required TextEditingController controller,
    required String hint,
  }) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          label,
          style: const TextStyle(
            fontSize: 12.5,
            fontWeight: FontWeight.w600,
            color: Color(0xFF334155),
          ),
        ),
        const SizedBox(height: 6),
        TextField(
          controller: controller,
          decoration: InputDecoration(
            hintText: hint,
            filled: true,
            fillColor: const Color(0xFFF8FAFC),
            contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
            enabledBorder: OutlineInputBorder(
              borderRadius: BorderRadius.circular(12),
              borderSide: const BorderSide(color: Color(0xFFE2E8F0)),
            ),
          ),
        ),
      ],
    );
  }

  Widget _buildEditorTab() {
    return SingleChildScrollView(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            padding: const EdgeInsets.all(16),
            decoration: BoxDecoration(
              color: Colors.white,
              borderRadius: BorderRadius.circular(16),
              border: Border.all(color: const Color(0xFFE2E8F0)),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'Uji Parser OCR (PG vs Essay)',
                  style: TextStyle(
                    fontSize: 15,
                    fontWeight: FontWeight.w700,
                    color: Color(0xFF0F172A),
                  ),
                ),
                const SizedBox(height: 4),
                const Text(
                  'Tempel teks mentah hasil OCR atau muat contoh untuk memverifikasi pemisahan soal dan pilihan ganda.',
                  style: TextStyle(fontSize: 12, color: Color(0xFF64748B)),
                ),
                const SizedBox(height: 12),
                TextField(
                  controller: _rawOcrController,
                  maxLines: 4,
                  decoration: InputDecoration(
                    hintText: 'Tempel teks OCR mentah di sini...',
                    filled: true,
                    fillColor: const Color(0xFFF8FAFC),
                    border: OutlineInputBorder(
                      borderRadius: BorderRadius.circular(12),
                      borderSide: const BorderSide(color: Color(0xFFE2E8F0)),
                    ),
                    enabledBorder: OutlineInputBorder(
                      borderRadius: BorderRadius.circular(12),
                      borderSide: const BorderSide(color: Color(0xFFE2E8F0)),
                    ),
                  ),
                ),
                const SizedBox(height: 10),
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    FilledButton.tonalIcon(
                      onPressed: _parseRawTextIntoEditor,
                      icon: const Icon(Icons.auto_fix_high, size: 16),
                      label: const Text('Auto Parse'),
                    ),
                    OutlinedButton(
                      onPressed: () => _loadSample(true),
                      child: const Text('Contoh PG'),
                    ),
                    OutlinedButton(
                      onPressed: () => _loadSample(false),
                      child: const Text('Contoh Essay'),
                    ),
                  ],
                ),
              ],
            ),
          ),
          const SizedBox(height: 16),
          Container(
            padding: const EdgeInsets.all(16),
            decoration: BoxDecoration(
              color: Colors.white,
              borderRadius: BorderRadius.circular(16),
              border: Border.all(color: const Color(0xFFE2E8F0)),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'Jenis Soal',
                  style: TextStyle(fontWeight: FontWeight.w700, color: Color(0xFF0F172A)),
                ),
                const SizedBox(height: 10),
                SegmentedButton<String>(
                  segments: const [
                    ButtonSegment(value: 'Pilihan Ganda', label: Text('Pilihan Ganda')),
                    ButtonSegment(value: 'Essay', label: Text('Essay')),
                  ],
                  selected: {_editorQuestionType},
                  onSelectionChanged: (values) {
                    setState(() => _editorQuestionType = values.first);
                  },
                ),
                const SizedBox(height: 16),
                const Text(
                  'Pertanyaan',
                  style: TextStyle(fontWeight: FontWeight.w700, color: Color(0xFF0F172A)),
                ),
                const SizedBox(height: 8),
                TextField(
                  controller: _questionController,
                  maxLines: 5,
                  decoration: InputDecoration(
                    hintText: 'Masukkan teks pertanyaan...',
                    filled: true,
                    fillColor: const Color(0xFFF8FAFC),
                    border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
                    enabledBorder: OutlineInputBorder(
                      borderRadius: BorderRadius.circular(12),
                      borderSide: const BorderSide(color: Color(0xFFE2E8F0)),
                    ),
                  ),
                ),
                if (_editorQuestionType == 'Pilihan Ganda') ...[
                  const SizedBox(height: 16),
                  const Text(
                    'Pilihan Jawaban',
                    style: TextStyle(fontWeight: FontWeight.w700, color: Color(0xFF0F172A)),
                  ),
                  const SizedBox(height: 8),
                  TextField(
                    controller: _optionsController,
                    maxLines: 5,
                    decoration: InputDecoration(
                      hintText: 'A. Jawaban pertama\nB. Jawaban kedua\nC. Jawaban ketiga',
                      filled: true,
                      fillColor: const Color(0xFFF8FAFC),
                      border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
                      enabledBorder: OutlineInputBorder(
                        borderRadius: BorderRadius.circular(12),
                        borderSide: const BorderSide(color: Color(0xFFE2E8F0)),
                      ),
                    ),
                  ),
                ],
                const SizedBox(height: 20),
                SizedBox(
                  width: double.infinity,
                  height: 50,
                  child: FilledButton.icon(
                    onPressed: _copyEditorQuestion,
                    style: FilledButton.styleFrom(
                      backgroundColor: const Color(0xFF2563EB),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
                    ),
                    icon: const Icon(Icons.copy_rounded),
                    label: Text(
                      _editorQuestionType == 'Pilihan Ganda'
                          ? 'Salin Soal + Pilihan Ganda'
                          : 'Salin Soal Essay',
                      style: const TextStyle(fontWeight: FontWeight.w600),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildHistoryTab() {
    if (_history.isEmpty) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Container(
                padding: const EdgeInsets.all(16),
                decoration: BoxDecoration(
                  color: const Color(0xFFEFF6FF),
                  borderRadius: BorderRadius.circular(20),
                ),
                child: const Icon(Icons.fact_check_outlined, size: 36, color: Color(0xFF2563EB)),
              ),
              const SizedBox(height: 14),
              const Text(
                'Belum Ada Riwayat Pengujian',
                style: TextStyle(
                  fontSize: 16,
                  fontWeight: FontWeight.w700,
                  color: Color(0xFF0F172A),
                ),
              ),
              const SizedBox(height: 6),
              const Text(
                'Hasil auto-scroll scan dan jawaban AI saat menguji Bimbel RBS akan tercatat otomatis di sini.',
                textAlign: TextAlign.center,
                style: TextStyle(fontSize: 12.5, color: Color(0xFF64748B)),
              ),
            ],
          ),
        ),
      );
    }

    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
          child: Row(
            children: [
              Text(
                '${_history.length} Hasil Simulasi',
                style: const TextStyle(
                  fontWeight: FontWeight.w700,
                  color: Color(0xFF0F172A),
                ),
              ),
              const Spacer(),
              TextButton.icon(
                onPressed: () async {
                  await _bridge.clearHistory();
                  await _loadHistory();
                },
                icon: const Icon(Icons.delete_outline, size: 18, color: Color(0xFFDC2626)),
                label: const Text('Hapus', style: TextStyle(color: Color(0xFFDC2626))),
              ),
            ],
          ),
        ),
        Expanded(
          child: ListView.separated(
            padding: const EdgeInsets.all(16),
            itemCount: _history.length,
            separatorBuilder: (_, _) => const SizedBox(height: 12),
            itemBuilder: (context, index) {
              final item = _history[index];
              final isBlocked = item.flagSecureBlocked;
              final badgeColor =
                  isBlocked ? const Color(0xFFFEF2F2) : const Color(0xFFEFF6FF);
              final badgeFg =
                  isBlocked ? const Color(0xFFDC2626) : const Color(0xFF1D4ED8);
              final time = DateTime.fromMillisecondsSinceEpoch(item.timestamp);
              final timeLabel =
                  '${time.hour.toString().padLeft(2, '0')}:${time.minute.toString().padLeft(2, '0')}:${time.second.toString().padLeft(2, '0')}';

              return Container(
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(
                  color: Colors.white,
                  borderRadius: BorderRadius.circular(14),
                  border: Border.all(color: const Color(0xFFE2E8F0)),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Container(
                          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                          decoration: BoxDecoration(
                            color: badgeColor,
                            borderRadius: BorderRadius.circular(8),
                          ),
                          child: Text(
                            isBlocked ? 'FLAG_SECURE Terdeteksi' : item.detectedType,
                            style: TextStyle(
                              fontSize: 11,
                              fontWeight: FontWeight.w700,
                              color: badgeFg,
                            ),
                          ),
                        ),
                        if (item.autoActionStatus.isNotEmpty && !isBlocked) ...[
                          const SizedBox(width: 6),
                          Flexible(
                            child: Text(
                              '• ${item.autoActionStatus}',
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(
                                fontSize: 11,
                                fontWeight: FontWeight.w600,
                                color: Color(0xFF15803D),
                              ),
                            ),
                          ),
                        ],
                        const Spacer(),
                        Text(
                          timeLabel,
                          style: const TextStyle(fontSize: 11.5, color: Color(0xFF64748B)),
                        ),
                      ],
                    ),
                    if (item.aiAnswer.isNotEmpty) ...[
                      const SizedBox(height: 8),
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.all(10),
                        decoration: BoxDecoration(
                          color: const Color(0xFFEFF6FF),
                          borderRadius: BorderRadius.circular(10),
                        ),
                        child: Text(
                          'Jawaban AI: ${item.aiAnswer}',
                          style: const TextStyle(
                            fontSize: 12,
                            fontWeight: FontWeight.w600,
                            color: Color(0xFF1E3A8A),
                          ),
                        ),
                      ),
                    ],
                    const SizedBox(height: 8),
                    Text(
                      isBlocked
                          ? 'Layar menghasilkan frame hitam penuh (anti-capture aktif).'
                          : (item.formattedText.isEmpty
                              ? 'Soal dibaca melalui gambar Vision AI.'
                              : item.formattedText),
                      maxLines: 4,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(
                        fontSize: 12.5,
                        height: 1.4,
                        color: Color(0xFF1E293B),
                      ),
                    ),
                    if (!isBlocked && (item.formattedText.isNotEmpty || item.aiAnswer.isNotEmpty)) ...[
                      const SizedBox(height: 10),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.end,
                        children: [
                          if (item.formattedText.isNotEmpty)
                            TextButton.icon(
                              onPressed: () => _loadRecordIntoEditor(item),
                              icon: const Icon(Icons.edit_outlined, size: 16),
                              label: const Text('Edit'),
                            ),
                          const SizedBox(width: 6),
                          FilledButton.tonalIcon(
                            onPressed: () async {
                              final toCopy = item.formattedText.isNotEmpty
                                  ? item.formattedText
                                  : item.aiAnswer;
                              await Clipboard.setData(ClipboardData(text: toCopy));
                              _showSnack('Disalin ke clipboard');
                            },
                            icon: const Icon(Icons.copy, size: 16),
                            label: const Text('Salin'),
                          ),
                        ],
                      ),
                    ],
                  ],
                ),
              );
            },
          ),
        ),
      ],
    );
  }
}

class _PermissionRow extends StatelessWidget {
  const _PermissionRow({
    required this.title,
    required this.subtitle,
    required this.granted,
    required this.buttonLabel,
    required this.onTap,
  });

  final String title;
  final String subtitle;
  final bool granted;
  final String buttonLabel;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return Row(
      children: [
        Icon(
          granted ? Icons.check_circle : Icons.radio_button_unchecked,
          color: granted ? const Color(0xFF16A34A) : const Color(0xFF94A3B8),
          size: 22,
        ),
        const SizedBox(width: 12),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                title,
                style: const TextStyle(
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: Color(0xFF0F172A),
                ),
              ),
              Text(
                subtitle,
                style: const TextStyle(fontSize: 11.5, color: Color(0xFF64748B)),
              ),
            ],
          ),
        ),
        const SizedBox(width: 8),
        if (granted)
          const Text(
            'Aktif',
            style: TextStyle(
              fontSize: 12,
              fontWeight: FontWeight.w700,
              color: Color(0xFF16A34A),
            ),
          )
        else
          OutlinedButton(
            onPressed: onTap,
            style: OutlinedButton.styleFrom(
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
              minimumSize: Size.zero,
              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
            ),
            child: Text(buttonLabel, style: const TextStyle(fontSize: 12)),
          ),
      ],
    );
  }
}
