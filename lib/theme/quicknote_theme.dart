import 'package:flutter/material.dart';

@immutable
class QuickNotePalette extends ThemeExtension<QuickNotePalette> {
  const QuickNotePalette({
    required this.canvas,
    required this.well,
    required this.surface,
    required this.inkPrimary,
    required this.inkSecondary,
    required this.borderStrong,
    required this.ruleHairline,
    required this.accent,
    required this.accentText,
    required this.accentTint,
    required this.accentOnTint,
    required this.readyTint,
    required this.readyInk,
    required this.errorTint,
    required this.errorInk,
  });

  final Color canvas;
  final Color well;
  final Color surface;
  final Color inkPrimary;
  final Color inkSecondary;
  final Color borderStrong;
  final Color ruleHairline;
  final Color accent;
  final Color accentText;
  final Color accentTint;
  final Color accentOnTint;
  final Color readyTint;
  final Color readyInk;
  final Color errorTint;
  final Color errorInk;

  static const light = QuickNotePalette(
    canvas: Color(0xFFFAF8F5),
    well: Color(0xFFF2EFE9),
    surface: Color(0xFFFFFFFF),
    inkPrimary: Color(0xFF18181B),
    inkSecondary: Color(0xFF52525B),
    borderStrong: Color(0xFF78716C),
    ruleHairline: Color(0xFFD6D1C7),
    accent: Color(0xFF1D4ED8),
    accentText: Color(0xFF1D4ED8),
    accentTint: Color(0xFFEFF6FF),
    accentOnTint: Color(0xFF1E3A8A),
    readyTint: Color(0xFFDCFCE7),
    readyInk: Color(0xFF166534),
    errorTint: Color(0xFFFEF2F2),
    errorInk: Color(0xFF991B1B),
  );

  static const dark = QuickNotePalette(
    canvas: Color(0xFF141413),
    well: Color(0xFF1E1E1C),
    surface: Color(0xFF252522),
    inkPrimary: Color(0xFFF5F3EE),
    inkSecondary: Color(0xFFB8B4AA),
    borderStrong: Color(0xFF9A958B),
    ruleHairline: Color(0xFF33322E),
    accent: Color(0xFF2563EB),
    accentText: Color(0xFF93C5FD),
    accentTint: Color(0xFF172554),
    accentOnTint: Color(0xFFDBEAFE),
    readyTint: Color(0xFF132A1C),
    readyInk: Color(0xFF86EFAC),
    errorTint: Color(0xFF2D1618),
    errorInk: Color(0xFFFCA5A5),
  );

  static QuickNotePalette of(BuildContext context) {
    return Theme.of(context).extension<QuickNotePalette>() ?? light;
  }

  @override
  QuickNotePalette copyWith({
    Color? canvas,
    Color? well,
    Color? surface,
    Color? inkPrimary,
    Color? inkSecondary,
    Color? borderStrong,
    Color? ruleHairline,
    Color? accent,
    Color? accentText,
    Color? accentTint,
    Color? accentOnTint,
    Color? readyTint,
    Color? readyInk,
    Color? errorTint,
    Color? errorInk,
  }) {
    return QuickNotePalette(
      canvas: canvas ?? this.canvas,
      well: well ?? this.well,
      surface: surface ?? this.surface,
      inkPrimary: inkPrimary ?? this.inkPrimary,
      inkSecondary: inkSecondary ?? this.inkSecondary,
      borderStrong: borderStrong ?? this.borderStrong,
      ruleHairline: ruleHairline ?? this.ruleHairline,
      accent: accent ?? this.accent,
      accentText: accentText ?? this.accentText,
      accentTint: accentTint ?? this.accentTint,
      accentOnTint: accentOnTint ?? this.accentOnTint,
      readyTint: readyTint ?? this.readyTint,
      readyInk: readyInk ?? this.readyInk,
      errorTint: errorTint ?? this.errorTint,
      errorInk: errorInk ?? this.errorInk,
    );
  }

