import 'dart:convert';

class OverlayStatus {
  const OverlayStatus({
    required this.overlayGranted,
    required this.notificationGranted,
    required this.mediaProjectionReady,
    required this.serviceRunning,
    required this.mode,
  });

  factory OverlayStatus.empty() => const OverlayStatus(
        overlayGranted: false,
        notificationGranted: false,
        mediaProjectionReady: false,
        serviceRunning: false,
        mode: 'auto',
      );

  factory OverlayStatus.fromMap(Map<dynamic, dynamic> map) {
    return OverlayStatus(
      overlayGranted: map['overlayGranted'] == true,
      notificationGranted: map['notificationGranted'] == true,
      mediaProjectionReady: map['mediaProjectionReady'] == true,
      serviceRunning: map['serviceRunning'] == true,
      mode: (map['mode'] as String?) ?? 'auto',
    );
  }

  final bool overlayGranted;
  final bool notificationGranted;
  final bool mediaProjectionReady;
  final bool serviceRunning;
  final String mode;

  OverlayStatus copyWith({
    bool? overlayGranted,
    bool? notificationGranted,
    bool? mediaProjectionReady,
    bool? serviceRunning,
    String? mode,
  }) {
    return OverlayStatus(
      overlayGranted: overlayGranted ?? this.overlayGranted,
      notificationGranted: notificationGranted ?? this.notificationGranted,
      mediaProjectionReady: mediaProjectionReady ?? this.mediaProjectionReady,
      serviceRunning: serviceRunning ?? this.serviceRunning,
      mode: mode ?? this.mode,
    );
  }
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
}
