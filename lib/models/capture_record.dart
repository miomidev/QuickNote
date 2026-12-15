import 'dart:convert';

class OverlayStatus {
  const OverlayStatus({
    required this.overlayGranted,
    required this.accessibilityGranted,
    required this.notificationGranted,
    required this.mediaProjectionReady,
    required this.serviceRunning,
    required this.mode,
    required this.actionMode,
    required this.apiKeyConfigured,
    this.appVersion = '1.0',
  });

  factory OverlayStatus.empty() => const OverlayStatus(
        overlayGranted: false,
        accessibilityGranted: false,
        notificationGranted: false,
        mediaProjectionReady: false,
        serviceRunning: false,
        mode: 'auto',
        actionMode: 'ask_ai',
        apiKeyConfigured: false,
        appVersion: '1.0',
      );

  factory OverlayStatus.fromMap(Map<dynamic, dynamic> map) {
    return OverlayStatus(
      overlayGranted: map['overlayGranted'] == true,
      accessibilityGranted: map['accessibilityGranted'] == true,
      notificationGranted: map['notificationGranted'] == true,
      mediaProjectionReady: map['mediaProjectionReady'] == true,
      serviceRunning: map['serviceRunning'] == true,
      mode: (map['mode'] as String?) ?? 'auto',
      actionMode: (map['actionMode'] as String?) ?? 'ask_ai',
      apiKeyConfigured: map['apiKeyConfigured'] == true,
      appVersion: (map['appVersion'] as String?) ?? '1.0',
    );
  }

  final bool overlayGranted;
  final bool accessibilityGranted;
  final bool notificationGranted;
  final bool mediaProjectionReady;
  final bool serviceRunning;
  final String mode;
  final String actionMode;
  final bool apiKeyConfigured;
  final String appVersion;

  OverlayStatus copyWith({
    bool? overlayGranted,
    bool? accessibilityGranted,
    bool? notificationGranted,
    bool? mediaProjectionReady,
    bool? serviceRunning,
    String? mode,
    String? actionMode,
    bool? apiKeyConfigured,
    String? appVersion,
  }) {
    return OverlayStatus(
      overlayGranted: overlayGranted ?? this.overlayGranted,
      accessibilityGranted: accessibilityGranted ?? this.accessibilityGranted,
      notificationGranted: notificationGranted ?? this.notificationGranted,
      mediaProjectionReady: mediaProjectionReady ?? this.mediaProjectionReady,
      serviceRunning: serviceRunning ?? this.serviceRunning,
      mode: mode ?? this.mode,
      actionMode: actionMode ?? this.actionMode,
      apiKeyConfigured: apiKeyConfigured ?? this.apiKeyConfigured,
      appVersion: appVersion ?? this.appVersion,
    );
  }
}

class AiSettingsModel {
  static const String defaultSystemPrompt =
      'Kamu adalah asisten akademik berbahasa Indonesia yang teliti. '
      'Analisis setiap soal secara objektif berdasarkan fakta, rumus, atau konteks bacaan yang tersedia. '
      'Untuk soal uraian, tulis jawaban langsung pada intinya tanpa kalimat pembuka.';

  const AiSettingsModel({
    required this.baseUrl,
    required this.apiKey,
    required this.textModel,
    required this.visionModel,
    required this.visionRouting,
    required this.actionMode,
    this.systemPrompt = defaultSystemPrompt,
    this.reasoningEffort = 'medium',
  });

  factory AiSettingsModel.defaults() => const AiSettingsModel(
        baseUrl: 'https://openrouter.ai/api/v1',
        apiKey: '',
        textModel: 'deepseek/deepseek-chat',
        visionModel: 'google/gemini-2.5-flash',
        visionRouting: 'hybrid',
        actionMode: 'ask_ai',
        systemPrompt: defaultSystemPrompt,
        reasoningEffort: 'medium',
      );

  factory AiSettingsModel.fromMap(Map<dynamic, dynamic> map) {
    final rawPrompt = (map['systemPrompt'] as String?)?.trim() ?? '';
    final rawEffort = (map['reasoningEffort'] as String?)?.trim().toLowerCase() ?? 'medium';
    final normalizedEffort = (rawEffort == 'low' || rawEffort == 'high') ? rawEffort : 'medium';
    return AiSettingsModel(
      baseUrl: (map['baseUrl'] as String?) ?? 'https://openrouter.ai/api/v1',
      apiKey: (map['apiKey'] as String?) ?? '',
      textModel: (map['textModel'] as String?) ?? 'deepseek/deepseek-chat',
      visionModel: (map['visionModel'] as String?) ?? 'google/gemini-2.5-flash',
      visionRouting: (map['visionRouting'] as String?) ?? 'hybrid',
      actionMode: (map['actionMode'] as String?) ?? 'ask_ai',
      systemPrompt: rawPrompt.isEmpty ? defaultSystemPrompt : rawPrompt,
      reasoningEffort: normalizedEffort,
    );
  }

  final String baseUrl;
  final String apiKey;
  final String textModel;
  final String visionModel;
  final String visionRouting; // 'hybrid' | 'always_vision' | 'text_only'
  final String actionMode; // 'copy' | 'ask_ai' | 'auto_answer'
  final String systemPrompt;
  final String reasoningEffort; // 'low' | 'medium' | 'high'

  Map<String, dynamic> toMap() => {
        'baseUrl': baseUrl,
        'apiKey': apiKey,
        'textModel': textModel,
        'visionModel': visionModel,
        'visionRouting': visionRouting,
        'actionMode': actionMode,
        'systemPrompt': systemPrompt,
        'reasoningEffort': reasoningEffort,
      };

