import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import '../app_info.dart';
import '../engine/android_native_backend.dart';
import '../engine/engine_models.dart';
import '../engine/settings_store.dart';
import 'result_card.dart';
import 'theme.dart';

/// 主界面：窄屏使用底部导航，宽屏使用侧栏，两端共用同一套布局与交互。
class HomePage extends StatefulWidget {
  const HomePage({super.key, this.backend, this.settingsStore});

  final EngineBackend? backend;
  final SettingsStore? settingsStore;

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  static const _tabs = [
    ('保存', Icons.download_rounded),
    ('记录', Icons.history_rounded),
    ('设置', Icons.tune_rounded),
  ];

  late final SettingsStore _store;
  late AppSettings _settings;
  late EngineBackend _backend;

  int _tab = 0;

  final _linkCtrl = TextEditingController();
  final _convertPathCtrl = TextEditingController();
  final _capCtrl = TextEditingController();

  String _dlFormat = 'gif';
  String _convertFormat = 'gif';
  bool _authorized = false;
  bool _dlBusy = false;
  bool _cvBusy = false;
  bool _historyLoading = false;
  String? _convertPickedName;

  EngineOutcome? _dlOutcome;
  EngineOutcome? _cvOutcome;
  List<HistoryRow> _historyRows = const [];
  String? _doctorText;
  bool _doctorOk = false;
  String _footer = '';

  _FetchRequest? _lastFetch;
  final _dlResultKey = GlobalKey();
  final _cvResultKey = GlobalKey();

  @override
  void initState() {
    super.initState();
    _store = widget.settingsStore ?? SettingsStore();
    _settings = _store.load();
    _capCtrl.text = _formatMb(_settings.gifMaxMb);
    _backend = widget.backend ?? _createBackend();
    if (_backend is AndroidNativeBackend) {
      final ab = _backend as AndroidNativeBackend;
      ab.setSharedTextHandler(_onSharedText);
      WidgetsBinding.instance.addPostFrameCallback((_) => _consumeInitialShare(ab));
    }
  }

  Future<void> _consumeInitialShare(AndroidNativeBackend ab) async {
    try {
      final text = await ab.consumeSharedText();
      if (text.trim().isNotEmpty && mounted) _onSharedText(text);
    } catch (_) {
      // 读取分享内容失败不影响正常使用
    }
  }

  void _onSharedText(String text) {
    if (!mounted) return;
    setState(() {
      _tab = 0;
      _linkCtrl.text = text.trim();
      _dlOutcome = null;
      _footer = '已填入分享的内容，请确认授权后保存。';
    });
  }

  @override
  void dispose() {
    if (_backend is AndroidNativeBackend) {
      (_backend as AndroidNativeBackend).setSharedTextHandler(null);
    }
    _linkCtrl.dispose();
    _convertPathCtrl.dispose();
    _capCtrl.dispose();
    super.dispose();
  }

  EngineBackend _createBackend() => AndroidNativeBackend();

  void _setFooter(String text) => setState(() => _footer = text);

  EngineOutcome _errorOutcome(Object e) => EngineOutcome(status: 'error', message: e.toString());

