import 'dart:convert';
import 'dart:io';

/// 应用偏好设置。
///
/// [gifMaxMb]：导出 GIF 的体积上限，单位 MB，保存与转换共用。
class AppSettings {
  AppSettings({this.gifMaxMb = 8});

  double gifMaxMb;

  Map<String, dynamic> toJson() => {'gif_max_mb': gifMaxMb};

  factory AppSettings.fromJson(Map<String, dynamic> j) {
    final raw = j['gif_max_mb'];
    final mb = raw is num ? raw.toDouble() : double.tryParse(raw?.toString() ?? '');
    return AppSettings(gifMaxMb: (mb != null && mb > 0 && mb <= 2000) ? mb : 8);
  }
}

class SettingsStore {
  SettingsStore({String? path}) : path = path ?? _defaultPath();

  final String path;

  static String _defaultPath() =>
      '${Directory.systemTemp.path}${Platform.pathSeparator}yuki_vault_settings.json';

  AppSettings load() {
    try {
      final f = File(path);
      if (f.existsSync()) {
        final map = jsonDecode(f.readAsStringSync());
        if (map is Map<String, dynamic>) return AppSettings.fromJson(map);
      }
    } catch (_) {
      // 配置文件损坏时退回默认值
    }
    return AppSettings();
  }

  void save(AppSettings settings) {
    final f = File(path);
    f.parent.createSync(recursive: true);
    f.writeAsStringSync(const JsonEncoder.withIndent('  ').convert(settings.toJson()));
  }
}
