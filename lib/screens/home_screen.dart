import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/capture_record.dart';
import '../services/overlay_bridge.dart';
import '../services/question_parser.dart';
import '../theme/quicknote_theme.dart';

class HomeScreen extends StatefulWidget {
  const HomeScreen({
    super.key,
    this.bridge,
    this.isDarkMode = false,
    this.onToggleTheme,
  });

  final OverlayBridge? bridge;
  final bool isDarkMode;
  final VoidCallback? onToggleTheme;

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
  SessionCacheStatus _sessionCache = SessionCacheStatus.empty();
  ActivationStatus _activation = ActivationStatus.locked();
  final Set<String> _expandedReasoningIds = <String>{};
  bool _isLoadingInitial = true;
  String? _loadError;
  bool _isBusy = false;
  bool _isActivating = false;
  String? _activationError;
  bool _showRawImporter = false;

  final TextEditingController _activationTokenController = TextEditingController();
  final TextEditingController _baseUrlController = TextEditingController();
  final TextEditingController _apiKeyController = TextEditingController();
  final TextEditingController _textModelController = TextEditingController();
  final TextEditingController _visionModelController = TextEditingController();
  final TextEditingController _systemPromptController = TextEditingController();
  String _visionRouting = 'hybrid';
  String _reasoningEffort = 'medium';
  bool _obscureApiKey = true;
  bool _isTestingAi = false;
  String? _aiTestMessage;
  bool _aiTestSuccess = false;

