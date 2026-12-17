/// 处理结果模型（与桌面引擎 yuki_vault.cli --json 的输出对应）与后端抽象。
library;

int? _asInt(dynamic v) {
  if (v == null) return null;
  if (v is int) return v;
  if (v is num) return v.toInt();
  return int.tryParse(v.toString());
}

double? _asDouble(dynamic v) {
  if (v == null) return null;
  if (v is num) return v.toDouble();
  return double.tryParse(v.toString());
}

bool _asBool(dynamic v) => v == true;

class AccessInfo {
  AccessInfo({required this.allowed, required this.reason, required this.title, required this.message, required this.nextStep});

  factory AccessInfo.fromJson(Map<String, dynamic> j) => AccessInfo(
        allowed: _asBool(j['allowed']),
        reason: (j['reason'] ?? '').toString(),
        title: (j['title'] ?? '').toString(),
        message: (j['message'] ?? '').toString(),
        nextStep: (j['next_step'] ?? '').toString(),
      );

  final bool allowed;
  final String reason;
  final String title;
  final String message;
  final String nextStep;
}

class VerificationInfo {
  VerificationInfo({
    required this.ok,
    required this.kind,
    this.sizeBytes = 0,
    this.durationS,
    this.durationClose,
    this.frames,
    this.loopInfinite,
    this.headerOk,
    this.trailerOk,
    this.errors = const [],
  });

  factory VerificationInfo.fromJson(Map<String, dynamic> j) => VerificationInfo(
        ok: _asBool(j['ok']),
        kind: (j['kind'] ?? '').toString(),
        sizeBytes: _asInt(j['size_bytes']) ?? 0,
        durationS: _asDouble(j['duration_s']),
        durationClose: j['duration_close'] == null ? null : _asBool(j['duration_close']),
        frames: _asInt(j['frames']),
        loopInfinite: j['loop_infinite'] == null ? null : _asBool(j['loop_infinite']),
        headerOk: j['header_ok'] == null ? null : _asBool(j['header_ok']),
        trailerOk: j['trailer_ok'] == null ? null : _asBool(j['trailer_ok']),
        errors: ((j['errors'] as List?) ?? const []).map((e) => e.toString()).toList(),
      );

  final bool ok;
  final String kind;
  final int sizeBytes;
  final double? durationS;
  final bool? durationClose;
  final int? frames;
  final bool? loopInfinite;
  final bool? headerOk;
  final bool? trailerOk;
  final List<String> errors;
}

class TierInfo {
  TierInfo({required this.longEdge, required this.fps, required this.maxColors, required this.label});

  factory TierInfo.fromJson(Map<String, dynamic> j) => TierInfo(
        longEdge: _asInt(j['long_edge']) ?? 0,
        fps: _asInt(j['fps']) ?? 0,
        maxColors: _asInt(j['max_colors']) ?? 0,
        label: (j['label'] ?? '').toString(),
      );

  final int longEdge;
  final int fps;
  final int maxColors;
  final String label;
}

class AttemptInfo {
  AttemptInfo({required this.tier, required this.sizeBytes, required this.elapsedS, required this.withinLimit});

  factory AttemptInfo.fromJson(Map<String, dynamic> j) => AttemptInfo(
        tier: TierInfo.fromJson((j['tier'] as Map?)?.cast<String, dynamic>() ?? const {}),
        sizeBytes: _asInt(j['size_bytes']) ?? 0,
        elapsedS: _asDouble(j['elapsed_s']) ?? 0,
        withinLimit: _asBool(j['within_limit']),
      );

  final TierInfo tier;
  final int sizeBytes;
  final double elapsedS;
  final bool withinLimit;
}

class CandidateInfo {
  CandidateInfo({
    required this.author,
    required this.sourceType,
    required this.originalIndex,
    required this.mediaType,
    this.duration,
    this.formatCount = 0,
  });

  factory CandidateInfo.fromJson(Map<String, dynamic> j) => CandidateInfo(
        author: (j['author'] ?? '').toString(),
        sourceType: (j['source_type'] ?? 'self').toString(),
        originalIndex: _asInt(j['original_index']) ?? 0,
        mediaType: (j['media_type'] ?? 'unknown').toString(),
        duration: _asDouble(j['duration']),
        formatCount: _asInt(j['format_count']) ?? 0,
      );

  final String author;
  final String sourceType;
  final int originalIndex;
  final String mediaType;
  final double? duration;
  final int formatCount;

  String get displayText {
    final source = sourceType == 'quoted' ? '引用的内容' : '这条内容';
    final type = switch (mediaType) {
      'video' => '视频',
      'gif' => '动图',
      'photo' => '图片',
      _ => '媒体',
    };
    final dur = duration == null ? '' : ' · ${duration!.toStringAsFixed(1)} 秒';
    final who = author.isEmpty || author == 'unknown' ? '' : ' · $author';
    return '第 $originalIndex 项 · $source$who · $type$dur';
  }
}

class EngineOutcome {
  EngineOutcome({
    required this.status,
    this.message = '',
    this.nextStep = '',
    this.format,
    this.filePath,
    this.sizeBytes,
    this.reused = false,
    this.exportId,
    this.sourceMediaId,
    this.taskId,
    this.verification,
    this.attempts = const [],
    this.choices = const [],
    this.prompt = '',
    this.candidates = const [],
    this.access,
    this.warnings = const [],
    this.exitCode = 0,
    this.rawStdout = '',
    this.rawStderr = '',
  });

