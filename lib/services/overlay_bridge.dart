import 'dart:async';
import 'package:flutter/services.dart';
import '../models/capture_record.dart';

class OverlayBridge {
  static const MethodChannel _methodChannel = MethodChannel('com.example.quicknote/overlay');
  static const EventChannel _eventChannel = EventChannel('com.example.quicknote/events');

  Stream<Map<String, dynamic>> get events {
    return _eventChannel
        .receiveBroadcastStream()
        .map((event) => Map<String, dynamic>.from(event as Map))
        .handleError((_) {});
  }

  Future<OverlayStatus> getStatus() async {
    try {
      final result = await _methodChannel
          .invokeMethod<Map<dynamic, dynamic>>('getStatus')
          .timeout(const Duration(seconds: 2));
      if (result == null) return OverlayStatus.empty();
      return OverlayStatus.fromMap(result);
    } on MissingPluginException {
      return OverlayStatus.empty();
    } on PlatformException {
      return OverlayStatus.empty();
    } on TimeoutException {
      return OverlayStatus.empty();
    }
  }

  Future<bool> requestOverlayPermission() async {
    try {
      return await _methodChannel.invokeMethod<bool>('requestOverlayPermission') ?? false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<bool> requestAccessibilityPermission() async {
    try {
      return await _methodChannel.invokeMethod<bool>('requestAccessibilityPermission') ?? false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<bool> requestNotificationPermission() async {
    try {
      return await _methodChannel.invokeMethod<bool>('requestNotificationPermission') ?? false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<bool> requestMediaProjection() async {
    try {
      return await _methodChannel.invokeMethod<bool>('requestMediaProjection') ?? false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<bool> startFloatingService({String mode = 'auto'}) async {
    try {
      return await _methodChannel.invokeMethod<bool>(
            'startFloatingService',
            {'mode': mode},
          ) ??
          false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<bool> stopFloatingService() async {
    try {
      return await _methodChannel.invokeMethod<bool>('stopFloatingService') ?? false;
    } on MissingPluginException {
      return false;
    }
  }

  Future<void> setExtractionMode(String mode) async {
    try {
      await _methodChannel.invokeMethod<bool>('setExtractionMode', {'mode': mode});
    } on MissingPluginException {
      // Ignore on unsupported platforms
    }
  }

  Future<AiSettingsModel> getAiConfig() async {
    try {
      final map = await _methodChannel
          .invokeMethod<Map<dynamic, dynamic>>('getAiConfig')
          .timeout(const Duration(seconds: 2));
      if (map == null) return AiSettingsModel.defaults();
      return AiSettingsModel.fromMap(map);
    } on MissingPluginException {
      return AiSettingsModel.defaults();
    } on TimeoutException {
      return AiSettingsModel.defaults();
    }
  }

  Future<void> saveAiConfig(AiSettingsModel settings) async {
    try {
      await _methodChannel.invokeMethod<bool>('saveAiConfig', settings.toMap());
    } on MissingPluginException {
      // Ignore on unsupported platforms
    }
  }

  Future<({bool success, String message})> testAiConnection(AiSettingsModel settings) async {
    try {
      final res = await _methodChannel.invokeMethod<Map<dynamic, dynamic>>(
        'testAiConnection',
        settings.toMap(),
      );
      if (res == null) {
        return (success: false, message: 'Tidak ada respons dari native layer');
      }
      return (
        success: res['success'] == true,
        message: (res['message'] as String?) ?? '',
      );
    } on MissingPluginException {
      return (success: false, message: 'Hanya tersedia di perangkat Android');
    } on PlatformException catch (e) {
      return (success: false, message: e.message ?? 'Error koneksi');
    }
  }

  Future<List<CaptureRecord>> getHistory() async {
    try {
      final raw = await _methodChannel
              .invokeMethod<String>('getHistory')
              .timeout(const Duration(seconds: 2)) ??
          '[]';
      return CaptureRecord.decodeList(raw);
    } on MissingPluginException {
      return [];
    } on TimeoutException {
      return [];
    }
  }

  Future<void> clearHistory() async {
    try {
      await _methodChannel.invokeMethod<bool>('clearHistory');
    } on MissingPluginException {
      // Ignore on unsupported platforms
    }
  }

  Future<String> getThemeMode() async {
    try {
      return await _methodChannel
              .invokeMethod<String>('getThemeMode')
              .timeout(const Duration(seconds: 2)) ??
          'light';
    } on MissingPluginException {
      return 'light';
    } on TimeoutException {
      return 'light';
    }
  }

  Future<void> setThemeMode(String mode) async {
    try {
      await _methodChannel.invokeMethod<bool>('setThemeMode', {'mode': mode});
    } on MissingPluginException {
      // Ignore on unsupported platforms
    }
  }

  Future<SessionCacheStatus> getSessionCacheStatus() async {
    try {
      final map = await _methodChannel
          .invokeMethod<Map<dynamic, dynamic>>('getSessionCacheStatus')
          .timeout(const Duration(seconds: 2));
      if (map == null) return SessionCacheStatus.empty();
      return SessionCacheStatus.fromMap(map);
    } on MissingPluginException {
      return SessionCacheStatus.empty();
    } on PlatformException {
      return SessionCacheStatus.empty();
    } on TimeoutException {
      return SessionCacheStatus.empty();
    }
  }

  Future<SessionCacheStatus> resetSessionCache() async {
    try {
      final map = await _methodChannel
          .invokeMethod<Map<dynamic, dynamic>>('resetSessionCache')
          .timeout(const Duration(seconds: 2));
      if (map == null) return SessionCacheStatus.empty();
      return SessionCacheStatus.fromMap(map);
    } on MissingPluginException {
      return SessionCacheStatus.empty();
    } on PlatformException {
      return SessionCacheStatus.empty();
    } on TimeoutException {
      return SessionCacheStatus.empty();
    }
  }

  Future<ActivationStatus> getActivationStatus() async {
    try {
      final map = await _methodChannel
          .invokeMethod<Map<dynamic, dynamic>>('getActivationStatus')
          .timeout(const Duration(seconds: 2));
      if (map == null) return ActivationStatus.locked();
      return ActivationStatus.fromMap(map);
    } on MissingPluginException {
      return ActivationStatus.locked();
    } on PlatformException {
      return ActivationStatus.locked();
    } on TimeoutException {
      return ActivationStatus.locked();
    }
  }

  Future<ActivationStatus> activateToken(String token) async {
    try {
      final map = await _methodChannel
          .invokeMethod<Map<dynamic, dynamic>>(
            'activateToken',
            {'token': token},
          )
          .timeout(const Duration(seconds: 3));
      if (map == null) {
        return ActivationStatus.locked('Tidak ada respons verifikasi.');
      }
      return ActivationStatus.fromMap(map);
    } on MissingPluginException {
      return ActivationStatus.locked('Verifikasi token hanya tersedia di Android.');
    } on PlatformException catch (e) {
      return ActivationStatus.locked(e.message ?? 'Verifikasi token gagal.');
    } on TimeoutException {
      return ActivationStatus.locked('Waktu verifikasi habis.');
    }
  }

  Future<ActivationStatus> deactivateToken() async {
    try {
      final map = await _methodChannel
          .invokeMethod<Map<dynamic, dynamic>>('deactivateToken')
          .timeout(const Duration(seconds: 2));
      if (map == null) return ActivationStatus.locked();
      return ActivationStatus.fromMap(map);
    } on MissingPluginException {
      return ActivationStatus.locked();
    } on PlatformException {
      return ActivationStatus.locked();
    } on TimeoutException {
      return ActivationStatus.locked();
    }
  }
}