  final TextEditingController _rawOcrController = TextEditingController();
  final TextEditingController _questionController = TextEditingController();
  final TextEditingController _optionsController = TextEditingController();
  String _editorQuestionType = 'Pilihan Ganda';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _listenEvents();
    _initLoad(fromInit: true);
  }

  Future<void> _initLoad({bool fromInit = false}) async {
    if (!fromInit && mounted) {
      setState(() {
        _isLoadingInitial = true;
        _loadError = null;
      });
    }
    try {
      final act = await _bridge.getActivationStatus();
      if (mounted) {
        setState(() => _activation = act);
      }
      if (act.activated) {
        await _loadAiConfig();
        await _refreshAll();
      }
    } catch (e) {
      if (mounted) {
        setState(() => _loadError = 'Gagal memuat data lokal: $e');
      }
    } finally {
      if (mounted) {
        setState(() => _isLoadingInitial = false);
      }
    }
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
        final rawSession = event['sessionCache'];
        if (rawSession is Map) {
          setState(() {
            _sessionCache = SessionCacheStatus.fromMap(rawSession);
          });
        }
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
      _systemPromptController.text = cfg.systemPrompt;
      _visionRouting = cfg.visionRouting;
      _reasoningEffort = cfg.reasoningEffort;
      _selectedActionMode = cfg.actionMode;
    });
  }

  AiSettingsModel _collectCurrentAiSettings({String? overrideActionMode}) {
    final rawPrompt = _systemPromptController.text.trim();
    return AiSettingsModel(
      baseUrl: _baseUrlController.text.trim(),
      apiKey: _apiKeyController.text.trim(),
      textModel: _textModelController.text.trim(),
      visionModel: _visionModelController.text.trim(),
      visionRouting: _visionRouting,
      actionMode: overrideActionMode ?? _selectedActionMode,
      systemPrompt: rawPrompt.isEmpty ? AiSettingsModel.defaultSystemPrompt : rawPrompt,
      reasoningEffort: _reasoningEffort,
    );
  }

  void _restoreDefaultSystemPrompt() {
    setState(() {
      _systemPromptController.text = AiSettingsModel.defaultSystemPrompt;
    });
    _showSnack('Instruksi sistem dikembalikan ke bawaan. Tekan Simpan Setelan untuk menerapkan.');
  }

  Future<void> _resetSessionCache() async {
    final updated = await _bridge.resetSessionCache();
    if (!mounted) return;
    setState(() {
      _sessionCache = updated;
    });
    _showSnack('Sesi cache 30 menit direset. Permintaan berikutnya memulai sesi baru.');
  }

  Future<void> _saveAiSettings() async {
    final settings = _collectCurrentAiSettings();
    await _bridge.saveAiConfig(settings);
    await _refreshAll();
    _showSnack('Setelan model berhasil disimpan.');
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
      _aiTestMessage = _sanitizeDashes(res.message);
    });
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
    _showSnack('Paket penyedia dimuat. Isi kunci API lalu tekan Simpan Setelan.');
  }

  Future<void> _submitActivationToken() async {
    final token = _activationTokenController.text.trim();
    if (token.isEmpty) {
      setState(() => _activationError = 'Masukkan token aktivasi terlebih dahulu.');
      return;
    }
    setState(() {
      _isActivating = true;
      _activationError = null;
    });
    final res = await _bridge.activateToken(token);
    if (!mounted) return;
    if (!res.activated) {
      setState(() {
        _isActivating = false;
        _activationError = res.error.isNotEmpty
            ? res.error
            : 'Token aktivasi tidak valid.';
      });
      return;
    }
    setState(() {
      _activation = res;
      _isActivating = false;
      _activationError = null;
      _activationTokenController.clear();
    });
    await _loadAiConfig();
    await _refreshAll();
    _showSnack('Aktivasi berhasil untuk ${res.subject}.');
  }

  Future<void> _pasteTokenFromClipboard() async {
    final clip = await Clipboard.getData(Clipboard.kTextPlain);
    final text = clip?.text?.trim() ?? '';
    if (!mounted) return;
    if (text.isEmpty) {
      setState(() => _activationError = 'Papan klip kosong.');
      return;
    }
    setState(() {
      _activationTokenController.text = text;
      _activationError = null;
    });
  }

  Future<void> _deactivateLicense() async {
    final res = await _bridge.deactivateToken();
    if (!mounted) return;
    setState(() {
      _activation = res;
      _status = _status.copyWith(serviceRunning: false);
      _selectedTab = 0;
      _activationError = null;
    });
    _showSnack('Akses perangkat dikunci kembali.');
  }

  Future<void> _refreshAll() async {
    try {
      final act = await _bridge.getActivationStatus();
      if (!mounted) return;
      if (!act.activated) {
        setState(() => _activation = act);
        return;
      }
      final status = await _bridge.getStatus();
      final history = await _bridge.getHistory();
      final sessionCache = await _bridge.getSessionCacheStatus();
      if (!mounted) return;
      setState(() {
        _activation = act;
        _status = status;
        _selectedMode = status.mode;
        _selectedActionMode = status.actionMode;
        _history = history;
        _sessionCache = sessionCache;
        _loadError = null;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _loadError = 'Gagal menyegarkan arsip catatan: $e';
      });
    }
  }

  Future<void> _loadHistory() async {
    try {
      final history = await _bridge.getHistory();
      if (!mounted) return;
      setState(() {
        _history = history;
        _loadError = null;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _loadError = 'Gagal membaca arsip catatan: $e';
      });
    }
  }

  Future<void> _toggleFloatingService() async {
    setState(() => _isBusy = true);
    try {
      if (_status.serviceRunning) {
        await _bridge.stopFloatingService();
        _showSnack('Lencana QN disembunyikan dari layar.');
      } else {
        if (!_status.accessibilityGranted) {
          await _bridge.requestAccessibilityPermission();
          _showSnack(
            'Aktifkan layanan QuickNote di menu Aksesibilitas Android terlebih dahulu.',
            isError: true,
          );
          return;
        }
        await _bridge.saveAiConfig(_collectCurrentAiSettings());
        final started = await _bridge.startFloatingService(mode: _selectedMode);
        if (started) {
          _showSnack('Lencana QN tampil di layar.');
        } else {
          _showSnack(
            'Layanan belum terhubung. Matikan lalu nyalakan kembali akses QuickNote di Setelan.',
            isError: true,
          );
        }
      }
    } finally {
      await _refreshAll();
      if (mounted) {
        setState(() => _isBusy = false);
      }
    }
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
      _showSnack('Tempel teks mentah atau muat salah satu sampel terlebih dahulu.', isError: true);
      return;
    }
    final parsed = QuestionParser.parse(raw, requestedMode: 'auto');
    setState(() {
      _editorQuestionType = parsed.detectedType;
      _questionController.text = parsed.question;
      _optionsController.text = parsed.options.join('\n');
    });
    _showSnack('Teks dirapikan sebagai ${parsed.detectedType}.');
  }

  void _loadSample(bool multipleChoice) {
    final sample = multipleChoice
        ? QuestionParser.sampleMultipleChoiceRaw.trim()
        : QuestionParser.sampleEssayRaw.trim();
    setState(() {
      _showRawImporter = true;
      _rawOcrController.text = sample;
    });
    _parseRawTextIntoEditor();
  }

  void _clearSheet() {
    setState(() {
      _rawOcrController.clear();
      _questionController.clear();
      _optionsController.clear();
    });
    _showSnack('Lembar catatan dikosongkan.');
  }

  void _loadRecordIntoEditor(CaptureRecord record, {bool switchTab = true}) {
    setState(() {
      _rawOcrController.text = record.rawText;
      _editorQuestionType =
          record.detectedType == 'Pilihan Ganda' ? 'Pilihan Ganda' : 'Essay';
      _questionController.text = record.question;
      _optionsController.text = record.options.join('\n');
      if (switchTab) {
        _selectedTab = 0;
      }
    });
  }

  Future<void> _copyEditorQuestion() async {
    final question = _questionController.text.trim();
    final options = _optionsController.text.trim();

    if (question.isEmpty) {
      _showSnack('Tulis atau muat teks pertanyaan terlebih dahulu.', isError: true);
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
        ? 'Pertanyaan beserta pilihan jawaban disalin ke papan klip.'
        : 'Teks pertanyaan disalin ke papan klip.';
    _showSnack(label);
  }

  String _sanitizeDashes(String input) {
    return input.replaceAll(' \u2014 ', ': ').replaceAll('\u2014', ':');
  }

  String _formattedTodayDate() {
    const months = [
      'Jan',
      'Feb',
      'Mar',
      'Apr',
      'Mei',
      'Jun',
      'Jul',
      'Agu',
      'Sep',
      'Okt',
      'Nov',
      'Des',
    ];
    final now = DateTime.now();
    return '${now.day} ${months[now.month - 1]} ${now.year}';
  }

  void _showSnack(String message, {bool isError = false}) {
    if (!mounted) return;
    final p = QuickNotePalette.of(context);
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        backgroundColor: isError ? p.errorInk : p.inkPrimary,
        content: Text(
          _sanitizeDashes(message),
          style: TextStyle(
            color: isError ? Colors.white : p.canvas,
            fontWeight: FontWeight.w500,
          ),
        ),
      ),
    );
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _eventSub?.cancel();
    _activationTokenController.dispose();
    _baseUrlController.dispose();
    _apiKeyController.dispose();
    _textModelController.dispose();
    _visionModelController.dispose();
    _systemPromptController.dispose();
    _rawOcrController.dispose();
    _questionController.dispose();
    _optionsController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = QuickNotePalette.of(context);
    return LayoutBuilder(
      builder: (context, constraints) {
        final width = constraints.maxWidth;
        final isMedium = width >= 600 && width < 960;
        final isWide = width >= 960;
        final useSideRail = _activation.activated && (isMedium || isWide);

        if (!_activation.activated) {
          return Scaffold(
            backgroundColor: p.canvas,
            body: SafeArea(
              child: Column(
                children: [
                  _buildEditorialTopBar(context),
                  Expanded(
                    child: _isLoadingInitial
                        ? Center(
                            child: Padding(
                              padding: const EdgeInsets.all(32),
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  SizedBox(
                                    width: 24,
                                    height: 24,
                                    child: CircularProgressIndicator(
                                      strokeWidth: 2.2,
                                      color: p.accentText,
                                    ),
                                  ),
                                  const SizedBox(height: 14),
                                  Text(
                                    'Memeriksa status aktivasi...',
                                    style: TextStyle(fontSize: 14, color: p.inkSecondary),
                                  ),
                                ],
                              ),
                            ),
                          )
                        : _buildActivationGate(context),
                  ),
                ],
              ),
            ),
          );
        }

        final activePage = IndexedStack(
          index: _selectedTab,
          children: [
            _buildSheetTab(context, isTwoColumn: width >= 720),
            _buildArchiveTab(context, isTwoColumn: width >= 760),
            _buildSettingsTab(context, isWide: width >= 720),
          ],
        );

        return Scaffold(
          backgroundColor: p.canvas,
          body: SafeArea(
            child: Column(
              children: [
                _buildEditorialTopBar(context),
                Expanded(
                  child: FocusTraversalGroup(
              child: useSideRail
                  ? Row(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        NavigationRail(
                          selectedIndex: _selectedTab,
                          onDestinationSelected: (idx) =>
                              setState(() => _selectedTab = idx),
                          extended: isWide,
                          minWidth: 76,
                          minExtendedWidth: 196,
                          labelType: isWide
                              ? NavigationRailLabelType.none
                              : NavigationRailLabelType.all,
                          destinations: const [
                            NavigationRailDestination(
                              icon: Icon(Icons.description_outlined),
                              selectedIcon: Icon(Icons.description),
                              label: Text('Lembar'),
                            ),
                            NavigationRailDestination(
                              icon: Icon(Icons.inventory_2_outlined),
                              selectedIcon: Icon(Icons.inventory_2),
                              label: Text('Arsip'),
                            ),
                            NavigationRailDestination(
                              icon: Icon(Icons.tune),
                              selectedIcon: Icon(Icons.tune),
                              label: Text('Setelan'),
                            ),
                          ],
                        ),
                        VerticalDivider(width: 1, thickness: 1, color: p.ruleHairline),
                        Expanded(
                          child: Align(
                            alignment: Alignment.topCenter,
                            child: ConstrainedBox(
                              constraints: const BoxConstraints(maxWidth: 1020),
                              child: activePage,
                            ),
                          ),
                        ),
                      ],
                    )
                  : activePage,
                  ),
                ),
              ],
            ),
          ),
          bottomNavigationBar: useSideRail
              ? null
              : DecoratedBox(
                  decoration: BoxDecoration(
                    color: p.canvas,
                    border: Border(
                      top: BorderSide(color: p.ruleHairline, width: 1),
                    ),
                  ),
                  child: NavigationBar(
                    height: 64,
                    elevation: 0,
                    selectedIndex: _selectedTab,
                    onDestinationSelected: (index) =>
                        setState(() => _selectedTab = index),
                    destinations: const [
                      NavigationDestination(
                        icon: Icon(Icons.description_outlined),
                        selectedIcon: Icon(Icons.description),
                        label: 'Lembar',
                      ),
                      NavigationDestination(
                        icon: Icon(Icons.inventory_2_outlined),
                        selectedIcon: Icon(Icons.inventory_2),
                        label: 'Arsip',
                      ),
                      NavigationDestination(
                        icon: Icon(Icons.tune),
                        selectedIcon: Icon(Icons.tune),
                        label: 'Setelan',
                      ),
                    ],
                  ),
                ),
        );
      },
    );
  }

  Widget _buildEditorialTopBar(BuildContext context) {
    final p = QuickNotePalette.of(context);
    final unlocked = _activation.activated;
    final active = unlocked && _status.serviceRunning;
    return DecoratedBox(
      decoration: BoxDecoration(
        color: p.canvas,
        border: Border(
          bottom: BorderSide(color: p.ruleHairline, width: 1),
        ),
      ),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 10),
        child: Row(
          children: [
            Expanded(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'QuickNote',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: QuickNoteTheme.serifTitle(context, size: 21),
                  ),
                  Text(
                    'Buku catatan v${_status.appVersion} · ${_formattedTodayDate()}',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontSize: 12,
                      color: p.inkSecondary,
                      fontWeight: FontWeight.w500,
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(width: 8),
            Flexible(
              flex: 0,
              child: Container(
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                decoration: BoxDecoration(
                  color: !unlocked ? p.well : (active ? p.readyTint : p.well),
                  borderRadius: BorderRadius.circular(6),
                  border: Border.all(
                    color: !unlocked
                        ? p.borderStrong
                        : (active ? p.readyInk : p.borderStrong),
                    width: 1,
                  ),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(
                      !unlocked
                          ? Icons.lock_outline
                          : (active
                              ? Icons.check_circle_outline
                              : Icons.bookmark_border),
                      size: 14,
                      color: !unlocked
                          ? p.inkSecondary
                          : (active ? p.readyInk : p.inkSecondary),
                    ),
                    const SizedBox(width: 6),
                    ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 110),
                      child: Text(
                        !unlocked
                            ? 'Terkunci'
                            : (active ? 'Lencana tampil' : 'Siaga'),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 12,
                          fontWeight: FontWeight.w600,
                          color: active ? p.readyInk : p.inkPrimary,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
            const SizedBox(width: 6),
            IconButton(
              tooltip: widget.isDarkMode
                  ? 'Tema kertas terang'
                  : 'Tema malam gelap',
              onPressed: widget.onToggleTheme,
              icon: Icon(
                widget.isDarkMode
                    ? Icons.light_mode_outlined
                    : Icons.dark_mode_outlined,
                size: 21,
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildActivationGate(BuildContext context) {
    final p = QuickNotePalette.of(context);
    final bottomPad = MediaQuery.viewInsetsOf(context).bottom + 28;

    return SingleChildScrollView(
      key: const Key('activation_scroll'),
      padding: EdgeInsets.fromLTRB(20, 28, 20, bottomPad),
      child: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 520),
          child: Container(
            padding: const EdgeInsets.all(22),
            decoration: BoxDecoration(
              color: p.surface,
              borderRadius: BorderRadius.circular(12),
              border: Border.all(color: p.borderStrong, width: 1),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'Aktivasi QuickNote',
                  style: QuickNoteTheme.serifTitle(context, size: 22),
                ),
                const SizedBox(height: 8),
                Text(
                  'Aplikasi ini dilindungi token aktivasi tim. Tempel token yang dibagikan pemilik aplikasi untuk membuka Lembar Catatan, Arsip, dan layanan lencana QN.',
                  style: TextStyle(
                    fontSize: 13.5,
                    height: 1.5,
                    color: p.inkSecondary,
                  ),
                ),
                const SizedBox(height: 18),
                Text(
                  'Token Aktivasi',
                  style: TextStyle(
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    color: p.inkPrimary,
                  ),
                ),
                const SizedBox(height: 6),
                TextField(
                  key: const Key('activation_token_field'),
                  controller: _activationTokenController,
                  maxLines: 3,
                  textInputAction: TextInputAction.done,
                  onSubmitted: (_) => _submitActivationToken(),
                  style: TextStyle(fontSize: 13.5, height: 1.4, color: p.inkPrimary),
                  decoration: const InputDecoration(
                    hintText: 'Tempel token aktivasi dari pemilik aplikasi...',
                  ),
                ),
                if (_activationError != null) ...[
                  const SizedBox(height: 12),
                  Container(
                    width: double.infinity,
                    padding: const EdgeInsets.all(12),
                    decoration: BoxDecoration(
                      color: p.errorTint,
                      borderRadius: BorderRadius.circular(8),
                      border: Border.all(color: p.errorInk, width: 1),
                    ),
                    child: Row(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Icon(Icons.error_outline, size: 18, color: p.errorInk),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Text(
                            _activationError!,
                            style: TextStyle(
                              fontSize: 12.5,
                              height: 1.4,
                              fontWeight: FontWeight.w600,
                              color: p.errorInk,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
                const SizedBox(height: 16),
                Wrap(
                  spacing: 10,
                  runSpacing: 10,
                  children: [
                    FilledButton(
                      key: const Key('activate_submit_button'),
                      onPressed: _isActivating ? null : _submitActivationToken,
                      child: Text(
                        _isActivating ? 'Memeriksa...' : 'Aktivasi Sekarang',
                        style: const TextStyle(fontWeight: FontWeight.w600),
                      ),
                    ),
                    OutlinedButton.icon(
                      onPressed: _isActivating ? null : _pasteTokenFromClipboard,
                      icon: const Icon(Icons.content_paste, size: 17),
                      label: const Text('Tempel Token'),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildSheetTab(BuildContext context, {required bool isTwoColumn}) {
    final p = QuickNotePalette.of(context);
    final bottomKeyboardPad = MediaQuery.viewInsetsOf(context).bottom + 28;
    final needsApiKey = _selectedActionMode != 'copy' && !_status.apiKeyConfigured;

    return RefreshIndicator(
      onRefresh: _refreshAll,
      child: ListView(
        key: const Key('sheet_list'),
        padding: EdgeInsets.fromLTRB(20, 20, 20, bottomKeyboardPad),
        children: [
          _buildFocalAssistBar(context, needsApiKey: needsApiKey),
          const SizedBox(height: 24),
          Divider(height: 1, thickness: 1, color: p.ruleHairline),
          const SizedBox(height: 22),
          _buildSheetHeaderRow(context),
          const SizedBox(height: 18),
          if (isTwoColumn)
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Expanded(child: _buildQuestionFieldBlock(context)),
                const SizedBox(width: 20),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      if (_editorQuestionType == 'Pilihan Ganda') ...[
                        _buildOptionsFieldBlock(context),
                        const SizedBox(height: 16),
                      ],
                      _buildRawImporterSection(context),
                    ],
                  ),
                ),
              ],
            )
          else ...[
            _buildQuestionFieldBlock(context),
            if (_editorQuestionType == 'Pilihan Ganda') ...[
              const SizedBox(height: 16),
              _buildOptionsFieldBlock(context),
            ],
            const SizedBox(height: 18),
            _buildRawImporterSection(context),
          ],
          const SizedBox(height: 20),
          Wrap(
            spacing: 10,
            runSpacing: 10,
            children: [
              FilledButton.icon(
                onPressed: _copyEditorQuestion,
                icon: const Icon(Icons.content_copy, size: 18),
                label: Text(
                  _editorQuestionType == 'Pilihan Ganda'
                      ? 'Salin Soal & Pilihan'
                      : 'Salin Teks Pertanyaan',
                  style: const TextStyle(fontWeight: FontWeight.w600),
                ),
              ),
              OutlinedButton(
                onPressed: _clearSheet,
                child: const Text('Kosongkan Lembar'),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildFocalAssistBar(BuildContext context, {required bool needsApiKey}) {
    final p = QuickNotePalette.of(context);
    final active = _status.serviceRunning;
    final accReady = _status.accessibilityGranted;

    return Container(
      padding: const EdgeInsets.all(18),
      decoration: BoxDecoration(
        color: p.surface,
        borderRadius: BorderRadius.circular(12),
        border: Border.all(color: p.borderStrong, width: 1),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      active
                          ? 'Lencana tangkapan QN sedang tampil'
                          : 'Lencana tangkapan layar',
                      style: QuickNoteTheme.serifTitle(context, size: 18),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      active
                          ? 'Buka halaman soal atau formulir di aplikasi lain, lalu ketuk lencana QN untuk membaca halaman secara utuh.'
                          : 'Menampilkan tombol kecil QN di tepi layar tanpa notifikasi aktif dan tanpa ikon perekaman layar.',
                      style: TextStyle(
                        fontSize: 13,
                        height: 1.45,
                        color: p.inkSecondary,
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
          if (!accReady) ...[
            const SizedBox(height: 14),
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: p.well,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: p.borderStrong, width: 1),
              ),
              child: Wrap(
              spacing: 10,
              runSpacing: 10,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(Icons.info_outline, size: 18, color: p.inkPrimary),
                    const SizedBox(width: 8),
                    Flexible(
                      child: Text(
                        'Izin Aksesibilitas QuickNote belum dinyalakan di pengaturan Android.',
                        style: TextStyle(
                          fontSize: 12.5,
                          color: p.inkPrimary,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                    ),
                  ],
                ),
                OutlinedButton(
                  onPressed: () => _bridge.requestAccessibilityPermission(),
                  child: const Text('Buka Izin'),
                ),
              ],
            ),
            ),
          ],
          if (needsApiKey) ...[
            const SizedBox(height: 12),
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: p.errorTint,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: p.errorInk, width: 1),
              ),
              child: Wrap(
              spacing: 10,
              runSpacing: 8,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(Icons.error_outline, size: 18, color: p.errorInk),
                    const SizedBox(width: 8),
                    Flexible(
                      child: Text(
                        'Kunci API model belum diisi untuk mode Tanya AI dan Isi Otomatis.',
                        style: TextStyle(
                          fontSize: 12.5,
                          color: p.errorInk,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  ],
                ),
                TextButton(
                  onPressed: () => setState(() => _selectedTab = 2),
                  child: const Text('Isi Kunci'),
                ),
              ],
            ),
            ),
          ],
          const SizedBox(height: 16),
          Text(
            'Tindakan saat lencana diketuk',
            style: TextStyle(
              fontSize: 12.5,
              fontWeight: FontWeight.w600,
              color: p.inkSecondary,
            ),
          ),
          const SizedBox(height: 8),
          _EditorialSegmentBar<String>(
            value: _selectedActionMode,
            onChanged: _changeActionMode,
            items: const [
              (value: 'copy', label: 'Salin Teks'),
              (value: 'ask_ai', label: 'Tanya AI'),
              (value: 'auto_answer', label: 'Isi Otomatis'),
            ],
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: _EditorialSegmentBar<String>(
                  value: _selectedMode,
                  onChanged: _changeMode,
                  items: const [
                    (value: 'auto', label: 'Deteksi Otomatis'),
                    (value: 'pg', label: 'PG'),
                    (value: 'essay', label: 'Uraian'),
                  ],
                ),
              ),
            ],
          ),
          const SizedBox(height: 16),
          SizedBox(
            width: double.infinity,
            child: active
                ? OutlinedButton.icon(
                    onPressed: _isBusy ? null : _toggleFloatingService,
                    icon: const Icon(Icons.visibility_off_outlined, size: 18),
                    label: Text(
                      _isBusy ? 'Memproses...' : 'Sembunyikan Lencana QN',
                      style: const TextStyle(fontWeight: FontWeight.w600),
                    ),
                  )
                : FilledButton.icon(
                    onPressed: _isBusy ? null : _toggleFloatingService,
                    icon: const Icon(Icons.bookmark_border, size: 18),
                    label: Text(
                      _isBusy ? 'Menyiapkan...' : 'Tampilkan Lencana QN',
                      style: const TextStyle(fontWeight: FontWeight.w600),
                    ),
                  ),
          ),
        ],
      ),
    );
  }

  Widget _buildSheetHeaderRow(BuildContext context) {
    return Wrap(
      alignment: WrapAlignment.spaceBetween,
      crossAxisAlignment: WrapCrossAlignment.center,
      spacing: 12,
      runSpacing: 10,
      children: [
        Text(
          'Lembar Catatan',
          style: QuickNoteTheme.serifTitle(context, size: 20),
        ),
        SizedBox(
          width: 240,
          child: _EditorialSegmentBar<String>(
            value: _editorQuestionType,
            onChanged: (val) => setState(() => _editorQuestionType = val),
            items: const [
              (value: 'Pilihan Ganda', label: 'Pilihan Ganda'),
              (value: 'Essay', label: 'Uraian'),
            ],
          ),
        ),
      ],
    );
  }

  Widget _buildQuestionFieldBlock(BuildContext context) {
    final p = QuickNotePalette.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          'Teks Pertanyaan atau Catatan',
          style: TextStyle(
            fontSize: 13,
            fontWeight: FontWeight.w600,
            color: p.inkPrimary,
          ),
        ),
        const SizedBox(height: 6),
        TextField(
          controller: _questionController,
          maxLines: 6,
          style: TextStyle(fontSize: 14.5, height: 1.5, color: p.inkPrimary),
          decoration: const InputDecoration(
            hintText: 'Tulis catatan atau muat hasil tangkapan soal di sini...',
          ),
        ),
      ],
    );
  }

  Widget _buildOptionsFieldBlock(BuildContext context) {
    final p = QuickNotePalette.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          'Daftar Pilihan Jawaban (A sampai E)',
          style: TextStyle(
            fontSize: 13,
            fontWeight: FontWeight.w600,
            color: p.inkPrimary,
          ),
        ),
        const SizedBox(height: 6),
        TextField(
          controller: _optionsController,
          maxLines: 6,
          style: TextStyle(fontSize: 14, height: 1.5, color: p.inkPrimary),
          decoration: const InputDecoration(
            hintText: 'A. Pilihan pertama\nB. Pilihan kedua\nC. Pilihan ketiga',
          ),
        ),
      ],
    );
  }

  Widget _buildRawImporterSection(BuildContext context) {
    final p = QuickNotePalette.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        OutlinedButton.icon(
          onPressed: () => setState(() => _showRawImporter = !_showRawImporter),
          icon: Icon(
            _showRawImporter ? Icons.expand_less : Icons.expand_more,
            size: 18,
          ),
          label: Text(
            _showRawImporter
                ? 'Tutup pengurai teks mentah'
                : 'Uji pengurai dari teks OCR mentah',
          ),
        ),
        if (_showRawImporter) ...[
          const SizedBox(height: 12),
          Text(
            'Teks Mentah Hasil OCR',
            style: TextStyle(
              fontSize: 13,
              fontWeight: FontWeight.w600,
              color: p.inkPrimary,
            ),
          ),
          const SizedBox(height: 6),
          TextField(
            controller: _rawOcrController,
            maxLines: 4,
            style: TextStyle(fontSize: 13.5, height: 1.45, color: p.inkPrimary),
            decoration: const InputDecoration(
              hintText: 'Tempel teks tangkapan layar yang belum rapi di sini...',
            ),
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              OutlinedButton(
                onPressed: _parseRawTextIntoEditor,
                child: const Text('Pisahkan Soal & Opsi'),
              ),
              OutlinedButton(
                onPressed: () => _loadSample(true),
                child: const Text('Muat Sampel PG'),
              ),
              OutlinedButton(
                onPressed: () => _loadSample(false),
                child: const Text('Muat Sampel Uraian'),
              ),
            ],
          ),
        ],
      ],
    );
  }

  Widget _buildArchiveTab(BuildContext context, {required bool isTwoColumn}) {
    final p = QuickNotePalette.of(context);

    if (_isLoadingInitial) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              SizedBox(
                width: 24,
                height: 24,
                child: CircularProgressIndicator(
                  strokeWidth: 2.2,
                  color: p.accentText,
                ),
              ),
              const SizedBox(height: 14),
              Text(
                'Memuat arsip tangkapan catatan...',
                style: TextStyle(fontSize: 14, color: p.inkSecondary),
              ),
            ],
          ),
        ),
      );
    }

    if (_loadError != null) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(Icons.error_outline, size: 32, color: p.errorInk),
              const SizedBox(height: 12),
              Text(
                'Arsip gagal dimuat',
                style: QuickNoteTheme.serifTitle(context, size: 19),
              ),
              const SizedBox(height: 6),
              Text(
                _loadError!,
                textAlign: TextAlign.center,
                style: TextStyle(fontSize: 13, color: p.inkSecondary),
              ),
              const SizedBox(height: 16),
              FilledButton(
                onPressed: _initLoad,
                child: const Text('Muat Ulang Arsip'),
              ),
            ],
          ),
        ),
      );
    }

    if (_history.isEmpty) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(32),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 400),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'Arsip catatan masih kosong',
                  style: QuickNoteTheme.serifTitle(context, size: 22),
                ),
                const SizedBox(height: 8),
                Text(
                  'Setiap halaman yang kamu pindai lewat lencana QN akan tersimpan di halaman ini beserta jawaban modelnya.',
                  style: TextStyle(
                    fontSize: 14,
                    height: 1.5,
                    color: p.inkSecondary,
                  ),
                ),
                const SizedBox(height: 18),
                FilledButton.icon(
                  onPressed: () => setState(() => _selectedTab = 0),
                  icon: const Icon(Icons.description_outlined, size: 18),
                  label: const Text('Buka Lembar Utama'),
                ),
              ],
            ),
          ),
        ),
      );
    }

    return ListView.builder(
      key: const Key('archive_list'),
      padding: const EdgeInsets.fromLTRB(20, 18, 20, 24),
      itemCount: _history.length + 1,
      itemBuilder: (context, rawIndex) {
        if (rawIndex == 0) {
          return Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              SizedBox(
                width: double.infinity,
                child: Wrap(
                  alignment: WrapAlignment.spaceBetween,
                  crossAxisAlignment: WrapCrossAlignment.center,
                  spacing: 12,
                  runSpacing: 10,
                  children: [
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          'Arsip Tangkapan',
                          style: QuickNoteTheme.serifTitle(context, size: 20),
                        ),
                        Text(
                          '${_history.length} entri tersimpan di perangkat ini',
                          style: TextStyle(fontSize: 12.5, color: p.inkSecondary),
                        ),
                      ],
                    ),
                    OutlinedButton.icon(
                      onPressed: () async {
                        await _bridge.clearHistory();
                        await _loadHistory();
                        _showSnack('Seluruh arsip tangkapan dihapus.');
                      },
                      icon: Icon(Icons.delete_outline, size: 18, color: p.errorInk),
                      label: Text(
                        'Kosongkan Arsip',
                        style: TextStyle(
                          color: p.errorInk,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 14),
              Divider(height: 1, thickness: 1, color: p.ruleHairline),
              const SizedBox(height: 10),
            ],
          );
        }

        final entryIndex = rawIndex - 1;
        return Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (entryIndex > 0)
              Divider(height: 28, thickness: 1, color: p.ruleHairline),
            _buildArchiveEntry(
              context,
              index: entryIndex,
              item: _history[entryIndex],
              isTwoColumn: isTwoColumn,
            ),
          ],
        );
      },
    );
  }

  Widget _buildArchiveEntry(
    BuildContext context, {
    required int index,
    required CaptureRecord item,
    required bool isTwoColumn,
  }) {
    final p = QuickNotePalette.of(context);
    final isBlocked = item.flagSecureBlocked;
    final time = DateTime.fromMillisecondsSinceEpoch(item.timestamp);
    final timeLabel =
        '${time.hour.toString().padLeft(2, '0')}:${time.minute.toString().padLeft(2, '0')}';
    final indexLabel = (index + 1).toString().padLeft(2, '0');
    final cleanAnswer = _sanitizeDashes(item.aiAnswer.trim());
    final cleanReasoning = _sanitizeDashes(item.aiReasoning.trim());
    final isReasoningExpanded = _expandedReasoningIds.contains(item.id);
    final needsReasoningToggle =
        cleanReasoning.length > 180 || '\n'.allMatches(cleanReasoning).length >= 3;

    Widget buildAnswerAndReasoningColumn() {
      return Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (cleanAnswer.isNotEmpty)
            Container(
              width: double.infinity,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
              decoration: BoxDecoration(
                color: p.accentTint,
                borderRadius: BorderRadius.circular(6),
                border: Border(
                  left: BorderSide(color: p.accentText, width: 3),
                ),
              ),
              child: Text(
                'Jawaban: $cleanAnswer',
                style: TextStyle(
                  fontSize: 13,
                  height: 1.45,
                  fontWeight: FontWeight.w600,
                  color: p.accentOnTint,
                ),
              ),
            ),
          if (!isBlocked && cleanReasoning.isNotEmpty) ...[
            if (cleanAnswer.isNotEmpty) const SizedBox(height: 10),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(
                color: p.well,
                borderRadius: BorderRadius.circular(8),
                border: Border.all(color: p.borderStrong, width: 1),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Wrap(
                    spacing: 8,
                    runSpacing: 4,
                    crossAxisAlignment: WrapCrossAlignment.center,
                    children: [
                      Text(
                        'Penalaran Model',
                        style: TextStyle(
                          fontSize: 12,
                          fontWeight: FontWeight.w700,
                          color: p.inkPrimary,
                        ),
                      ),
                      if (item.cachedTokens > 0)
                        Container(
                          padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                          decoration: BoxDecoration(
                            color: p.readyTint,
                            borderRadius: BorderRadius.circular(6),
                            border: Border.all(color: p.readyInk, width: 1),
                          ),
                          child: Text(
                            'Cache hemat ${item.cachedTokens} token',
                            style: TextStyle(
                              fontSize: 11,
                              fontWeight: FontWeight.w600,
                              color: p.readyInk,
                            ),
                          ),
                        ),
                    ],
                  ),
                  const SizedBox(height: 6),
                  Text(
                    cleanReasoning,
                    maxLines: (!needsReasoningToggle || isReasoningExpanded) ? null : 4,
                    overflow: (!needsReasoningToggle || isReasoningExpanded)
                        ? TextOverflow.visible
                        : TextOverflow.ellipsis,
                    style: TextStyle(
                      fontSize: 13,
                      height: 1.5,
                      color: p.inkPrimary,
                    ),
                  ),
                  if (needsReasoningToggle) ...[
                    const SizedBox(height: 4),
                    TextButton.icon(
                      onPressed: () {
                        setState(() {
                          if (isReasoningExpanded) {
                            _expandedReasoningIds.remove(item.id);
                          } else {
                            _expandedReasoningIds.add(item.id);
                          }
                        });
                      },
                      icon: Icon(
                        isReasoningExpanded ? Icons.expand_less : Icons.expand_more,
                        size: 18,
                      ),
                      label: Text(
                        isReasoningExpanded
                            ? 'Ringkas penalaran'
                            : 'Lihat penalaran lengkap',
                      ),
                    ),
                  ],
                ],
              ),
            ),
          ],
        ],
      );
    }

    Widget buildQuestionAndActionsColumn() {
      return Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            isBlocked
                ? 'Aplikasi tujuan memblokir tangkapan layar menggunakan proteksi FLAG_SECURE.'
                : (item.formattedText.isEmpty
                    ? 'Isi soal diproses langsung dari gambar layar.'
                    : item.formattedText),
            maxLines: 5,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(
              fontSize: 13.5,
              height: 1.5,
              color: p.inkPrimary,
            ),
          ),
          if (!isBlocked &&
              (item.formattedText.isNotEmpty ||
                  cleanAnswer.isNotEmpty ||
                  cleanReasoning.isNotEmpty)) ...[
            const SizedBox(height: 10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                if (item.formattedText.isNotEmpty)
                  OutlinedButton(
                    onPressed: () => _loadRecordIntoEditor(item),
                    child: const Text('Buka di Lembar'),
                  ),
                OutlinedButton.icon(
                  onPressed: () async {
                    final toCopy = item.formattedText.isNotEmpty
                        ? item.formattedText
                        : cleanAnswer;
                    await Clipboard.setData(ClipboardData(text: toCopy));
                    _showSnack('Teks arsip disalin ke papan klip.');
                  },
                  icon: const Icon(Icons.content_copy, size: 16),
                  label: const Text('Salin Soal'),
                ),
                if (cleanReasoning.isNotEmpty)
                  OutlinedButton.icon(
                    onPressed: () async {
                      await Clipboard.setData(ClipboardData(text: cleanReasoning));
                      _showSnack('Penalaran soal disalin ke papan klip.');
                    },
                    icon: const Icon(Icons.notes_outlined, size: 16),
                    label: const Text('Salin Penalaran'),
                  ),
              ],
            ),
          ],
        ],
      );
    }

    final hasAnswerOrReasoning =
        cleanAnswer.isNotEmpty || (!isBlocked && cleanReasoning.isNotEmpty);

    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 6),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          SizedBox(
            width: double.infinity,
            child: Wrap(
              alignment: WrapAlignment.spaceBetween,
              crossAxisAlignment: WrapCrossAlignment.center,
              spacing: 8,
              runSpacing: 6,
              children: [
                Wrap(
                  spacing: 8,
                  runSpacing: 6,
                  crossAxisAlignment: WrapCrossAlignment.center,
                  children: [
                    Text(
                      indexLabel,
                      style: QuickNoteTheme.serifTitle(context, size: 16),
                    ),
                    Container(
                      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                      decoration: BoxDecoration(
                        color: isBlocked ? p.errorTint : p.well,
                        borderRadius: BorderRadius.circular(6),
                        border: Border.all(
                          color: isBlocked ? p.errorInk : p.borderStrong,
                          width: 1,
                        ),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(
                            isBlocked
                                ? Icons.lock_outline
                                : Icons.description_outlined,
                            size: 13,
                            color: isBlocked ? p.errorInk : p.inkPrimary,
                          ),
                          const SizedBox(width: 5),
                          Flexible(
                            child: Text(
                              isBlocked ? 'Terkunci FLAG_SECURE' : item.detectedType,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                fontSize: 11.5,
                                fontWeight: FontWeight.w600,
                                color: isBlocked ? p.errorInk : p.inkPrimary,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                    if (item.autoActionStatus.isNotEmpty && !isBlocked)
                      Text(
                        _sanitizeDashes(item.autoActionStatus),
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 12,
                          fontWeight: FontWeight.w600,
                          color: p.readyInk,
                        ),
                      ),
                  ],
                ),
                Text(
                  timeLabel,
                  style: TextStyle(fontSize: 12, color: p.inkSecondary),
                ),
              ],
            ),
          ),
          const SizedBox(height: 10),
          if (isTwoColumn && hasAnswerOrReasoning)
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Expanded(flex: 5, child: buildQuestionAndActionsColumn()),
                const SizedBox(width: 24),
                Expanded(flex: 6, child: buildAnswerAndReasoningColumn()),
              ],
            )
          else ...[
            if (hasAnswerOrReasoning) ...[
              buildAnswerAndReasoningColumn(),
              const SizedBox(height: 10),
            ],
            buildQuestionAndActionsColumn(),
          ],
        ],
      ),
    );
  }

  Widget _buildSettingsTab(BuildContext context, {required bool isWide}) {
    final p = QuickNotePalette.of(context);
    final bottomKeyboardPad = MediaQuery.viewInsetsOf(context).bottom + 28;
    final accGranted = _status.accessibilityGranted;

    final effortHint = switch (_reasoningEffort) {
      'low' =>
        'Rendah (low): penalaran 1 sampai 2 langkah inti, respons tercepat dan paling hemat token.',
      'high' =>
        'Tinggi (high): penjabaran rumus, logika mendalam, dan evaluasi pengecoh untuk soal kompleks.',
      _ =>
        'Sedang (medium): keseimbangan kecepatan dan ketelitian dengan 2 sampai 4 langkah analisis.',
    };

    return ListView(
      key: const Key('settings_list'),
      padding: EdgeInsets.fromLTRB(20, 20, 20, bottomKeyboardPad),
      children: [
        Text(
          'Izin Layanan Android',
          style: QuickNoteTheme.serifTitle(context, size: 20),
        ),
        const SizedBox(height: 6),
        Text(
          'QuickNote cukup memakai satu layanan Aksesibilitas untuk lencana mengambang, tangkapan layar instan, gulir otomatis, dan pengisian jawaban.',
          style: TextStyle(fontSize: 13.5, height: 1.45, color: p.inkSecondary),
        ),
        const SizedBox(height: 14),
        Wrap(
          spacing: 12,
          runSpacing: 10,
          crossAxisAlignment: WrapCrossAlignment.center,
          alignment: WrapAlignment.spaceBetween,
          children: [
            Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(
                  accGranted ? Icons.check_circle_outline : Icons.error_outline,
                  size: 20,
                  color: accGranted ? p.readyInk : p.inkSecondary,
                ),
                const SizedBox(width: 10),
                Flexible(
                  child: Text(
                    accGranted
                        ? 'Layanan Aksesibilitas QuickNote sudah aktif'
                        : 'Layanan Aksesibilitas QuickNote belum aktif',
                    style: TextStyle(
                      fontSize: 14,
                      fontWeight: FontWeight.w600,
                      color: p.inkPrimary,
                    ),
                  ),
                ),
              ],
            ),
            OutlinedButton(
              onPressed: () => _bridge.requestAccessibilityPermission(),
              child: Text(accGranted ? 'Kelola Izin' : 'Buka Setelan Izin'),
            ),
          ],
        ),
        const SizedBox(height: 22),
        Divider(height: 1, thickness: 1, color: p.ruleHairline),
        const SizedBox(height: 22),
        Text(
          'Sesi & Cache Token (30 Menit)',
          style: QuickNoteTheme.serifTitle(context, size: 19),
        ),
        const SizedBox(height: 6),
        Text(
          'Permintaan soal beruntun memakai satu sesi aktif yang sama agar prefix instruksi dan konteks tidak dihitung ulang dari nol. Sesi baru hanya dibuat otomatis setelah 30 menit tanpa aktivitas.',
          style: TextStyle(fontSize: 13, height: 1.45, color: p.inkSecondary),
        ),
        const SizedBox(height: 12),
        Container(
          padding: const EdgeInsets.all(14),
          decoration: BoxDecoration(
            color: p.well,
            borderRadius: BorderRadius.circular(8),
            border: Border.all(color: p.borderStrong, width: 1),
          ),
          child: Wrap(
            spacing: 12,
            runSpacing: 10,
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 560),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          _sessionCache.hasActiveSession
                              ? Icons.schedule
                              : Icons.hourglass_empty,
                          size: 17,
                          color: _sessionCache.hasActiveSession
                              ? p.readyInk
                              : p.inkSecondary,
                        ),
                        const SizedBox(width: 8),
                        Flexible(
                          child: Text(
                            _sessionCache.hasActiveSession
                                ? 'Sesi aktif (${_sessionCache.turnCount} soal · reset otomatis dalam ${_sessionCache.remainingMinutes} menit)'
                                : 'Belum ada sesi aktif',
                            style: TextStyle(
                              fontSize: 13.5,
                              fontWeight: FontWeight.w600,
                              color: p.inkPrimary,
                            ),
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 4),
                    Text(
                      _sessionCache.hasActiveSession
                          ? (_sessionCache.cachedTokens > 0
                              ? 'Token terhemat dari cache penyedia: ${_sessionCache.cachedTokens} dari ${_sessionCache.promptTokens} token input.'
                              : (_sessionCache.promptTokens > 0
                                  ? 'Total pemakaian sesi berjalan: ${_sessionCache.promptTokens} token input.'
                                  : 'Sesi tersambung dan siap memakai ulang prefix konteks soal berikutnya.'))
                          : 'Sesi cache 30 menit akan dimulai otomatis saat soal pertama diproses.',
                      style: TextStyle(
                        fontSize: 12.5,
                        height: 1.4,
                        color: p.inkSecondary,
                      ),
                    ),
                  ],
                ),
              ),
              OutlinedButton.icon(
                onPressed: _resetSessionCache,
                icon: const Icon(Icons.refresh, size: 17),
                label: const Text('Mulai Sesi Baru'),
              ),
            ],
          ),
        ),
        const SizedBox(height: 22),
        Divider(height: 1, thickness: 1, color: p.ruleHairline),
        const SizedBox(height: 22),
        Text(
          'Paket Penyedia Cepat',
          style: QuickNoteTheme.serifTitle(context, size: 19),
        ),
        const SizedBox(height: 6),
        Text(
          'Pilih salah satu konfigurasi OpenAI-compatible di bawah ini untuk mengisi alamat endpoint dan nama model secara otomatis.',
          style: TextStyle(fontSize: 13, height: 1.45, color: p.inkSecondary),
        ),
        const SizedBox(height: 12),
        Wrap(
          spacing: 8,
          runSpacing: 8,
          children: [
            OutlinedButton(
              onPressed: () => _applyProviderPreset(
                baseUrl: 'https://openrouter.ai/api/v1',
                textModel: 'deepseek/deepseek-chat',
                visionModel: 'google/gemini-2.5-flash',
                routing: 'hybrid',
              ),
              child: const Text('OpenRouter (DeepSeek + Gemini Flash)'),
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
              child: const Text('DeepSeek Resmi (Khusus Teks)'),
            ),
          ],
        ),
        const SizedBox(height: 22),
        Container(
          padding: const EdgeInsets.all(18),
          decoration: BoxDecoration(
            color: p.surface,
            borderRadius: BorderRadius.circular(12),
            border: Border.all(color: p.borderStrong, width: 1),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                'Kredensial & Rute Model',
                style: QuickNoteTheme.serifTitle(context, size: 18),
              ),
              const SizedBox(height: 16),
              if (isWide)
                Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Expanded(
                      child: _buildLabeledField(
                        context,
                        label: 'Alamat Endpoint API',
                        controller: _baseUrlController,
                        hint: 'https://openrouter.ai/api/v1',
                      ),
                    ),
                    const SizedBox(width: 16),
                    Expanded(child: _buildApiKeyField(context)),
                  ],
                )
              else ...[
                _buildLabeledField(
                  context,
                  label: 'Alamat Endpoint API',
                  controller: _baseUrlController,
                  hint: 'https://openrouter.ai/api/v1',
                ),
                const SizedBox(height: 14),
                _buildApiKeyField(context),
              ],
              const SizedBox(height: 14),
              if (isWide)
                Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Expanded(
                      child: _buildLabeledField(
                        context,
                        label: 'Model Teks Utama',
                        controller: _textModelController,
                        hint: 'deepseek/deepseek-chat',
                      ),
                    ),
                    const SizedBox(width: 16),
                    Expanded(
                      child: _buildLabeledField(
                        context,
                        label: 'Model Pembaca Gambar',
                        controller: _visionModelController,
                        hint: 'google/gemini-2.5-flash',
                      ),
                    ),
                  ],
                )
              else ...[
                _buildLabeledField(
                  context,
                  label: 'Model Teks Utama',
                  controller: _textModelController,
                  hint: 'deepseek/deepseek-chat',
                ),
                const SizedBox(height: 14),
                _buildLabeledField(
                  context,
                  label: 'Model Pembaca Gambar',
                  controller: _visionModelController,
                  hint: 'google/gemini-2.5-flash',
                ),
              ],
              const SizedBox(height: 16),
              Text(
                'Perlakuan Soal Bergambar',
                style: TextStyle(
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                  color: p.inkPrimary,
                ),
              ),
              const SizedBox(height: 8),
              _EditorialSegmentBar<String>(
                value: _visionRouting,
                onChanged: (v) => setState(() => _visionRouting = v),
                items: const [
                  (value: 'hybrid', label: 'Otomatis'),
                  (value: 'always_vision', label: 'Selalu Gambar'),
                  (value: 'text_only', label: 'Hanya Teks'),
                ],
              ),
              const SizedBox(height: 16),
              Text(
                'Kedalaman Penalaran (Reasoning Effort)',
                style: TextStyle(
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                  color: p.inkPrimary,
                ),
              ),
              const SizedBox(height: 8),
              _EditorialSegmentBar<String>(
                value: _reasoningEffort,
                onChanged: (v) => setState(() => _reasoningEffort = v),
                items: const [
                  (value: 'low', label: 'Rendah'),
                  (value: 'medium', label: 'Sedang'),
                  (value: 'high', label: 'Tinggi'),
                ],
              ),
              const SizedBox(height: 6),
              Text(
                effortHint,
                style: TextStyle(
                  fontSize: 12,
                  height: 1.4,
                  color: p.inkSecondary,
                ),
              ),
              const SizedBox(height: 16),
              Text(
                'Instruksi Sistem (System Prompt)',
                style: TextStyle(
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                  color: p.inkPrimary,
                ),
              ),
              const SizedBox(height: 4),
              Text(
                'Arahkan gaya bahasa, ketelitian, atau aturan pengerjaan soal. Format respons JSON tetap dikunci otomatis agar pembacaan opsi dan isian uraian tidak rusak.',
                style: TextStyle(
                  fontSize: 12,
                  height: 1.4,
                  color: p.inkSecondary,
                ),
              ),
              const SizedBox(height: 8),
              TextField(
                key: const Key('system_prompt_field'),
                controller: _systemPromptController,
                maxLines: 4,
                style: TextStyle(fontSize: 13.5, height: 1.45, color: p.inkPrimary),
                decoration: const InputDecoration(
                  hintText: 'Tulis instruksi sistem untuk mengarahkan jawaban model...',
                ),
              ),
              const SizedBox(height: 8),
              Align(
                alignment: Alignment.centerLeft,
                child: OutlinedButton(
                  onPressed: _restoreDefaultSystemPrompt,
                  child: const Text('Kembalikan Instruksi Bawaan'),
                ),
              ),
              if (_isTestingAi) ...[
                const SizedBox(height: 14),
                Container(
                  width: double.infinity,
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: p.well,
                    borderRadius: BorderRadius.circular(8),
                    border: Border.all(color: p.borderStrong, width: 1),
                  ),
                  child: Row(
                    children: [
                      SizedBox(
                        width: 16,
                        height: 16,
                        child: CircularProgressIndicator(
                          strokeWidth: 2,
                          color: p.accentText,
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Text(
                          'Menghubungi endpoint model untuk menguji kredensial...',
                          style: TextStyle(
                            fontSize: 12.5,
                            fontWeight: FontWeight.w500,
                            color: p.inkPrimary,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ] else if (_aiTestMessage != null) ...[
                const SizedBox(height: 14),
                Container(
                  width: double.infinity,
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: _aiTestSuccess ? p.readyTint : p.errorTint,
                    borderRadius: BorderRadius.circular(8),
                    border: Border.all(
                      color: _aiTestSuccess ? p.readyInk : p.errorInk,
                      width: 1,
                    ),
                  ),
                  child: Row(
                    children: [
                      Icon(
                        _aiTestSuccess
                            ? Icons.check_circle_outline
                            : Icons.error_outline,
                        size: 18,
                        color: _aiTestSuccess ? p.readyInk : p.errorInk,
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Text(
                          _aiTestMessage!,
                          style: TextStyle(
                            fontSize: 12.5,
                            fontWeight: FontWeight.w600,
                            color: _aiTestSuccess ? p.readyInk : p.errorInk,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ],
              const SizedBox(height: 18),
              Wrap(
                spacing: 10,
                runSpacing: 10,
                children: [
                  FilledButton(
                    onPressed: _saveAiSettings,
                    child: const Text(
                      'Simpan Setelan',
                      style: TextStyle(fontWeight: FontWeight.w600),
                    ),
                  ),
                  OutlinedButton(
                    onPressed: _isTestingAi ? null : _testAiConnection,
                    child: const Text('Uji Sambungan API'),
                  ),
                ],
              ),
            ],
          ),
        ),
        const SizedBox(height: 22),
        Divider(height: 1, thickness: 1, color: p.ruleHairline),
        const SizedBox(height: 22),
        Text(
          'Status Aktivasi & Versi (v${_status.appVersion})',
          style: QuickNoteTheme.serifTitle(context, size: 19),
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 12,
          runSpacing: 10,
          alignment: WrapAlignment.spaceBetween,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 520),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(Icons.verified_user_outlined, size: 19, color: p.readyInk),
                  const SizedBox(width: 8),
                  Flexible(
                    child: Text(
                      _activation.expiresAt > 0
                          ? 'Aktif untuk ${_activation.subject.isEmpty ? "Tim" : _activation.subject} (berlaku terbatas)'
                          : 'Aktif permanen untuk ${_activation.subject.isEmpty ? "Tim" : _activation.subject}',
                      style: TextStyle(
                        fontSize: 13.5,
                        fontWeight: FontWeight.w600,
                        color: p.inkPrimary,
                      ),
                    ),
                  ),
                ],
              ),
            ),
            OutlinedButton.icon(
              onPressed: _deactivateLicense,
              icon: const Icon(Icons.lock_outline, size: 17),
              label: const Text('Kunci & Ganti Token'),
            ),
          ],
        ),
      ],
    );
  }

  Widget _buildApiKeyField(BuildContext context) {
    final p = QuickNotePalette.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          'Kunci API Penyedia',
          style: TextStyle(
            fontSize: 13,
            fontWeight: FontWeight.w600,
            color: p.inkPrimary,
          ),
        ),
        const SizedBox(height: 6),
        TextField(
          controller: _apiKeyController,
          obscureText: _obscureApiKey,
          style: TextStyle(fontSize: 14, color: p.inkPrimary),
          decoration: InputDecoration(
            hintText: 'Masukkan kunci rahasia API penyedia',
            suffixIcon: IconButton(
              tooltip: _obscureApiKey
                  ? 'Tampilkan kunci API'
                  : 'Sembunyikan kunci API',
              icon: Icon(
                _obscureApiKey
                    ? Icons.visibility_off_outlined
                    : Icons.visibility_outlined,
                size: 19,
              ),
              onPressed: () =>
                  setState(() => _obscureApiKey = !_obscureApiKey),
            ),
          ),
        ),
      ],
    );
  }

  Widget _buildLabeledField(
    BuildContext context, {
    required String label,
    required TextEditingController controller,
    required String hint,
  }) {
    final p = QuickNotePalette.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          label,
          style: TextStyle(
            fontSize: 13,
            fontWeight: FontWeight.w600,
            color: p.inkPrimary,
          ),
        ),
        const SizedBox(height: 6),
        TextField(
          controller: controller,
          style: TextStyle(fontSize: 14, color: p.inkPrimary),
          decoration: InputDecoration(hintText: hint),
        ),
      ],
    );
  }
}

