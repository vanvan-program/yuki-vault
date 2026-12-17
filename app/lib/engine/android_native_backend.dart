import 'dart:convert';

import 'package:flutter/services.dart';

import 'engine_models.dart';
import 'outcome_parser.dart';

/// Android 端侧后端：调用 Kotlin 原生引擎（公开嵌入接口解析 → 直连 MP4 下载 → 系统解码 + 内置 GIF89a 编码 → MediaStore 保存）。
class AndroidNativeBackend implements EngineBackend {
  AndroidNativeBackend({MethodChannel? channel}) : _channel = channel ?? const MethodChannel('com.yuki.vault/engine');

  final MethodChannel _channel;

  @override
  String get description => 'Android 原生端侧引擎（syndication + 内置 GIF 编码 + MediaStore）';

  Future<String> _callRaw(String method, [Map<String, dynamic>? args]) async {
    try {
      final res = await _channel.invokeMethod<String>(method, args);
      if (res == null) throw EngineException('Android 引擎没有返回结果（$method）');
      return res;
    } on PlatformException catch (e) {
      throw EngineException(e.message ?? 'Android 引擎调用失败：${e.code}');
    } on MissingPluginException {
      throw EngineException('当前构建未接入 Android 端侧引擎通道（com.yuki.vault/engine）。');
    }
  }

  EngineOutcome _outcome(String raw) => parseOutcome(raw, exitCode: 0);

  @override
  Future<EngineOutcome> fetch({
    required String text,
    required String format,
    required int maxBytes,
    int? index,
    required bool authorized,
    String onOverlimit = 'ask',
  }) async {
    final raw = await _callRaw('fetch', {
      'text': text,
      'format': format,
      'maxBytes': maxBytes,
      'index': index,
      'authorized': authorized,
      'onOverlimit': onOverlimit,
    });
    return _outcome(raw);
  }

  @override
  Future<EngineOutcome> convert({
    required String path,
    required String format,
    required int maxBytes,
    String onOverlimit = 'ask',
  }) async {
    final raw = await _callRaw('convert', {
      'path': path,
      'format': format,
      'maxBytes': maxBytes,
      'onOverlimit': onOverlimit,
    });
    return _outcome(raw);
  }

  @override
  Future<EngineOutcome> resolveTask({required int taskId, required String choice, int? maxBytes}) async {
    final raw = await _callRaw('resolveTask', {
      'taskId': taskId,
      'choice': choice,
      'maxBytes': maxBytes,
    });
    return _outcome(raw);
  }

  @override
  Future<List<HistoryRow>> history() async {
    final raw = await _callRaw('history');
    final list = jsonDecode(raw);
    if (list is! List) throw EngineException('历史列表格式不正确');
    return list.whereType<Map>().map((e) => HistoryRow.fromJson(e.cast<String, dynamic>())).toList();
  }

  @override
  Future<DoctorInfo> doctor() async {
    final raw = await _callRaw('doctor');
    final map = jsonDecode(raw);
    if (map is! Map<String, dynamic>) throw EngineException('诊断信息格式不正确');
    return DoctorInfo.fromJson(map);
  }

  @override
  Future<String> clearHistory() async => (await _callRaw('clearHistory')).trim();

  @override
  Future<String> deleteFiles() async => (await _callRaw('deleteFiles')).trim();

  /// 读取 Android 分享面板传入的文本（读取后清空）。
  Future<String> consumeSharedText() async {
    try {
      return (await _channel.invokeMethod<String>('consumeSharedText')) ?? '';
    } on PlatformException {
      return '';
    } on MissingPluginException {
      return '';
    }
  }

  /// 监听应用运行期间的新分享文本。
  void setSharedTextHandler(void Function(String text)? handler) {
    if (handler == null) {
      _channel.setMethodCallHandler(null);
      return;
    }
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'onSharedText' && call.arguments is String) {
        handler(call.arguments as String);
      }
      return null;
    });
  }

  /// 真实连接解析接口与视频域名，返回逐行诊断结果。
  Future<String> networkCheck() async {    try {
      return (await _channel.invokeMethod<String>('networkCheck')) ?? '';
    } on PlatformException catch (e) {
      throw EngineException(e.message ?? '网络自检失败');
    } on MissingPluginException {
      throw EngineException('当前构建未接入 Android 网络自检。');
    }
  }

  /// 最近一次保存/转换任务的完整诊断日志（GIF 失败时用于定位）。
  Future<String> diagnosticLog() async {
    try {
      return (await _channel.invokeMethod<String>('diagnosticLog')) ?? '';
    } on PlatformException catch (e) {
      throw EngineException(e.message ?? '读取诊断日志失败');
    } on MissingPluginException {
      throw EngineException('当前构建未接入 Android 诊断日志。');
    }
  }

  /// 打开系统文件选择器；取消返回 null。
  Future<({String uri, String name, int? size})?> pickFile() async {
    try {
      final res = await _channel.invokeMapMethod<String, dynamic>('pickFile');
      if (res == null) return null;
      final uri = res['uri']?.toString() ?? '';
      if (uri.isEmpty) return null;
      final sizeRaw = res['size'];
      return (
        uri: uri,
        name: res['name']?.toString() ?? 'video.mp4',
        size: sizeRaw is num ? sizeRaw.toInt() : int.tryParse(sizeRaw?.toString() ?? ''),
      );
    } on PlatformException catch (e) {
      throw EngineException(e.message ?? '打开文件选择器失败');
    } on MissingPluginException {
      throw EngineException('当前构建未接入 Android 文件选择器。');
    }
  }
}