  @override
  QuickNotePalette lerp(ThemeExtension<QuickNotePalette>? other, double t) {
    if (other is! QuickNotePalette) return this;
    return QuickNotePalette(
      canvas: Color.lerp(canvas, other.canvas, t)!,
      well: Color.lerp(well, other.well, t)!,
      surface: Color.lerp(surface, other.surface, t)!,
      inkPrimary: Color.lerp(inkPrimary, other.inkPrimary, t)!,
      inkSecondary: Color.lerp(inkSecondary, other.inkSecondary, t)!,
      borderStrong: Color.lerp(borderStrong, other.borderStrong, t)!,
      ruleHairline: Color.lerp(ruleHairline, other.ruleHairline, t)!,
      accent: Color.lerp(accent, other.accent, t)!,
      accentText: Color.lerp(accentText, other.accentText, t)!,
      accentTint: Color.lerp(accentTint, other.accentTint, t)!,
      accentOnTint: Color.lerp(accentOnTint, other.accentOnTint, t)!,
      readyTint: Color.lerp(readyTint, other.readyTint, t)!,
      readyInk: Color.lerp(readyInk, other.readyInk, t)!,
      errorTint: Color.lerp(errorTint, other.errorTint, t)!,
      errorInk: Color.lerp(errorInk, other.errorInk, t)!,
    );
  }
}

class QuickNoteTheme {
  static const List<String> editorialSerifFallback = ['Georgia', 'serif'];

  static TextStyle serifTitle(
    BuildContext context, {
    double size = 22,
    FontWeight weight = FontWeight.w700,
  }) {
    final p = QuickNotePalette.of(context);
    return TextStyle(
      fontFamily: 'serif',
      fontFamilyFallback: editorialSerifFallback,
      fontSize: size,
      fontWeight: weight,
      letterSpacing: -0.3,
      height: 1.25,
      color: p.inkPrimary,
    );
  }