  AiSettingsModel copyWith({
    String? baseUrl,
    String? apiKey,
    String? textModel,
    String? visionModel,
    String? visionRouting,
    String? actionMode,
    String? systemPrompt,
    String? reasoningEffort,
  }) {
    return AiSettingsModel(
      baseUrl: baseUrl ?? this.baseUrl,
      apiKey: apiKey ?? this.apiKey,
      textModel: textModel ?? this.textModel,
      visionModel: visionModel ?? this.visionModel,
      visionRouting: visionRouting ?? this.visionRouting,
      actionMode: actionMode ?? this.actionMode,
      systemPrompt: systemPrompt ?? this.systemPrompt,
      reasoningEffort: reasoningEffort ?? this.reasoningEffort,
    );
  }
}

class SessionCacheStatus {
  const SessionCacheStatus({
    required this.hasActiveSession,
    required this.sessionId,
    required this.turnCount,
    required this.remainingMinutes,
    required this.cachedTokens,
    required this.promptTokens,
  });

  factory SessionCacheStatus.empty() => const SessionCacheStatus(
        hasActiveSession: false,
        sessionId: '',
        turnCount: 0,
        remainingMinutes: 0,
        cachedTokens: 0,
        promptTokens: 0,
      );

  factory SessionCacheStatus.fromMap(Map<dynamic, dynamic> map) {
    return SessionCacheStatus(
      hasActiveSession: map['hasActiveSession'] == true,
      sessionId: (map['sessionId'] as String?) ?? '',
      turnCount: (map['turnCount'] as num?)?.toInt() ?? 0,
      remainingMinutes: (map['remainingMinutes'] as num?)?.toInt() ?? 0,
      cachedTokens: (map['cachedTokens'] as num?)?.toInt() ?? 0,
      promptTokens: (map['promptTokens'] as num?)?.toInt() ?? 0,
    );
  }

  final bool hasActiveSession;
  final String sessionId;
  final int turnCount;
  final int remainingMinutes;
  final int cachedTokens;
  final int promptTokens;
}

class ActivationStatus {
  const ActivationStatus({
    required this.activated,
    this.subject = '',
    this.issuedAt = 0,
    this.expiresAt = 0,
    this.error = '',
  });

  factory ActivationStatus.locked([String error = '']) => ActivationStatus(
        activated: false,
        error: error,
      );

  factory ActivationStatus.fromMap(Map<dynamic, dynamic> map) {
    return ActivationStatus(
      activated: map['activated'] == true,
      subject: (map['subject'] as String?) ?? '',
      issuedAt: (map['issuedAt'] as num?)?.toInt() ?? 0,
      expiresAt: (map['expiresAt'] as num?)?.toInt() ?? 0,
      error: (map['error'] as String?) ?? '',
    );
  }

  final bool activated;
  final String subject;
  final int issuedAt;
  final int expiresAt;
  final String error;
}

class CaptureRecord {
  const CaptureRecord({
    required this.id,
    required this.timestamp,
    required this.requestedMode,
    required this.detectedType,
    required this.question,
    required this.options,
    required this.formattedText,
    required this.rawText,
    required this.flagSecureBlocked,
    required this.copied,
    this.aiAnswer = '',
    this.aiReasoning = '',
    this.cachedTokens = 0,
    this.promptTokens = 0,
    this.autoActionStatus = '',
  });

  factory CaptureRecord.fromJsonString(String jsonStr) {
    final map = jsonDecode(jsonStr) as Map<String, dynamic>;
    return CaptureRecord.fromMap(map);
  }

  factory CaptureRecord.fromMap(Map<String, dynamic> map) {
    final rawOptions = map['options'];
    final options = rawOptions is List
        ? rawOptions.map((item) => item.toString()).toList()
        : <String>[];

    return CaptureRecord(
      id: (map['id'] ?? '').toString(),
      timestamp: (map['timestamp'] as num?)?.toInt() ?? 0,
      requestedMode: (map['requestedMode'] as String?) ?? 'auto',
      detectedType: (map['detectedType'] as String?) ?? 'Essay',
      question: (map['question'] as String?) ?? '',
      options: options,
      formattedText: (map['formattedText'] as String?) ?? '',
      rawText: (map['rawText'] as String?) ?? '',
      flagSecureBlocked: map['flagSecureBlocked'] == true,
      copied: map['copied'] == true,
      aiAnswer: (map['aiAnswer'] as String?) ?? '',
      aiReasoning: (map['aiReasoning'] as String?) ?? '',
      cachedTokens: (map['cachedTokens'] as num?)?.toInt() ?? 0,
      promptTokens: (map['promptTokens'] as num?)?.toInt() ?? 0,
      autoActionStatus: (map['autoActionStatus'] as String?) ?? '',
    );
  }

  static List<CaptureRecord> decodeList(String jsonStr) {
    if (jsonStr.trim().isEmpty) return [];
    final decoded = jsonDecode(jsonStr);
    if (decoded is! List) return [];
    return decoded
        .whereType<Map>()
        .map((item) => CaptureRecord.fromMap(Map<String, dynamic>.from(item)))
        .toList();
  }

  final String id;
  final int timestamp;
  final String requestedMode;
  final String detectedType;
  final String question;
  final List<String> options;
  final String formattedText;
  final String rawText;
  final bool flagSecureBlocked;
  final bool copied;
  final String aiAnswer;
  final String aiReasoning;
  final int cachedTokens;
  final int promptTokens;
  final String autoActionStatus;
}
