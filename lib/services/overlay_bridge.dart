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
      final result = await _methodChannel.invokeMethod<Map<dynamic, dynamic>>('getStatus');
      if (result == null) return OverlayStatus.empty();
      return OverlayStatus.fromMap(result);
    } on MissingPluginException {
      return OverlayStatus.empty();
    } on PlatformException {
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
      // Ignore on unsupported platforms (e.g. unit tests / web)
    }
  }

  Future<List<CaptureRecord>> getHistory() async {
    try {
      final raw = await _methodChannel.invokeMethod<String>('getHistory') ?? '[]';
      return CaptureRecord.decodeList(raw);
    } on MissingPluginException {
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
}
