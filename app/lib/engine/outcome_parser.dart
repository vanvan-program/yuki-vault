import 'dart:convert';

import 'engine_models.dart';

/// 把引擎返回的 JSON 文本解析为 [EngineOutcome]。
///
/// Android 原生引擎与桌面引擎使用同一套字段，因此两端共用这一个解析器。
String _trim(String s) => s.length > 400 ? '${s.substring(0, 400)}…' : s.trim();

EngineOutcome parseOutcome(String stdout, {String stderr = '', int exitCode = 0}) {
  final start = stdout.indexOf('{');
  final end = stdout.lastIndexOf('}');
  if (start < 0 || end <= start) {
    throw EngineException(
      '引擎没有返回可解析的结果：${_trim(stdout)}${stderr.isNotEmpty ? ' | ${_trim(stderr)}' : ''}',
      stderr: stderr,
    );
  }
  try {
    final map = jsonDecode(stdout.substring(start, end + 1));
    if (map is! Map<String, dynamic>) throw const FormatException('结果不是 JSON 对象');
    return EngineOutcome.fromJson(map, exitCode: exitCode, rawStdout: stdout, rawStderr: stderr);
  } on EngineException {
    rethrow;
  } catch (e) {
    throw EngineException('引擎结果解析失败：$e', stderr: stderr);
  }
}