  void _scrollTo(GlobalKey key) {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final ctx = key.currentContext;
      if (ctx == null) return;
      Scrollable.ensureVisible(
        ctx,
        duration: const Duration(milliseconds: 260),
        curve: Curves.easeOutCubic,
        alignment: 0.02,
      );
    });
  }

  // ------------------------------------------------------------ 输入校验

  static String _formatMb(double mb) =>
      mb == mb.roundToDouble() ? mb.toInt().toString() : mb.toStringAsFixed(1);

  int? _parseCapBytes(String text) {
    final mb = double.tryParse(text.trim());
    if (mb == null || mb <= 0 || mb > 2000) return null;
    final bytes = (mb * 1000000).round();
    return bytes > 0 ? bytes : null;
  }

  int get _capBytes => (_settings.gifMaxMb * 1000000).round();

  // ------------------------------------------------------------ 保存链接

  Future<void> _pasteFromClipboard() async {
    try {
      final data = await Clipboard.getData(Clipboard.kTextPlain);
      final text = (data?.text ?? '').trim();
      if (text.isEmpty) {
        _setFooter('剪贴板里没有文字内容。');
        return;
      }
      _linkCtrl.text = text;
      setState(() => _dlOutcome = null);
      _setFooter('已粘贴剪贴板内容。');
    } catch (e) {
      _setFooter('读取剪贴板失败：$e');
    }
  }

  Future<void> _onFetch() async {
    final text = _linkCtrl.text.trim();
    if (text.isEmpty) {
      _setFooter('请先粘贴一条作品链接或分享文字。');
      return;
    }
    if (!_authorized) {
      _setFooter('请先勾选授权确认。');
      return;
    }

    final req = _FetchRequest(text: text, format: _dlFormat, maxBytes: _capBytes, authorized: _authorized);
    _lastFetch = req;
    setState(() => _dlBusy = true);
    _setFooter('正在保存，请稍候…');
    try {
      final outcome = await _backend.fetch(
        text: req.text,
        format: req.format,
        maxBytes: req.maxBytes,
        authorized: req.authorized,
      );
      if (!mounted) return;
      setState(() => _dlOutcome = outcome);
      _setFooter(_summarize(outcome));
      _scrollTo(_dlResultKey);
    } catch (e) {
      if (!mounted) return;
      setState(() => _dlOutcome = _errorOutcome(e));
      _setFooter('保存失败：$e');
      _scrollTo(_dlResultKey);
    } finally {
      if (mounted) setState(() => _dlBusy = false);
    }
  }

  Future<void> _onCandidate(int originalIndex) async {
    final req = _lastFetch;
    if (req == null) return;
    setState(() => _dlBusy = true);
    _setFooter('正在保存所选内容…');
    try {
      final outcome = await _backend.fetch(
        text: req.text,
        format: req.format,
        maxBytes: req.maxBytes,
        index: originalIndex,
        authorized: req.authorized,
      );
      if (!mounted) return;
      setState(() => _dlOutcome = outcome);
      _setFooter(_summarize(outcome));
      _scrollTo(_dlResultKey);
    } catch (e) {
      if (!mounted) return;
      setState(() => _dlOutcome = _errorOutcome(e));
      _setFooter('保存失败：$e');
      _scrollTo(_dlResultKey);
    } finally {
      if (mounted) setState(() => _dlBusy = false);
    }
  }

  // ------------------------------------------------------------ 本机转换

  Future<void> _pickConvertFile() async {
    final backend = _backend;
    if (backend is! AndroidNativeBackend) {
      _setFooter('当前版本不支持选择文件。');
      return;
    }
    try {
      final picked = await backend.pickFile();
      if (picked == null || !mounted) return;
      _convertPathCtrl.text = picked.uri;
      setState(() => _convertPickedName = picked.name);
      _setFooter('已选择：${picked.name}');
    } catch (e) {
      _setFooter('选择文件失败：$e');
    }
  }

  Future<void> _onConvert() async {
    final path = _convertPathCtrl.text.trim().replaceAll('"', '');
    if (path.isEmpty) {
      _setFooter('请先选择一个视频文件。');
      return;
    }
    setState(() => _cvBusy = true);
    _setFooter('正在转换，请稍候…');
    try {
      final outcome = await _backend.convert(path: path, format: _convertFormat, maxBytes: _capBytes);
      if (!mounted) return;
      setState(() => _cvOutcome = outcome);
      _setFooter(_summarize(outcome));
      _scrollTo(_cvResultKey);
    } catch (e) {
      if (!mounted) return;
      setState(() => _cvOutcome = _errorOutcome(e));
      _setFooter('转换失败：$e');
      _scrollTo(_cvResultKey);
    } finally {
      if (mounted) setState(() => _cvBusy = false);
    }
  }

  // ------------------------------------------------------------ 超限选择

  Future<void> _handleChoice(EngineOutcome current, String choice, {required bool download}) async {
    final taskId = current.taskId;
    if (taskId == null) return;
    int? newCapBytes;
    if (choice == 'adjust_cap') {
      final text = await _promptCap();
      if (text == null) return;
      newCapBytes = _parseCapBytes(text);
      if (newCapBytes == null) {
        _setFooter('请输入 0 到 2000 之间的数值（单位 MB）。');
        return;
      }
    }
    _setFooter('正在处理：${choiceLabel(choice)}…');
    try {
      final outcome = await _backend.resolveTask(taskId: taskId, choice: choice, maxBytes: newCapBytes);
      if (!mounted) return;
      setState(() {
        if (download) {
          _dlOutcome = outcome;
        } else {
          _cvOutcome = outcome;
        }
      });
      _setFooter(_summarize(outcome));
      _scrollTo(download ? _dlResultKey : _cvResultKey);
    } catch (e) {
      if (!mounted) return;
      setState(() {
        if (download) {
          _dlOutcome = _errorOutcome(e);
        } else {
          _cvOutcome = _errorOutcome(e);
        }
      });
      _setFooter('处理失败：$e');
      _scrollTo(download ? _dlResultKey : _cvResultKey);
    }
  }

  Future<String?> _promptCap() async {
    final ctrl = TextEditingController(text: '12');
    final result = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('调高 GIF 大小上限'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text('请输入新的上限（单位 MB）：', style: TextStyle(fontSize: 13.5)),
            const SizedBox(height: 12),
            TextField(
              controller: ctrl,
              autofocus: true,
              keyboardType: const TextInputType.numberWithOptions(decimal: true),
              decoration: const InputDecoration(suffixText: 'MB'),
              onSubmitted: (v) => Navigator.pop(ctx, v),
            ),
          ],
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, ctrl.text), child: const Text('确定')),
        ],
      ),
    );
    ctrl.dispose();
    return result;
  }

  // ------------------------------------------------------------ 记录

  Future<void> _refreshHistory() async {
    setState(() => _historyLoading = true);
    try {
      final rows = await _backend.history();
      if (!mounted) return;
      setState(() => _historyRows = rows);
    } catch (e) {
      if (!mounted) return;
      setState(() => _historyRows = const []);
      _setFooter('读取记录失败：$e');
    } finally {
      if (mounted) setState(() => _historyLoading = false);
    }
  }

  Future<bool> _confirm(String title, String message) async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(title),
        content: Text(message, style: const TextStyle(fontSize: 13.5, height: 1.55)),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(
            style: FilledButton.styleFrom(backgroundColor: danger, foregroundColor: Colors.white),
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('确定'),
          ),
        ],
      ),
    );
    return ok == true;
  }

  Future<void> _deleteFiles() async {
    final yes = await _confirm(
      '删除已保存的文件',
      '将删除记录中登记的全部成品文件。\n\n· 记录会保留，状态变为“文件已移除”\n· 保留下来的源视频不会被删除',
    );
    if (!yes) return;
    try {
      final res = await _backend.deleteFiles();
      _setFooter(res);
      await _refreshHistory();
    } catch (e) {
      _setFooter('删除文件失败：$e');
    }
  }

  Future<void> _clearHistory() async {
    final yes = await _confirm(
      '清空记录',
      '只清空记录，不会删除任何已保存的文件。\n\n确定继续吗？',
    );
    if (!yes) return;
    try {
      final res = await _backend.clearHistory();
      _setFooter(res);
      await _refreshHistory();
    } catch (e) {
      _setFooter('清空记录失败：$e');
    }
  }

  // ------------------------------------------------------------ 设置

  Future<void> _saveSettings() async {
    final capMb = double.tryParse(_capCtrl.text.trim());
    if (capMb == null || capMb <= 0 || capMb > 2000) {
      _setFooter('GIF 大小上限请输入 0 到 2000 之间的数值（单位 MB）。');
      return;
    }
    final settings = AppSettings(gifMaxMb: capMb);
    try {
      _store.save(settings);
    } catch (e) {
      _setFooter('保存设置失败：$e');
      return;
    }
    setState(() {
      _settings = settings;
      _capCtrl.text = _formatMb(capMb);
    });
    _setFooter('设置已保存并生效。');
    await _testEngine();
  }

  Future<void> _runNetworkCheck() async {
    final backend = _backend;
    setState(() => _doctorText = '正在检测网络连接…');
    try {
      if (backend is AndroidNativeBackend) {
        final text = await backend.networkCheck();
        if (!mounted) return;
        setState(() {
          _doctorText = text;
          _doctorOk = text.contains('已连通');
        });
        _setFooter(text.split('\n').first);
      } else {
        _setFooter('网络检测仅适用于 Android 版。');
      }
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _doctorText = '网络检测失败：$e';
        _doctorOk = false;
      });
      _setFooter('网络检测失败：$e');
    }
  }

  Future<void> _copyDiagnosticLog() async {
    final backend = _backend;
    if (backend is! AndroidNativeBackend) {
      _setFooter('运行日志仅适用于 Android 版。');
      return;
    }
    setState(() => _doctorText = '正在读取运行日志…');
    try {
      final text = await backend.diagnosticLog();
      if (!mounted) return;
      await Clipboard.setData(ClipboardData(text: text));
      if (!mounted) return;
      setState(() {
        _doctorOk = true;
        _doctorText = text;
      });
      _setFooter('运行日志已复制到剪贴板。');
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _doctorOk = false;
        _doctorText = '读取运行日志失败：$e';
      });
      _setFooter('读取运行日志失败：$e');
    }
  }

  Future<void> _testEngine() async {
    setState(() {
      _doctorText = '正在检测运行环境…';
      _doctorOk = false;
    });
    try {
      final d = await _backend.doctor();
      if (!mounted) return;
      setState(() {
        _doctorOk = true;
        _doctorText = '运行环境: ${_backend.description}\n'
            '保存位置: ${d.home}\n'
            '视频处理: ${d.ffmpeg}\n'
            '版本: ${d.ffmpegVersion}\n'
            '链接解析: ${d.ytDlpVersion}\n'
            '本地数据: ${d.db}\n'
            '进行中的任务: ${d.activeTasks}';
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _doctorOk = false;
        _doctorText = e.toString();
      });
    }
  }

  // ------------------------------------------------------------ 文件操作

  String _summarize(EngineOutcome o) => switch (o.status) {
        'ok' || 'reused' || 'regenerated' => o.message,
        'needs_user_choice' => 'GIF 超过大小上限，请在下方选择处理方式。',
        'needs_confirmation' => '这条内容包含多项媒体，请在下方选择要保存的一项。',
        'blocked' => '已停止：${o.message}',
        'duplicate_task' => '相同的保存请求正在处理中。',
        'cancelled' => '已取消。',
        _ => o.message,
      };

  void _selectTab(int index) {
    if (index == _tab) return;
    setState(() => _tab = index);
    if (index == 1) _refreshHistory();
    if (index == 2) _testEngine();
  }

  // ------------------------------------------------------------ 界面骨架

  @override
  Widget build(BuildContext context) {
    final wide = MediaQuery.sizeOf(context).width >= 900;
    return Scaffold(
      backgroundColor: bg,
      body: SafeArea(
        bottom: false,
        child: Row(
          children: [
            if (wide) _sidebar(),
            Expanded(
              child: Column(
                children: [
                  _topBar(wide),
                  if (_footer.trim().isNotEmpty)
                    Padding(
                      padding: EdgeInsets.fromLTRB(wide ? 32 : 20, 4, wide ? 32 : 20, 0),
                      child: Center(
                        child: ConstrainedBox(
                          constraints: const BoxConstraints(maxWidth: 760),
                          child: _statusBanner(_footer),
                        ),
                      ),
                    ),
                  Expanded(
                    child: switch (_tab) {
                      0 => _buildSavePage(),
                      1 => _buildHistoryPage(),
                      _ => _buildSettingsPage(),
                    },
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
      bottomNavigationBar: wide ? null : _bottomNav(),
    );
  }

  Widget _brandIcon(double size) => Container(
        width: size,
        height: size,
        decoration: BoxDecoration(
          gradient: const LinearGradient(
            colors: [Color(0xFF111827), Color(0xFF0F766E)],
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
          ),
          borderRadius: BorderRadius.circular(size * 0.3),
        ),
        alignment: Alignment.center,
        child: Icon(Icons.auto_awesome_rounded, color: Colors.white, size: size * 0.54),
      );

  Widget _sidebar() {
    return Container(
      width: 228,
      decoration: const BoxDecoration(color: Colors.white, border: Border(right: BorderSide(color: border))),
      padding: const EdgeInsets.fromLTRB(16, 24, 16, 20),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 8),
            child: Row(
              children: [
                _brandIcon(38),
                const SizedBox(width: 11),
                const Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(appName,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontSize: 18, fontWeight: FontWeight.w800, color: textMain, letterSpacing: -0.3)),
                      SizedBox(height: 1),
                      Text('动图与视频保存', maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(fontSize: 11.5, color: textMuted)),
                    ],
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 28),
          for (var i = 0; i < _tabs.length; i++) _sideItem(i),
          const Spacer(),
          const Padding(
            padding: EdgeInsets.symmetric(horizontal: 10),
            child: Text(
              '仅用于保存已获授权的公开内容',
              style: TextStyle(fontSize: 11.5, color: Color(0xFF9CA3AF), height: 1.5),
            ),
          ),
        ],
      ),
    );
  }

  Widget _sideItem(int i) {
    final selected = _tab == i;
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: InkWell(
        borderRadius: BorderRadius.circular(14),
        onTap: () => _selectTab(i),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
          decoration: BoxDecoration(
            color: selected ? accentSoft : Colors.transparent,
            borderRadius: BorderRadius.circular(14),
          ),
          child: Row(
            children: [
              Icon(_tabs[i].$2, size: 21, color: selected ? accent : textMuted),
              const SizedBox(width: 12),
              Text(
                _tabs[i].$1,
                style: TextStyle(
                  fontSize: 14.5,
                  fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                  color: selected ? accent : inkSoft,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _topBar(bool wide) {
    final title = _tabs[_tab].$1;
    return Padding(
      padding: EdgeInsets.fromLTRB(wide ? 32 : 20, wide ? 20 : 12, wide ? 32 : 20, 8),
      child: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 760),
          child: Row(
            children: [
              if (!wide) ...[
                _brandIcon(34),
                const SizedBox(width: 10),
                const Expanded(
                  child: Text(appName,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(fontSize: 20, fontWeight: FontWeight.w800, color: textMain, letterSpacing: -0.3)),
                ),
              ] else ...[
                Expanded(
                  child: Text(title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(fontSize: 24, fontWeight: FontWeight.w800, color: textMain, letterSpacing: -0.4)),
                ),
              ],
              const SizedBox(width: 8),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                decoration: BoxDecoration(color: Colors.white, borderRadius: BorderRadius.circular(99), border: Border.all(color: border)),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const Icon(Icons.phone_android_rounded, size: 14, color: textMuted),
                    const SizedBox(width: 5),
                    const Text('Android', style: TextStyle(fontSize: 11.5, fontWeight: FontWeight.w600, color: textMuted)),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _bottomNav() {
    return Container(
      decoration: const BoxDecoration(
        color: Colors.white,
        border: Border(top: BorderSide(color: border)),
      ),
      child: NavigationBar(
        selectedIndex: _tab,
        onDestinationSelected: _selectTab,
        destinations: [
          for (final t in _tabs) NavigationDestination(icon: Icon(t.$2), label: t.$1),
        ],
      ),
    );
  }

  Widget _statusBanner(String text) {
    final isError = text.contains('失败') || text.contains('出错') || text.contains('请先') || text.contains('已停止');
    return Container(
      width: double.infinity,
      margin: const EdgeInsets.only(top: 6),
      padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 11),
      decoration: BoxDecoration(
        color: isError ? dangerBg : accentSoft,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(isError ? Icons.info_outline_rounded : Icons.check_circle_outline_rounded, size: 18, color: isError ? danger : accent),
          const SizedBox(width: 8),
          Expanded(child: Text(text, style: TextStyle(fontSize: 13, height: 1.45, color: isError ? const Color(0xFF7F1D1D) : inkSoft))),
        ],
      ),
    );
  }

  // ------------------------------------------------------------ 通用小部件

  Widget _page(List<Widget> children) {
    return SingleChildScrollView(
      padding: const EdgeInsets.fromLTRB(20, 10, 20, 36),
      child: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 760),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: children,
          ),
        ),
      ),
    );
  }

  Widget _hero(String title, String subtitle) => Padding(
        padding: const EdgeInsets.only(top: 8, bottom: 18),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(title, style: const TextStyle(fontSize: 27, fontWeight: FontWeight.w800, color: textMain, height: 1.25, letterSpacing: -0.5)),
            const SizedBox(height: 8),
            Text(subtitle, style: const TextStyle(fontSize: 14, color: textMuted, height: 1.55)),
          ],
        ),
      );

  Widget _panel({required Widget child}) => Container(
        width: double.infinity,
        decoration: BoxDecoration(
          color: surface,
          borderRadius: BorderRadius.circular(20),
          border: Border.all(color: border),
          boxShadow: const [BoxShadow(color: Color(0x06000000), blurRadius: 18, offset: Offset(0, 8))],
        ),
        // 面板内可能有 ExpansionTile/ListTile，需要自己的 Material 承载墨水效果
        child: Material(
          type: MaterialType.transparency,
          child: Padding(padding: const EdgeInsets.all(20), child: child),
        ),
      );

  Widget _smallLabel(String text) => Padding(
        padding: const EdgeInsets.only(bottom: 8),
        child: Text(text, style: const TextStyle(fontSize: 12.5, fontWeight: FontWeight.w700, color: textMuted, letterSpacing: 0.1)),
      );

  Widget _sectionTitle(String text) => Padding(
        padding: const EdgeInsets.only(top: 26, bottom: 12),
        child: Text(text, style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w800, color: textMain)),
      );

  Widget _formatSelector({required String value, required ValueChanged<String> onChanged, required List<ButtonSegment<String>> segments}) {
    return SizedBox(
      width: double.infinity,
      child: SegmentedButton<String>(
        showSelectedIcon: false,
        expandedInsets: EdgeInsets.zero,
        segments: segments,
        selected: {value},
        onSelectionChanged: (s) => onChanged(s.first),
      ),
    );
  }

  Widget _fold({required String title, required String subtitle, required List<Widget> children, Key? key}) {
    return Theme(
      data: Theme.of(context).copyWith(dividerColor: Colors.transparent),
      child: ExpansionTile(
        key: key,
        tilePadding: const EdgeInsets.symmetric(horizontal: 2),
        childrenPadding: const EdgeInsets.only(top: 4, bottom: 4),
        iconColor: textMuted,
        collapsedIconColor: textMuted,
        title: Text(title, style: const TextStyle(fontSize: 13.5, fontWeight: FontWeight.w600, color: inkSoft)),
        subtitle: Text(subtitle, style: const TextStyle(fontSize: 12, color: textMuted)),
        children: children,
      ),
    );
  }

  // ------------------------------------------------------------ 保存页

  Widget _buildSavePage() {
    return _page([
      _hero('保存动图与视频', '粘贴公开作品的链接，或选择设备里的视频，保存为 GIF 动图或 MP4 视频。'),
      _panel(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                const Text('作品链接', style: TextStyle(fontSize: 13.5, fontWeight: FontWeight.w700, color: inkSoft)),
                const Spacer(),
                TextButton.icon(
                  key: const ValueKey('paste-button'),
                  onPressed: _pasteFromClipboard,
                  icon: const Icon(Icons.content_paste_rounded, size: 16),
                  label: const Text('粘贴'),
                ),
                TextButton(
                  onPressed: _dlBusy
                      ? null
                      : () {
                          _linkCtrl.clear();
                          setState(() => _dlOutcome = null);
                          _setFooter('已清空链接与结果。');
                        },
                  child: const Text('清空', style: TextStyle(color: textMuted)),
                ),
              ],
            ),
            const SizedBox(height: 4),
            TextField(
              key: const ValueKey('link-input'),
              controller: _linkCtrl,
              minLines: 2,
              maxLines: 5,
              keyboardType: TextInputType.multiline,
              decoration: const InputDecoration(
                hintText: '粘贴 X、抖音或 B 站的作品链接，也可以直接粘贴分享文字',
              ),
            ),
            const SizedBox(height: 6),
            _fold(
              key: const ValueKey('platform-help'),
              title: '支持哪些平台？',
              subtitle: 'X · 抖音 · B 站',
              children: const [
                Padding(
                  padding: EdgeInsets.only(left: 2, right: 2, bottom: 4),
                  child: Text(
                    'X：粘贴帖子链接或分享文字即可。\n'
                    '抖音：粘贴作品链接或分享短链；图文作品会逐张保存原图。\n'
                    'B 站：粘贴视频链接；链接带分 P 参数时保存对应的一集，未登录时最高 720P。\n\n'
                    '关于水印：本软件保存的是平台公开提供的原始文件，不做任何去水印处理。\n\n'
                    '如果帖子打不开（仅 X）：在电脑浏览器按 F12，切换到 Network 并筛选 mp4，'
                    '右键复制视频地址后粘贴到这里，即可直接保存。\n'
                    '需要登录、付费或仅好友可见的内容，本软件不提供保存方式。',
                    style: TextStyle(fontSize: 12.5, height: 1.6, color: textMuted),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            _smallLabel('保存格式'),
            _formatSelector(
              value: _dlFormat,
              onChanged: (v) => setState(() => _dlFormat = v),
              segments: const [
                ButtonSegment(value: 'gif', label: Text('GIF 动图'), icon: Icon(Icons.gif_box_rounded, size: 18)),
                ButtonSegment(value: 'mp4', label: Text('MP4 视频'), icon: Icon(Icons.movie_creation_outlined, size: 18)),
                ButtonSegment(value: 'auto', label: Text('自动'), icon: Icon(Icons.auto_awesome_outlined, size: 18)),
              ],
            ),
            const SizedBox(height: 16),
            _authRow(),
            const SizedBox(height: 16),
            SizedBox(
              width: double.infinity,
              child: FilledButton.icon(
                key: const ValueKey('fetch-button'),
                onPressed: _dlBusy ? null : _onFetch,
                icon: _dlBusy
                    ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white))
                    : const Icon(Icons.download_rounded, size: 18),
                label: Text(_dlBusy ? '正在保存，请稍候…' : '保存'),
              ),
            ),
          ],
        ),
      ),
      if (_dlOutcome != null) ...[
        _sectionTitle('保存结果'),
        ResultCard(
          key: _dlResultKey,
          outcome: _dlOutcome!,
          busy: _dlBusy,
          onChoice: (c) => _handleChoice(_dlOutcome!, c, download: true),
          onCandidate: _onCandidate,
        ),
      ],
      _sectionTitle('转换设备里的视频'),
      _panel(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _smallLabel('视频文件'),
            InkWell(
              key: const ValueKey('pick-file-button'),
              borderRadius: BorderRadius.circular(16),
              onTap: _cvBusy ? null : _pickConvertFile,
              child: Container(
                width: double.infinity,
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(
                  color: const Color(0xFFF7F8FA),
                  borderRadius: BorderRadius.circular(16),
                  border: Border.all(color: border),
                ),
                child: Row(
                  children: [
                    Container(
                      width: 44,
                      height: 44,
                      decoration: BoxDecoration(color: accentSoft, borderRadius: BorderRadius.circular(13)),
                      child: const Icon(Icons.video_file_rounded, color: accent, size: 23),
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            _convertPickedName ?? '选择视频文件',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontSize: 14.5,
                              fontWeight: FontWeight.w600,
                              color: _convertPickedName == null ? inkSoft : textMain,
                            ),
                          ),
                          const SizedBox(height: 3),
                          Text(
                            _convertPickedName == null ? '点击从设备中选择一个视频（MP4、MOV 等）' : '点击可重新选择',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(fontSize: 11.5, color: textMuted),
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(width: 8),
                    Icon(Icons.chevron_right_rounded, color: _convertPickedName == null ? textMuted : accent),
                  ],
                ),
              ),
            ),
            const SizedBox(height: 18),
            _smallLabel('输出格式'),
            _formatSelector(
              value: _convertFormat,
              onChanged: (v) => setState(() => _convertFormat = v),
              segments: const [
                ButtonSegment(value: 'gif', label: Text('GIF 动图'), icon: Icon(Icons.gif_box_rounded, size: 18)),
                ButtonSegment(value: 'mp4', label: Text('MP4 视频'), icon: Icon(Icons.movie_creation_outlined, size: 18)),
              ],
            ),
            const SizedBox(height: 18),
            SizedBox(
              width: double.infinity,
              child: FilledButton.icon(
                key: const ValueKey('convert-button'),
                onPressed: _cvBusy ? null : _onConvert,
                icon: _cvBusy
                    ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white))
                    : const Icon(Icons.autorenew_rounded, size: 18),
                label: Text(_cvBusy ? '正在转换，请稍候…' : '开始转换'),
              ),
            ),
          ],
        ),
      ),
      if (_cvOutcome != null) ...[
        _sectionTitle('转换结果'),
        ResultCard(
          key: _cvResultKey,
          outcome: _cvOutcome!,
          busy: _cvBusy,
          onChoice: (c) => _handleChoice(_cvOutcome!, c, download: false),
        ),
      ],
    ]);
  }

  Widget _authRow() {
    return Container(
      decoration: BoxDecoration(
        color: _authorized ? accentSoft : const Color(0xFFFAFAFB),
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: _authorized ? const Color(0xFFB7DED8) : border),
      ),
      padding: const EdgeInsets.fromLTRB(6, 8, 12, 8),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.center,
        children: [
          Checkbox(
            key: const ValueKey('authorize-checkbox'),
            value: _authorized,
            activeColor: accent,
            onChanged: (v) => setState(() => _authorized = v ?? false),
          ),
          Expanded(
            child: GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: () => setState(() => _authorized = !_authorized),
              child: const Padding(
                padding: EdgeInsets.symmetric(vertical: 6),
                child: Text(
                  '我确认：内容为自有、已获授权，或发布者允许保存该公开内容',
                  style: TextStyle(fontSize: 13, color: inkSoft, height: 1.45),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }

  // ------------------------------------------------------------ 记录页

  Widget _buildHistoryPage() {
    return _page([
      _hero('保存记录', '这里列出你保存过的文件。重复保存同一条内容时会直接复用已有文件。'),
      Row(
        children: [
          OutlinedButton.icon(
            onPressed: _historyLoading ? null : _refreshHistory,
            icon: const Icon(Icons.refresh_rounded, size: 17),
            label: const Text('刷新'),
          ),
          const SizedBox(width: 8),
          Text(
            _historyRows.isEmpty ? '暂无记录' : '共 ${_historyRows.length} 条',
            style: const TextStyle(fontSize: 13, color: textMuted),
          ),
          const Spacer(),
          if (_historyLoading) const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2)),
        ],
      ),
      const SizedBox(height: 14),
      if (_historyRows.isEmpty)
        _panel(
          child: const Column(
            children: [
              Icon(Icons.history_rounded, size: 34, color: Color(0xFF9CA3AF)),
              SizedBox(height: 10),
              Text('还没有保存记录', style: TextStyle(fontSize: 15, fontWeight: FontWeight.w700, color: inkSoft)),
              SizedBox(height: 4),
              Text('完成一次保存或转换后，会显示在这里。', style: TextStyle(fontSize: 13, color: textMuted)),
            ],
          ),
        )
      else
        for (final row in _historyRows) _historyTile(row),
      if (_historyRows.isNotEmpty) ...[
        const SizedBox(height: 8),
        Wrap(
          spacing: 10,
          runSpacing: 10,
          children: [
            OutlinedButton.icon(
              onPressed: _deleteFiles,
              icon: const Icon(Icons.delete_outline_rounded, size: 17),
              label: const Text('删除已保存的文件'),
            ),
            OutlinedButton.icon(
              onPressed: _clearHistory,
              icon: const Icon(Icons.cleaning_services_outlined, size: 16),
              label: const Text('清空记录'),
            ),
          ],
        ),
        const SizedBox(height: 12),
        const Text(
          '“删除已保存的文件”会移除相册或磁盘中的成品，但保留记录；“清空记录”只清记录，不删除文件。',
          style: TextStyle(fontSize: 12.5, color: textMuted, height: 1.5),
        ),
      ],
    ]);
  }

  Widget _historyTile(HistoryRow row) {
    final isGif = row.fmt == 'gif';
    return Container(
      margin: const EdgeInsets.only(bottom: 10),
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(color: surface, borderRadius: BorderRadius.circular(16), border: Border.all(color: border)),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            width: 42,
            height: 42,
            decoration: BoxDecoration(color: isGif ? accentSoft : infoBg, borderRadius: BorderRadius.circular(12)),
            child: Icon(isGif ? Icons.gif_box_rounded : Icons.movie_creation_outlined, color: isGif ? accent : primaryBlue, size: 22),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    Expanded(
                      child: Text(
                        isGif ? 'GIF 动图' : 'MP4 视频',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(fontSize: 14, fontWeight: FontWeight.w700, color: textMain),
                      ),
                    ),
                    const SizedBox(width: 8),
                    Text(row.sizeText, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w700, color: inkSoft)),
                  ],
                ),
                const SizedBox(height: 4),
                Row(
                  children: [
                    Expanded(
                      child: Text(
                        [
                          if ((row.author ?? '').isNotEmpty) row.author!,
                          row.statusText,
                        ].join(' · '),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 12.5,
                          color: row.isOk ? textMuted : warn,
                          fontWeight: row.isOk ? FontWeight.w400 : FontWeight.w600,
                        ),
                      ),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  // ------------------------------------------------------------ 设置页

  Widget _buildSettingsPage() {
    return _page([
      _hero('设置', '这里可以调整保存偏好、查看运行状态与使用说明。'),
      _panel(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text('保存偏好', style: TextStyle(fontSize: 15, fontWeight: FontWeight.w700, color: textMain)),
            const SizedBox(height: 14),
            _smallLabel('GIF 大小上限'),
            TextField(
              key: const ValueKey('cap-input'),
              controller: _capCtrl,
              keyboardType: const TextInputType.numberWithOptions(decimal: true),
              decoration: const InputDecoration(suffixText: 'MB'),
            ),
            const SizedBox(height: 6),
            const Text(
              '导出的 GIF 超过这个大小时，会先自动压缩；仍然超出时再由你决定如何处理。',
              style: TextStyle(fontSize: 12.5, color: textMuted, height: 1.5),
            ),
            const SizedBox(height: 16),
            SizedBox(
              width: double.infinity,
              child: FilledButton(
                key: const ValueKey('save-settings-button'),
                onPressed: _saveSettings,
                child: const Text('保存设置'),
              ),
            ),
          ],
        ),
      ),
      _sectionTitle('运行状态'),
      _panel(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Container(
                  width: 9,
                  height: 9,
                  decoration: BoxDecoration(color: _doctorOk ? success : const Color(0xFFD1D5DB), shape: BoxShape.circle),
                ),
                const SizedBox(width: 8),
                Text(
                  _doctorOk ? '运行正常' : '尚未检测',
                  style: const TextStyle(fontSize: 14, fontWeight: FontWeight.w700, color: textMain),
                ),
                const Spacer(),
                TextButton(onPressed: _testEngine, child: const Text('重新检测')),
              ],
            ),
            const SizedBox(height: 10),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(14),
              decoration: BoxDecoration(color: const Color(0xFFF7F8FA), borderRadius: BorderRadius.circular(13)),
              child: SelectableText(
                _doctorText ?? '点击“重新检测”查看当前的运行状态。',
                style: const TextStyle(fontSize: 12, color: inkSoft, height: 1.65),
              ),
            ),
            const SizedBox(height: 14),
            Wrap(
              spacing: 10,
              runSpacing: 10,
              children: [
                OutlinedButton.icon(
                  key: const ValueKey('network-check-button'),
                  onPressed: _runNetworkCheck,
                  icon: const Icon(Icons.wifi_tethering_rounded, size: 17),
                  label: const Text('网络检测'),
                ),
                OutlinedButton.icon(
                  key: const ValueKey('diagnostic-log-button'),
                  onPressed: _copyDiagnosticLog,
                  icon: const Icon(Icons.content_copy_rounded, size: 17),
                  label: const Text('复制运行日志'),
                ),
              ],
            ),
            const SizedBox(height: 8),
            const Text(
              '遇到保存失败时，可以复制运行日志以便定位问题。',
              style: TextStyle(fontSize: 12.5, color: textMuted, height: 1.5),
            ),
          ],
        ),
      ),
      _sectionTitle('关于'),
      _panel(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                _brandIcon(44),
                const SizedBox(width: 12),
                const Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(appName, style: TextStyle(fontSize: 16, fontWeight: FontWeight.w800, color: textMain)),
                    SizedBox(height: 2),
                    Text('版本 $appVersion（构建 $appBuild）', style: TextStyle(fontSize: 12.5, color: textMuted)),
                  ],
                ),
              ],
            ),
            const SizedBox(height: 16),
            _infoLine(Icons.link_rounded, '支持平台', 'X、抖音、B 站的公开作品，以及设备里的本地视频。'),
            _infoLine(Icons.folder_outlined, '保存位置', 'GIF 与图片存入相册 Pictures/$appName，视频存入 Movies/$appName。'),
            _infoLine(Icons.verified_user_outlined, '使用规范', '仅用于保存你自有、已获授权或发布者允许保存的公开内容；不提供去水印处理，也不保存需要登录或付费的内容。'),
            _infoLine(Icons.devices_outlined, '系统要求', 'Android 10 及以上系统。'),
          ],
        ),
      ),
    ]);
  }

  Widget _infoLine(IconData icon, String title, String body) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            width: 32,
            height: 32,
            decoration: BoxDecoration(color: accentSoft, borderRadius: BorderRadius.circular(10)),
            child: Icon(icon, size: 17, color: accent),
          ),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(title, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w700, color: textMain)),
                const SizedBox(height: 2),
                Text(body, style: const TextStyle(fontSize: 12.5, color: textMuted, height: 1.5)),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _FetchRequest {
  const _FetchRequest({
    required this.text,
    required this.format,
    required this.maxBytes,
    required this.authorized,
  });

  final String text;
  final String format;
  final int maxBytes;
  final bool authorized;
}