  static ThemeData build(Brightness brightness) {
    final isDark = brightness == Brightness.dark;
    final p = isDark ? QuickNotePalette.dark : QuickNotePalette.light;

    final baseCursor = WidgetStateProperty.resolveWith<MouseCursor>((states) {
      if (states.contains(WidgetState.disabled)) {
        return SystemMouseCursors.forbidden;
      }
      return SystemMouseCursors.click;
    });

    final colorScheme = ColorScheme(
      brightness: brightness,
      primary: p.accent,
      onPrimary: Colors.white,
      primaryContainer: p.accentTint,
      onPrimaryContainer: p.accentOnTint,
      secondary: p.inkSecondary,
      onSecondary: p.canvas,
      secondaryContainer: p.well,
      onSecondaryContainer: p.inkPrimary,
      error: p.errorInk,
      onError: p.canvas,
      surface: p.canvas,
      onSurface: p.inkPrimary,
      outline: p.borderStrong,
      outlineVariant: p.ruleHairline,
    );

    return ThemeData(
      useMaterial3: true,
      brightness: brightness,
      colorScheme: colorScheme,
      scaffoldBackgroundColor: p.canvas,
      dividerColor: p.ruleHairline,
      splashFactory: InkRipple.splashFactory,
      materialTapTargetSize: MaterialTapTargetSize.padded,
      extensions: [p],
      appBarTheme: AppBarTheme(
        backgroundColor: p.canvas,
        surfaceTintColor: Colors.transparent,
        foregroundColor: p.inkPrimary,
        elevation: 0,
        scrolledUnderElevation: 0,
      ),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: p.surface,
        contentPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 13),
        hintStyle: TextStyle(color: p.inkSecondary, fontSize: 14),
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(8),
          borderSide: BorderSide(color: p.borderStrong, width: 1),
        ),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(8),
          borderSide: BorderSide(color: p.borderStrong, width: 1),
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(8),
          borderSide: BorderSide(color: p.accentText, width: 2),
        ),
        errorBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(8),
          borderSide: BorderSide(color: p.errorInk, width: 1.5),
        ),
      ),
      filledButtonTheme: FilledButtonThemeData(
        style: ButtonStyle(
          mouseCursor: baseCursor,
          minimumSize: const WidgetStatePropertyAll(Size(48, 46)),
          padding: const WidgetStatePropertyAll(
            EdgeInsets.symmetric(horizontal: 16, vertical: 12),
          ),
          elevation: const WidgetStatePropertyAll(0),
          backgroundColor: WidgetStateProperty.resolveWith((states) {
            if (states.contains(WidgetState.disabled)) {
              return p.well;
            }
            return p.accent;
          }),
          foregroundColor: WidgetStateProperty.resolveWith((states) {
            if (states.contains(WidgetState.disabled)) {
              return p.inkSecondary;
            }
            return Colors.white;
          }),
          shape: WidgetStateProperty.resolveWith((states) {
            final focused = states.contains(WidgetState.focused);
            return RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(8),
              side: focused
                  ? BorderSide(color: p.inkPrimary, width: 2)
                  : BorderSide.none,
            );
          }),
        ),
      ),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: ButtonStyle(
          mouseCursor: baseCursor,
          minimumSize: const WidgetStatePropertyAll(Size(48, 44)),
          padding: const WidgetStatePropertyAll(
            EdgeInsets.symmetric(horizontal: 14, vertical: 10),
          ),
          foregroundColor: WidgetStateProperty.resolveWith((states) {
            if (states.contains(WidgetState.disabled)) {
              return p.inkSecondary;
            }
            return p.inkPrimary;
          }),
          backgroundColor: WidgetStateProperty.resolveWith((states) {
            if (states.contains(WidgetState.pressed) ||
                states.contains(WidgetState.hovered)) {
              return p.well;
            }
            return Colors.transparent;
          }),
          side: WidgetStateProperty.resolveWith((states) {
            if (states.contains(WidgetState.focused)) {
              return BorderSide(color: p.accentText, width: 2);
            }
            return BorderSide(color: p.borderStrong, width: 1);
          }),
          shape: WidgetStatePropertyAll(
            RoundedRectangleBorder(borderRadius: BorderRadius.circular(8)),
          ),
        ),
      ),
      textButtonTheme: TextButtonThemeData(
        style: ButtonStyle(
          mouseCursor: baseCursor,
          minimumSize: const WidgetStatePropertyAll(Size(48, 44)),
          foregroundColor: WidgetStatePropertyAll(p.accentText),
          shape: WidgetStateProperty.resolveWith((states) {
            final focused = states.contains(WidgetState.focused);
            return RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(8),
              side: focused
                  ? BorderSide(color: p.accentText, width: 2)
                  : BorderSide.none,
            );
          }),
        ),
      ),
      iconButtonTheme: IconButtonThemeData(
        style: ButtonStyle(
          mouseCursor: baseCursor,
          minimumSize: const WidgetStatePropertyAll(Size(48, 48)),
          foregroundColor: WidgetStatePropertyAll(p.inkPrimary),
          shape: WidgetStateProperty.resolveWith((states) {
            final focused = states.contains(WidgetState.focused);
            return RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(8),
              side: focused
                  ? BorderSide(color: p.accentText, width: 2)
                  : BorderSide.none,
            );
          }),
        ),
      ),
      navigationBarTheme: NavigationBarThemeData(
        backgroundColor: p.canvas,
        surfaceTintColor: Colors.transparent,
        indicatorColor: p.well,
        indicatorShape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(8),
          side: BorderSide(color: p.borderStrong, width: 1),
        ),
        labelTextStyle: WidgetStateProperty.resolveWith((states) {
          final selected = states.contains(WidgetState.selected);
          return TextStyle(
            fontSize: 12,
            fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
            color: selected ? p.inkPrimary : p.inkSecondary,
          );
        }),
        iconTheme: WidgetStateProperty.resolveWith((states) {
          final selected = states.contains(WidgetState.selected);
          return IconThemeData(
            size: 21,
            color: selected ? p.accentText : p.inkSecondary,
          );
        }),
      ),
      navigationRailTheme: NavigationRailThemeData(
        backgroundColor: p.canvas,
        indicatorColor: p.well,
        indicatorShape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(8),
          side: BorderSide(color: p.borderStrong, width: 1),
        ),
        selectedIconTheme: IconThemeData(color: p.accentText, size: 21),
        unselectedIconTheme: IconThemeData(color: p.inkSecondary, size: 21),
        selectedLabelTextStyle: TextStyle(
          fontSize: 12.5,
          fontWeight: FontWeight.w700,
          color: p.inkPrimary,
        ),
        unselectedLabelTextStyle: TextStyle(
          fontSize: 12.5,
          fontWeight: FontWeight.w500,
          color: p.inkSecondary,
        ),
      ),
      snackBarTheme: SnackBarThemeData(
        behavior: SnackBarBehavior.floating,
        backgroundColor: p.inkPrimary,
        contentTextStyle: TextStyle(
          color: p.canvas,
          fontSize: 13.5,
          fontWeight: FontWeight.w500,
        ),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(8)),
      ),
    );
  }
}
