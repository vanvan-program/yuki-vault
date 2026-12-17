import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:yuki_vault/engine/engine_models.dart';
import 'package:yuki_vault/engine/outcome_parser.dart';
import 'package:yuki_vault/engine/settings_store.dart';

void main() {
  group('结果解析', () {
    test('needs_user_choice', () {
      const raw = '''
      {"status":"needs_user_choice","message":"已压缩 3 次","prompt":"已压缩 3 次，当前 GIF 为 11.41 MB，超过 8.00 MB 上限。继续压缩会缩小画面。你也可以保留 MP4。",
       "choices":["continue","keep_mp4","cancel"],"task_id":5,"source_media_id":3,"size_bytes":11410000,
       "attempts":[{"tier":{"long_edge":480,"fps":15,"max_colors":256,"label":"长边 480 / 15 fps / 256 色"},"size_bytes":15000000,"elapsed_s":1.2,"within_limit":false}],
       "warnings":["源视频约 31 秒"]}
      ''';
      final o = parseOutcome(raw, exitCode: 3);
      expect(o.status, 'needs_user_choice');
      expect(o.taskId, 5);
      expect(o.choices, ['continue', 'keep_mp4', 'cancel']);
      expect(o.prompt, contains('11.41 MB'));
      expect(o.attempts.length, 1);
      expect(o.attempts.first.tier.longEdge, 480);
      expect(o.attempts.first.withinLimit, isFalse);
      expect(o.exitCode, 3);
      expect(o.warnings.first, contains('31 秒'));
      expect(o.isSuccess, isFalse);
    });

    test('ok GIF 结果与回读校验', () {
      const raw = '''
      {"status":"ok","message":"已导出可循环 GIF","format":"gif","file_path":"content://media/external/images/media/3","size_bytes":690094,
       "reused":false,"export_id":2,"verification":{"ok":true,"kind":"gif","size_bytes":690094,"duration_s":3.0,"frames":45,"loop_infinite":true,"header_ok":true,"trailer_ok":true,"errors":[]},
       "attempts":[],"choices":[],"prompt":"","candidates":[],"warnings":[],"access":null}
      ''';
      final o = parseOutcome(raw);
      expect(o.isSuccess, isTrue);
      expect(o.format, 'gif');
      expect(o.filePath, 'content://media/external/images/media/3');
      expect(o.verification!.ok, isTrue);
      expect(o.verification!.frames, 45);
      expect(o.verification!.loopInfinite, isTrue);
      expect(o.sizeText, '0.69 MB（690094 字节）');
    });

    test('blocked 与候选解析', () {
      const blocked = '''
      {"status":"blocked","message":"作者已关闭下载：...","next_step":"查看原帖","access":{"allowed":false,"reason":"download_disabled","title":"作者已关闭下载","message":"...","next_step":"查看原帖"}}
      ''';
      final b = parseOutcome(blocked, exitCode: 2);
      expect(b.status, 'blocked');
      expect(b.access!.reason, 'download_disabled');
      expect(b.access!.allowed, isFalse);

      const confirm = '''
      {"status":"needs_confirmation","message":"这条帖子含 2 项媒体","candidates":[
        {"author":"alice","source_type":"self","original_index":2,"media_type":"video","duration":8.0,"format_count":3},
        {"author":"bob","source_type":"quoted","original_index":3,"media_type":"unknown","duration":null,"format_count":1}]}
      ''';
      final c = parseOutcome(confirm, exitCode: 3);
      expect(c.status, 'needs_confirmation');
      expect(c.candidates.length, 2);
      expect(c.candidates[0].originalIndex, 2);
      expect(c.candidates[1].displayText, contains('引用的内容'));
      expect(c.candidates[1].displayText, contains('第 3 项'));
    });

    test('非 JSON 抛 EngineException', () {
      expect(() => parseOutcome('Traceback: boom', stderr: 'stderr', exitCode: 1),
          throwsA(isA<EngineException>()));
    });
  });

  group('设置读写', () {
    test('临时文件往返', () {
      final dir = Directory.systemTemp.createTempSync('yuki_vault_settings_');
      addTearDown(() => dir.deleteSync(recursive: true));
      final store = SettingsStore(path: '${dir.path}${Platform.pathSeparator}settings.json');
      expect(store.load().gifMaxMb, 8);
      store.save(AppSettings(gifMaxMb: 12.5));
      expect(store.load().gifMaxMb, 12.5);
    });

    test('非法上限退回默认值', () {
      expect(AppSettings.fromJson({'gif_max_mb': 0}).gifMaxMb, 8);
      expect(AppSettings.fromJson({'gif_max_mb': -3}).gifMaxMb, 8);
      expect(AppSettings.fromJson({'gif_max_mb': 5000}).gifMaxMb, 8);
      expect(AppSettings.fromJson({'gif_max_mb': 'abc'}).gifMaxMb, 8);
      expect(AppSettings.fromJson({}).gifMaxMb, 8);
    });
  });
}