class _EditorialSegmentBar<T> extends StatelessWidget {
  const _EditorialSegmentBar({
    required this.value,
    required this.items,
    required this.onChanged,
  });

  final T value;
  final List<({T value, String label})> items;
  final ValueChanged<T> onChanged;

  @override
  Widget build(BuildContext context) {
    final p = QuickNotePalette.of(context);
    return Container(
      padding: const EdgeInsets.all(4),
      decoration: BoxDecoration(
        color: p.well,
        borderRadius: BorderRadius.circular(8),
        border: Border.all(color: p.borderStrong, width: 1),
      ),
      child: Row(
        children: [
          for (var i = 0; i < items.length; i++) ...[
            if (i > 0) const SizedBox(width: 4),
            Expanded(
              child: _SegmentOptionButton(
                label: items[i].label,
                selected: items[i].value == value,
                onTap: () => onChanged(items[i].value),
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _SegmentOptionButton extends StatefulWidget {
  const _SegmentOptionButton({
    required this.label,
    required this.selected,
    required this.onTap,
  });

  final String label;
  final bool selected;
  final VoidCallback onTap;

  @override
  State<_SegmentOptionButton> createState() => _SegmentOptionButtonState();
}

class _SegmentOptionButtonState extends State<_SegmentOptionButton> {
  bool _focused = false;
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final p = QuickNotePalette.of(context);
    return Semantics(
      button: true,
      selected: widget.selected,
      label: widget.label,
      child: FocusableActionDetector(
        mouseCursor: SystemMouseCursors.click,
        onShowFocusHighlight: (v) => setState(() => _focused = v),
        onShowHoverHighlight: (v) => setState(() => _hovered = v),
        actions: <Type, Action<Intent>>{
          ActivateIntent: CallbackAction<ActivateIntent>(
            onInvoke: (_) {
              widget.onTap();
              return null;
            },
          ),
        },
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: widget.onTap,
          child: Container(
            constraints: const BoxConstraints(minHeight: 44),
            alignment: Alignment.center,
            padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 8),
            decoration: BoxDecoration(
              color: widget.selected
                  ? p.surface
                  : (_hovered ? p.surface.withValues(alpha: 0.5) : Colors.transparent),
              borderRadius: BorderRadius.circular(6),
              border: _focused
                  ? Border.all(color: p.accentText, width: 2)
                  : (widget.selected
                      ? Border.all(color: p.borderStrong, width: 1)
                      : null),
            ),
            child: Text(
              widget.label,
              textAlign: TextAlign.center,
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontSize: 12.5,
                height: 1.2,
                fontWeight: widget.selected ? FontWeight.w700 : FontWeight.w500,
                color: widget.selected ? p.inkPrimary : p.inkSecondary,
              ),
            ),
          ),
        ),
      ),
    );
  }
}
