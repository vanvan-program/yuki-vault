import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:yuki_vault/engine/engine_models.dart';
import 'package:yuki_vault/engine/settings_store.dart';
import 'package:yuki_vault/ui/home_page.dart';
import 'package:yuki_vault/ui/theme.dart';

class FakeBackend implements EngineBackend {
  int fetchCalls = 0;
  bool? lastAuthorized;
  String? lastChoice;
  int? lastTaskId;

  @override
  String get description => '测试用后端';

  @override
  Future<EngineOutcome> fetch({
    required String text,
    required String format,
    required int maxBytes,
    int? index,
    required bool authorized,
    String onOverlimit = 'ask',
  }) async {
    fetchCalls++;
    lastAuthorized = authorized;
    return EngineOutcome(
      status: 'needs_user_choice',
      message: '已压缩 3 次，当前 GIF 为 11.41 MB，超过 8.00 MB 上限。续压缩会缩小画面。你也可以保留 MP4。',
      prompt: '已压缩 3 次，当前 GIF 为 11.41 MB，超过 8.00 MB 上限。继续压缩会缩小画面。你也可以保留 MP4。',
      choices: const ['continue', 'keep_mp4', 'cancel'],
      taskId: 5,
      sizeBytes: 11410000,
      attempts: [
        AttemptInfo(
          tier: TierInfo(longEdge: 480, fps: 15, maxColors: 256, label: '长边 480 / 15 fps / 256 色'),
          sizeBytes: 11410000,
          elapsedS: 1.2,
          withinLimit: false,
        ),
      ],
    );
  }

  @override
  Future<EngineOutcome> resolveTask({required int taskId, required String choice, int? maxBytes}) async {
    lastTaskId = taskId;
    lastChoice = choice;
    if (choice == 'keep_mp4') {
      return EngineOutcome(status: 'ok', message: '已保存 MP4（未生成符合上限的 GIF）。', format: 'mp4', taskId: taskId);
    }
    return EngineOutcome(status: 'cancelled', message: '已取消。', taskId: taskId);
  }

  @override
  Future<EngineOutcome> convert({required String path, required String format, required int maxBytes, String onOverlimit = 'ask'}) async =>
      EngineOutcome(status: 'error', message: 'not used');

  @override
  Future<List<HistoryRow>> history() async => const [];

  @override
  Future<DoctorInfo> doctor() async => DoctorInfo(ytDlpVersion: 'test', ffmpegVersion: 'test');

  @override
  Future<String> clearHistory() async => 'ok';

  @override
  Future<String> deleteFiles() async => 'ok';
}

void main() {
  testWidgets('下载页：确认授权 → 解析 → 超限选择 → 保存 MP4', (tester) async {
    tester.view.physicalSize = const Size(1400, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final dir = Directory.systemTemp.createTempSync('yuki_vault_ui_');
    addTearDown(() => dir.deleteSync(recursive: true));
    final backend = FakeBackend();

    await tester.pumpWidget(MaterialApp(
      theme: buildAppTheme(),
      home: HomePage(backend: backend, settingsStore: SettingsStore(path: '${dir.path}${Platform.pathSeparator}settings.json')),
    ));
    await tester.pumpAndSettle();

    expect(find.textContaining('我确认：内容为自有'), findsOneWidget);

    await tester.enterText(
        find.byKey(const ValueKey('link-input')), 'https://x.com/tester/status/1234567890');
    await tester.tap(find.byKey(const ValueKey('authorize-checkbox')));
    await tester.pump();

    await tester.tap(find.byKey(const ValueKey('fetch-button')));
    await tester.pumpAndSettle();

    expect(backend.fetchCalls, 1);
    expect(backend.lastAuthorized, isTrue);
    expect(find.textContaining('已压缩 3 次'), findsWidgets);
    expect(find.byKey(const ValueKey('choice-keep_mp4')), findsOneWidget);

    await tester.tap(find.byKey(const ValueKey('choice-keep_mp4')));
    await tester.pumpAndSettle();
    expect(backend.lastChoice, 'keep_mp4');
    expect(backend.lastTaskId, 5);
    expect(find.textContaining('已保存 MP4'), findsWidgets);
  });

  testWidgets('未勾选授权确认时给出醒目提示且不发请求', (tester) async {
    tester.view.physicalSize = const Size(400, 860);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final backend = FakeBackend();
    await tester.pumpWidget(MaterialApp(
      theme: buildAppTheme(),
      home: HomePage(backend: backend),
    ));
    await tester.pumpAndSettle();
    // 手机宽度走底部导航 + 单列布局
    expect(find.byType(NavigationBar), findsOneWidget);
    await tester.enterText(find.byKey(const ValueKey('link-input')), 'https://x.com/a/status/123');
    await tester.ensureVisible(find.byKey(const ValueKey('fetch-button')));
    await tester.tap(find.byKey(const ValueKey('fetch-button')));
    await tester.pumpAndSettle();
    expect(backend.fetchCalls, 0);
    expect(find.textContaining('请先勾选授权确认'), findsOneWidget);
  });

  testWidgets('空链接不发请求，只给出页脚提示', (tester) async {
    tester.view.physicalSize = const Size(1400, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final dir = Directory.systemTemp.createTempSync('yuki_vault_ui_');
    addTearDown(() => dir.deleteSync(recursive: true));
    final backend = FakeBackend();
    await tester.pumpWidget(MaterialApp(
      theme: buildAppTheme(),
      home: HomePage(backend: backend, settingsStore: SettingsStore(path: '${dir.path}${Platform.pathSeparator}settings.json')),
    ));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('fetch-button')));
    await tester.pumpAndSettle();
    expect(backend.fetchCalls, 0);
    expect(find.textContaining('请先粘贴一条作品链接或分享文字'), findsOneWidget);
  });
}
