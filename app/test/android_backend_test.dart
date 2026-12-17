import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:yuki_vault/engine/android_native_backend.dart';
import 'package:yuki_vault/engine/engine_models.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('com.yuki.vault/engine');
  final backend = AndroidNativeBackend(channel: channel);

  tearDown(() {
    backend.setSharedTextHandler(null);
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, null);
  });

  test('consumeSharedText 读取初始分享文本，onSharedText 接收运行中新分享', () async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'consumeSharedText') return '分享 https://x.com/a/status/123';
      return null;
    });
    expect(await backend.consumeSharedText(), contains('status/123'));

    final received = <String>[];
    backend.setSharedTextHandler(received.add);
    const codec = StandardMethodCodec();
    await TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.handlePlatformMessage(
      'com.yuki.vault/engine',
      codec.encodeMethodCall(const MethodCall('onSharedText', 'https://x.com/b/status/456')),
      (_) {},
    );
    expect(received, ['https://x.com/b/status/456']);
  });

  test('pickFile 解析系统选择器返回的 URI、文件名与大小，取消时返回 null', () async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'pickFile');
      return {'uri': 'content://media/external/video/media/9', 'name': 'clip.mp4', 'size': 123456};
    });
    final picked = await backend.pickFile();
    expect(picked?.uri, startsWith('content://'));
    expect(picked?.name, 'clip.mp4');
    expect(picked?.size, 123456);

    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async => null);
    expect(await backend.pickFile(), isNull);
  });

  test('networkCheck 返回逐行网络自检结果', () async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'networkCheck');
      return '解析接口：已连通（HTTP 404，120 ms）\n视频域名：已连通（HTTP 404，80 ms）';
    });
    final text = await backend.networkCheck();
    expect(text, contains('解析接口：已连通'));
  });

  test('fetch 通过平台通道传参并解析 needs_user_choice 与 taskId', () async {
    MethodCall? seen;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      seen = call;
      return '{"status":"needs_user_choice","task_id":7,"prompt":"已压缩 3 次","choices":["continue","keep_mp4","cancel"],'
          '"size_bytes":11410000,"attempts":[{"tier":{"long_edge":480,"fps":15,"max_colors":256,"label":"长边 480 · 15 fps"},"size_bytes":11410000,"elapsed_s":1.2,"within_limit":false}]}';
    });
    final out = await backend.fetch(text: 'https://x.com/a/status/123/video/2', format: 'gif', maxBytes: 8000000, index: 2, authorized: true);
    expect(seen?.method, 'fetch');
    expect((seen?.arguments as Map)['index'], 2);
    expect((seen?.arguments as Map)['authorized'], true);
    expect(out.status, 'needs_user_choice');
    expect(out.taskId, 7);
    expect(out.choices, ['continue', 'keep_mp4', 'cancel']);
    expect(out.attempts.single.tier.longEdge, 480);
  });

  test('history 把通道返回的 JSON 数组转换为历史行', () async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'history');
      return '[{"id":3,"fmt":"gif","quality":"长边 480 · 15 fps","target_max_bytes":8000000,"size_bytes":123456,'
          '"file_path":"content://media/external/images/media/3","last_readback_status":"ok","file_state":"ok",'
          '"author":"Remotion","original_index":1,"media_type":"video"}]';
    });
    final rows = await backend.history();
    expect(rows, hasLength(1));
    expect(rows.single.id, 3);
    expect(rows.single.filePath, startsWith('content://'));
    expect(rows.single.statusText, '文件正常');
  });

  test('平台异常转换为带原始消息的 EngineException', () async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      throw PlatformException(code: 'ENGINE_ERROR', message: '写入相册失败：空间不足');
    });
    await expectLater(
      () => backend.fetch(text: 'x', format: 'gif', maxBytes: 8000000, authorized: true),
      throwsA(isA<EngineException>().having((e) => e.message, 'message', contains('空间不足'))),
    );
  });
}
