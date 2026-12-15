import 'package:flutter/material.dart';
import 'screens/home_screen.dart';
import 'services/overlay_bridge.dart';
import 'theme/quicknote_theme.dart';

void main() {
  runApp(const QuickNoteApp());
}

class QuickNoteApp extends StatefulWidget {
  const QuickNoteApp({super.key, this.bridge});

  final OverlayBridge? bridge;

  @override
  State<QuickNoteApp> createState() => _QuickNoteAppState();
}

class _QuickNoteAppState extends State<QuickNoteApp> {
  late final OverlayBridge _bridge = widget.bridge ?? OverlayBridge();
  ThemeMode _themeMode = ThemeMode.light;

  @override
  void initState() {
    super.initState();
    _loadSavedTheme();
  }

  Future<void> _loadSavedTheme() async {
    final saved = await _bridge.getThemeMode();
    if (!mounted) return;
    setState(() {
      _themeMode = saved == 'dark' ? ThemeMode.dark : ThemeMode.light;
    });
  }

  Future<void> _toggleThemeMode() async {
    final next = _themeMode == ThemeMode.dark ? ThemeMode.light : ThemeMode.dark;
    setState(() => _themeMode = next);
    await _bridge.setThemeMode(next == ThemeMode.dark ? 'dark' : 'light');
  }

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'QuickNote',
      debugShowCheckedModeBanner: false,
      themeMode: _themeMode,
      theme: QuickNoteTheme.build(Brightness.light),
      darkTheme: QuickNoteTheme.build(Brightness.dark),
      home: HomeScreen(
        bridge: _bridge,
        isDarkMode: _themeMode == ThemeMode.dark,
        onToggleTheme: _toggleThemeMode,
      ),
    );
  }
}
