import 'package:material_ui/material_ui.dart';

import '../engine/engine_models.dart';
import 'theme.dart';

/// 一次处理的结果：状态、关键指标、超限选择与候选确认。
class ResultCard extends StatefulWidget {
  const ResultCard({
    super.key,
    required this.outcome,
    this.busy = false,
    this.onChoice,
    this.onCandidate,
  });

  final EngineOutcome outcome;
  final bool busy;
  final ValueChanged<String>? onChoice;
  final ValueChanged<int>? onCandidate;

  @override
  State<ResultCard> createState() => _ResultCardState();
}

class _ResultCardState extends State<ResultCard> {
  int? _selectedCandidate;

  @override
  void didUpdateWidget(covariant ResultCard oldWidget) {
    super.didUpdateWidget(oldWidget);
    final cands = widget.outcome.candidates;
    if (cands.isNotEmpty && (oldWidget.outcome != widget.outcome || _selectedCandidate == null)) {
      _selectedCandidate = cands.first.originalIndex;
    }
  }

  String _bytesText(int bytes) => '${(bytes / 1000000).toStringAsFixed(2)} MB';

  @override
  Widget build(BuildContext context) {
    final o = widget.outcome;
    final badge = statusBadge(o.status);
    final v = o.verification;
    final warnings = o.warnings.where((w) => w.trim().isNotEmpty).toList();
    final showChoices = o.status == 'needs_user_choice' && o.choices.isNotEmpty;
    final showCandidates = o.status == 'needs_confirmation' && o.candidates.isNotEmpty;

    return Container(
      width: double.infinity,
      decoration: BoxDecoration(
        color: surface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: border),
        boxShadow: const [BoxShadow(color: Color(0x08000000), blurRadius: 16, offset: Offset(0, 6))],
      ),
      padding: const EdgeInsets.all(20),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _pill(badge.label, badge.fg, badge.bg),
              if (o.reused) ...[
                const SizedBox(width: 8),
                _pill('已存在，直接复用', success, successBg),
              ],
            ],
          ),
          const SizedBox(height: 12),
          Text(o.message, style: const TextStyle(fontSize: 14.5, color: textMain, height: 1.55, fontWeight: FontWeight.w500)),

          if (o.sizeBytes != null || o.filePath != null) ...[
            const SizedBox(height: 14),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(14),
              decoration: BoxDecoration(color: const Color(0xFFF7F8FA), borderRadius: BorderRadius.circular(14)),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  if (o.sizeBytes != null)
                    Row(
                      children: [
                        const Icon(Icons.sd_storage_outlined, size: 16, color: textMuted),
                        const SizedBox(width: 6),
                        const Text('文件大小', style: TextStyle(fontSize: 12.5, color: textMuted)),
                        const Spacer(),
                        Text(_bytesText(o.sizeBytes!), style: const TextStyle(fontSize: 14, fontWeight: FontWeight.w700, color: textMain)),
                      ],
                    ),
                  if (v != null) ...[
                    const SizedBox(height: 10),
                    Wrap(
                      spacing: 8,
                      runSpacing: 8,
                      children: [
                        _metric(v.ok ? Icons.verified_rounded : Icons.error_outline_rounded, v.ok ? '文件校验通过' : '文件校验未通过',
                            v.ok ? success : danger),
                        if (v.kind == 'gif' && v.frames != null) _metric(Icons.animation_rounded, '${v.frames} 帧', inkSoft),
                        if (v.kind == 'gif') _metric(Icons.loop_rounded, v.loopInfinite == true ? '无限循环' : '不循环', inkSoft),
                        if (v.durationS != null) _metric(Icons.timer_outlined, '${v.durationS!.toStringAsFixed(2)} 秒', inkSoft),
                      ],
                    ),
                    for (final e in v.errors) ...[
                      const SizedBox(height: 6),
                      Text('· $e', style: const TextStyle(fontSize: 12.5, color: danger, height: 1.45)),
                    ],
                  ],
                  if (o.filePath != null && o.filePath!.isNotEmpty) ...[
                    const SizedBox(height: 10),
                    SelectableText(
                      o.filePath!,
                      maxLines: 2,
                      style: const TextStyle(fontSize: 11.5, color: textMuted, height: 1.45),
                    ),
                  ],
                ],
              ),
            ),
          ],

          if (o.attempts.isNotEmpty) ...[
            const SizedBox(height: 14),
            const Text('压缩记录', style: TextStyle(fontSize: 12.5, fontWeight: FontWeight.w700, color: textMuted)),
            const SizedBox(height: 8),
            for (var i = 0; i < o.attempts.length; i++)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Row(
                  children: [
                    Container(
                      width: 22,
                      height: 22,
                      alignment: Alignment.center,
                      decoration: BoxDecoration(color: const Color(0xFFF1F3F5), borderRadius: BorderRadius.circular(7)),
                      child: Text('${i + 1}', style: const TextStyle(fontSize: 11.5, fontWeight: FontWeight.w700, color: textMuted)),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        '长边 ${o.attempts[i].tier.longEdge} · ${o.attempts[i].tier.fps} fps · ${o.attempts[i].tier.maxColors} 色',
                        style: const TextStyle(fontSize: 13, color: inkSoft),
                      ),
                    ),
                    Text(
                      _bytesText(o.attempts[i].sizeBytes),
                      style: TextStyle(
                        fontSize: 13,
                        fontWeight: FontWeight.w700,
                        color: o.attempts[i].withinLimit ? success : textMain,
                      ),
                    ),
                    const SizedBox(width: 8),
                    Icon(o.attempts[i].withinLimit ? Icons.check_circle_rounded : Icons.remove_circle_outline_rounded,
                        size: 16, color: o.attempts[i].withinLimit ? success : textMuted),
                  ],
                ),
              ),
          ],

          if (showChoices && o.prompt.isNotEmpty) ...[
            const SizedBox(height: 6),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(14),
              decoration: BoxDecoration(color: warnBg, borderRadius: BorderRadius.circular(14)),
              child: Text(o.prompt, style: const TextStyle(fontSize: 13.5, fontWeight: FontWeight.w600, color: textMain, height: 1.55)),
            ),
          ] else if (showCandidates && o.prompt.isNotEmpty) ...[
            const SizedBox(height: 12),
            Text(o.prompt, style: const TextStyle(fontSize: 13.5, color: textMain, height: 1.5)),
          ],

          if (showChoices) ...[
            const SizedBox(height: 14),
            Wrap(
              spacing: 10,
              runSpacing: 10,
              children: [
                for (final choice in o.choices)
                  if (choice == 'continue' || choice == 'adjust_cap')
                    FilledButton(
                      key: ValueKey('choice-$choice'),
                      onPressed: widget.busy ? null : () => widget.onChoice?.call(choice),
                      child: Text(choiceLabel(choice)),
                    )
                  else
                    OutlinedButton(
                      key: ValueKey('choice-$choice'),
                      onPressed: widget.busy ? null : () => widget.onChoice?.call(choice),
                      child: Text(choiceLabel(choice)),
                    ),
              ],
            ),
          ],

          if (showCandidates) ...[
            const SizedBox(height: 12),
            const Text('选择要保存的一项', style: TextStyle(fontSize: 12.5, fontWeight: FontWeight.w700, color: textMuted)),
            const SizedBox(height: 8),
            Container(
              decoration: BoxDecoration(border: Border.all(color: border), borderRadius: BorderRadius.circular(14)),
              child: Column(
                children: [
                  for (var i = 0; i < o.candidates.length; i++)
                    InkWell(
                      key: ValueKey('candidate-${o.candidates[i].originalIndex}'),
                      borderRadius: BorderRadius.circular(13),
                      onTap: () => setState(() => _selectedCandidate = o.candidates[i].originalIndex),
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
                        decoration: BoxDecoration(
                          color: _selectedCandidate == o.candidates[i].originalIndex ? accentSoft : Colors.transparent,
                          border: i == 0 ? null : const Border(top: BorderSide(color: border)),
                        ),
                        child: Row(
                          children: [
                            Icon(
                              _selectedCandidate == o.candidates[i].originalIndex
                                  ? Icons.radio_button_checked_rounded
                                  : Icons.radio_button_off_rounded,
                              size: 20,
                              color: _selectedCandidate == o.candidates[i].originalIndex ? accent : textMuted,
                            ),
                            const SizedBox(width: 10),
                            Expanded(
                              child: Text(o.candidates[i].displayText, style: const TextStyle(fontSize: 13.5, color: textMain)),
                            ),
                          ],
                        ),
                      ),
                    ),
                ],
              ),
            ),
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              child: FilledButton(
                key: const ValueKey('confirm-candidate'),
                onPressed: widget.busy || _selectedCandidate == null
                    ? null
                    : () => widget.onCandidate?.call(_selectedCandidate!),
                child: const Text('保存所选项'),
              ),
            ),
          ],

          if (warnings.isNotEmpty) ...[
            const SizedBox(height: 12),
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(color: warnBg, borderRadius: BorderRadius.circular(12)),
              child: Text('提示：${warnings.join('\n提示：')}', style: const TextStyle(fontSize: 12.5, color: warn, height: 1.5)),
            ),
          ],

          if (o.nextStep.isNotEmpty) ...[
            const SizedBox(height: 12),
            Text('下一步 · ${o.nextStep}', style: const TextStyle(fontSize: 12.5, color: textMuted, height: 1.5)),
          ],

          if (widget.busy) ...[
            const SizedBox(height: 16),
            const ClipRRect(
              borderRadius: BorderRadius.all(Radius.circular(99)),
              child: LinearProgressIndicator(minHeight: 3, backgroundColor: Color(0xFFECEEF1)),
            ),
          ],
        ],
      ),
    );
  }

  Widget _pill(String label, Color fg, Color bg) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
        decoration: BoxDecoration(color: bg, borderRadius: BorderRadius.circular(99)),
        child: Text(label, style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700, color: fg)),
      );

  Widget _metric(IconData icon, String label, Color color) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 5),
        decoration: BoxDecoration(color: Colors.white, borderRadius: BorderRadius.circular(9), border: Border.all(color: border)),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 14, color: color),
            const SizedBox(width: 5),
            Text(label, style: TextStyle(fontSize: 12, fontWeight: FontWeight.w600, color: color)),
          ],
        ),
      );
}