  factory EngineOutcome.fromJson(Map<String, dynamic> j, {int exitCode = 0, String rawStdout = '', String rawStderr = ''}) {
    return EngineOutcome(
      status: (j['status'] ?? '').toString(),
      message: (j['message'] ?? '').toString(),
      nextStep: (j['next_step'] ?? '').toString(),
      format: j['format']?.toString(),
      filePath: j['file_path']?.toString(),
      sizeBytes: _asInt(j['size_bytes']),
      reused: _asBool(j['reused']),
      exportId: _asInt(j['export_id']),
      sourceMediaId: _asInt(j['source_media_id']),
      taskId: _asInt(j['task_id']),
      verification: j['verification'] is Map
          ? VerificationInfo.fromJson((j['verification'] as Map).cast<String, dynamic>())
          : null,
      attempts: ((j['attempts'] as List?) ?? const [])
          .whereType<Map>()
          .map((e) => AttemptInfo.fromJson(e.cast<String, dynamic>()))
          .toList(),
      choices: ((j['choices'] as List?) ?? const []).map((e) => e.toString()).toList(),
      prompt: (j['prompt'] ?? '').toString(),
      candidates: ((j['candidates'] as List?) ?? const [])
          .whereType<Map>()
          .map((e) => CandidateInfo.fromJson(e.cast<String, dynamic>()))
          .toList(),
      access: j['access'] is Map ? AccessInfo.fromJson((j['access'] as Map).cast<String, dynamic>()) : null,
      warnings: ((j['warnings'] as List?) ?? const []).map((e) => e.toString()).toList(),
      exitCode: exitCode,
      rawStdout: rawStdout,
      rawStderr: rawStderr,
    );
  }

  final String status;
  final String message;
  final String nextStep;
  final String? format;
  final String? filePath;
  final int? sizeBytes;
  final bool reused;
  final int? exportId;
  final int? sourceMediaId;
  final int? taskId;
  final VerificationInfo? verification;
  final List<AttemptInfo> attempts;
  final List<String> choices;
  final String prompt;
  final List<CandidateInfo> candidates;
  final AccessInfo? access;
  final List<String> warnings;
  final int exitCode;
  final String rawStdout;
  final String rawStderr;

  bool get isSuccess => status == 'ok' || status == 'reused' || status == 'regenerated';

  String get sizeText =>
      sizeBytes == null ? '' : '${(sizeBytes! / 1000000).toStringAsFixed(2)} MB（${sizeBytes!} 字节）';
}

class HistoryRow {
  HistoryRow({
    required this.id,
    required this.fmt,
    this.quality,
    this.targetMaxBytes,
    required this.sizeBytes,
    required this.filePath,
    this.lastReadbackStatus = '',
    this.fileState = '',
    this.author,
    this.originalIndex,
    this.mediaType,
  });

  factory HistoryRow.fromJson(Map<String, dynamic> j) => HistoryRow(
        id: _asInt(j['id']) ?? 0,
        fmt: (j['fmt'] ?? '').toString(),
        quality: j['quality']?.toString(),
        targetMaxBytes: _asInt(j['target_max_bytes']),
        sizeBytes: _asInt(j['size_bytes']) ?? 0,
        filePath: (j['file_path'] ?? '').toString(),
        lastReadbackStatus: (j['last_readback_status'] ?? '').toString(),
        fileState: (j['file_state'] ?? '').toString(),
        author: j['author']?.toString(),
        originalIndex: _asInt(j['original_index']),
        mediaType: j['media_type']?.toString(),
      );

  final int id;
  final String fmt;
  final String? quality;
  final int? targetMaxBytes;
  final int sizeBytes;
  final String filePath;
  final String lastReadbackStatus;
  final String fileState;
  final String? author;
  final int? originalIndex;
  final String? mediaType;

  String get sizeText => '${(sizeBytes / 1000000).toStringAsFixed(2)} MB';

  String get statusText => switch (fileState) {
        'ok' => '文件正常',
        'file_removed' => '文件已移除',
        'changed' => '文件已变化',
        _ => fileState.isEmpty ? '状态未知' : fileState,
      };

  bool get isOk => fileState == 'ok';
}

class DoctorInfo {
  DoctorInfo({
    this.home = '',
    this.ffmpeg = '',
    this.ffmpegVersion = '',
    this.ytDlpVersion = '',
    this.db = '',
    this.activeTasks = 0,
  });

  factory DoctorInfo.fromJson(Map<String, dynamic> j) => DoctorInfo(
        home: (j['home'] ?? '').toString(),
        ffmpeg: (j['ffmpeg'] ?? '').toString(),
        ffmpegVersion: (j['ffmpeg_version'] ?? '').toString(),
        ytDlpVersion: (j['yt_dlp_version'] ?? '').toString(),
        db: (j['db'] ?? '').toString(),
        activeTasks: _asInt(j['active_tasks']) ?? 0,
      );

  final String home;
  final String ffmpeg;
  final String ffmpegVersion;
  final String ytDlpVersion;
  final String db;
  final int activeTasks;
}

class EngineException implements Exception {
  EngineException(this.message, {this.stderr = ''});

  final String message;
  final String stderr;

  @override
  String toString() => message;
}

/// 引擎后端抽象：桌面端用 Python CLI 实现；Android 端后续用端侧引擎实现。
abstract class EngineBackend {
  String get description;

  Future<EngineOutcome> fetch({
    required String text,
    required String format,
    required int maxBytes,
    int? index,
    required bool authorized,
    String onOverlimit = 'ask',
  });

  Future<EngineOutcome> convert({
    required String path,
    required String format,
    required int maxBytes,
    String onOverlimit = 'ask',
  });

  Future<EngineOutcome> resolveTask({required int taskId, required String choice, int? maxBytes});

  Future<List<HistoryRow>> history();
  Future<DoctorInfo> doctor();
  Future<String> clearHistory();
  Future<String> deleteFiles();
}
