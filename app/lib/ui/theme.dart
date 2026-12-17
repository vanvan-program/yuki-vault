import 'package:material_ui/material_ui.dart';

// 品牌与中性色
const ink = Color(0xFF111827);
const inkSoft = Color(0xFF374151);
const navy = ink;
const navyHover = Color(0xFF1F2937);
const navyActive = Color(0xFF0F766E);
const navyMuted = Color(0xFF9CA3AF);
const accent = Color(0xFF0F766E);
const accentSoft = Color(0xFFE7F3F1);
const bg = Color(0xFFF5F6F8);
const surface = Colors.white;
const border = Color(0xFFE5E7EB);
const textMain = Color(0xFF111827);
const textMuted = Color(0xFF6B7280);
const success = Color(0xFF15803D);
const successBg = Color(0xFFEAF6EE);
const danger = Color(0xFFB91C1C);
const dangerBg = Color(0xFFFDECEC);
const warn = Color(0xFFB45309);
const warnBg = Color(0xFFFFF4E5);
const infoBg = Color(0xFFEEF2FF);
const primaryBlue = Color(0xFF4338CA);

ThemeData buildAppTheme() {
  final scheme = ColorScheme.fromSeed(seedColor: accent).copyWith(
    primary: accent,
    onPrimary: Colors.white,
    surface: Colors.white,
    onSurface: textMain,
    outline: border,
  );
  return ThemeData(
    useMaterial3: true,
    colorScheme: scheme,
    scaffoldBackgroundColor: bg,
    fontFamilyFallback: const ['Microsoft YaHei UI', 'PingFang SC', 'Noto Sans SC', 'sans-serif'],
    dividerColor: border,
    splashFactory: InkSparkle.splashFactory,
    inputDecorationTheme: InputDecorationTheme(
      filled: true,
      fillColor: const Color(0xFFF7F8FA),
      contentPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 14),
      hintStyle: const TextStyle(color: Color(0xFF9CA3AF), fontSize: 14),
      labelStyle: const TextStyle(color: textMuted, fontSize: 13),
      floatingLabelStyle: const TextStyle(color: accent, fontSize: 13),
      enabledBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(14),
        borderSide: const BorderSide(color: Color(0xFFE5E7EB)),
      ),
      focusedBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(14),
        borderSide: const BorderSide(color: accent, width: 1.6),
      ),
      errorBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(14),
        borderSide: const BorderSide(color: danger),
      ),
    ),
    filledButtonTheme: FilledButtonThemeData(
      style: FilledButton.styleFrom(
        backgroundColor: ink,
        foregroundColor: Colors.white,
        disabledBackgroundColor: const Color(0xFFD1D5DB),
        disabledForegroundColor: Colors.white,
        minimumSize: const Size(0, 50),
        elevation: 0,
        padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 14),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
        textStyle: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
      ),
    ),
    outlinedButtonTheme: OutlinedButtonThemeData(
      style: OutlinedButton.styleFrom(
        foregroundColor: ink,
        backgroundColor: Colors.white,
        minimumSize: const Size(0, 44),
        side: const BorderSide(color: Color(0xFFDDE1E7)),
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(13)),
        textStyle: const TextStyle(fontSize: 13.5, fontWeight: FontWeight.w500),
      ),
    ),
    textButtonTheme: TextButtonThemeData(
      style: TextButton.styleFrom(
        foregroundColor: accent,
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
        textStyle: const TextStyle(fontSize: 13.5, fontWeight: FontWeight.w600),
      ),
    ),
    segmentedButtonTheme: SegmentedButtonThemeData(
      style: ButtonStyle(
        visualDensity: VisualDensity.standard,
        tapTargetSize: MaterialTapTargetSize.shrinkWrap,
        backgroundColor: WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.selected)) return accentSoft;
          return Colors.white;
        }),
        foregroundColor: WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.selected)) return accent;
          return inkSoft;
        }),
        side: WidgetStateProperty.all(const BorderSide(color: Color(0xFFDDE1E7))),
        textStyle: WidgetStateProperty.all(const TextStyle(fontSize: 13.5, fontWeight: FontWeight.w600)),
        padding: WidgetStateProperty.all(const EdgeInsets.symmetric(horizontal: 8, vertical: 12)),
        shape: WidgetStateProperty.all(RoundedRectangleBorder(borderRadius: BorderRadius.circular(12))),
      ),
    ),
    navigationBarTheme: NavigationBarThemeData(
      backgroundColor: Colors.white,
      elevation: 0,
      height: 68,
      indicatorColor: accentSoft,
      labelBehavior: NavigationDestinationLabelBehavior.alwaysShow,
      iconTheme: WidgetStateProperty.resolveWith((states) {
        return IconThemeData(size: 24, color: states.contains(WidgetState.selected) ? accent : textMuted);
      }),
      labelTextStyle: WidgetStateProperty.resolveWith((states) {
        return TextStyle(
          fontSize: 11.5,
          fontWeight: states.contains(WidgetState.selected) ? FontWeight.w700 : FontWeight.w500,
          color: states.contains(WidgetState.selected) ? accent : textMuted,
        );
      }),
    ),
    checkboxTheme: CheckboxThemeData(
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(5)),
      side: const BorderSide(color: Color(0xFFB6BDC7), width: 1.5),
    ),
    dialogTheme: DialogThemeData(
      backgroundColor: Colors.white,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
    ),
    textSelectionTheme: const TextSelectionThemeData(cursorColor: accent),
  );
}

/// 结果状态标签。
({String label, Color fg, Color bg}) statusBadge(String status) => switch (status) {
      'ok' => (label: '已完成', fg: success, bg: successBg),
      'reused' => (label: '已存在', fg: success, bg: successBg),
      'regenerated' => (label: '已重新生成', fg: success, bg: successBg),
      'needs_user_choice' => (label: '需要你选择', fg: warn, bg: warnBg),
      'needs_confirmation' => (label: '需要确认', fg: warn, bg: warnBg),
      'blocked' => (label: '已停止', fg: danger, bg: dangerBg),
      'duplicate_task' => (label: '正在处理', fg: primaryBlue, bg: infoBg),
      'cancelled' => (label: '已取消', fg: warn, bg: warnBg),
      'error' => (label: '保存失败', fg: danger, bg: dangerBg),
      _ => (label: status, fg: primaryBlue, bg: infoBg),
    };

/// 超限时的处理选项文案。
String choiceLabel(String choice) => switch (choice) {
      'continue' => '继续压缩',
      'keep_mp4' => '只保留视频',
      'cancel' => '取消',
      'adjust_cap' => '调高大小上限…',
      _ => choice,
    };
