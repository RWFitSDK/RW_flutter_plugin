import 'dart:async';

import 'package:material_ui/material_ui.dart';
import 'package:rwfit_ble/rwfit_ble.dart';

import '../demo_controller.dart';
import '../health_metadata.dart';
import '../health_store.dart';
import '../i18n.dart';

class CompositeMeasurementDialog extends StatefulWidget {
  const CompositeMeasurementDialog({super.key, required this.controller});
  final DemoController controller;

  @override
  State<CompositeMeasurementDialog> createState() =>
      _CompositeMeasurementDialogState();
}

class _CompositeMeasurementDialogState
    extends State<CompositeMeasurementDialog> {
  late final int _generation;
  late final StreamSubscription<List<RealtimeData>> _data;
  late final StreamSubscription<RealtimeMeasureResult> _completion;
  final _results = <String, DemoHealthRecord>{};
  bool _active = false;
  bool _busy = false;
  String? _status;

  bool get _connected =>
      widget.controller.connected &&
      widget.controller.connectionGeneration == _generation;

  @override
  void initState() {
    super.initState();
    _generation = widget.controller.connectionGeneration;
    final ring = widget.controller.ring;
    _data = ring.onCompositeMeasurementData.listen((values) {
      if (!_active || !_connected) return;
      setState(() {
        for (final value in values) {
          final record = DemoHealthStore.parseRealtime(value);
          if (record != null) _results[record.type] = record;
        }
      });
    });
    _completion = ring.onCompositeMeasurementComplete.listen((result) {
      if (!_active) return;
      setState(() {
        _active = false;
        _status = result.isSuccess
            ? demoTr('检测结束', 'Finished')
            : _failure(result.errorCode);
      });
    });
  }

  String _failure(int code) => code == 9
      ? demoTr(
          '本次检测失败，请检查佩戴后重试',
          'Measurement failed. Check the fit and try again.',
        )
      : demoTr('检测失败（$code）', 'Measurement failed ($code)');

  Future<void> _toggle() async {
    if (!_connected || _busy) return;
    final start = !_active;
    setState(() {
      _busy = true;
      if (start) {
        _results.clear();
        _active = true;
      }
      _status = start ? demoTr('正在启动', 'Starting') : demoTr('正在停止', 'Stopping');
    });
    try {
      await widget.controller.ring.controlCompositeMeasurement(start ? 1 : 0);
      if (!mounted) return;
      if (start && _active) _status = demoTr('检测中', 'Measuring');
      if (!start && _active) {
        _active = false;
        _status = demoTr('已停止', 'Stopped');
      }
    } catch (error) {
      if (!mounted) return;
      if (start) _active = false;
      _status = error is RwfitException ? _failure(error.code) : '$error';
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  void dispose() {
    _data.cancel();
    _completion.cancel();
    if (_active && _connected && !_busy) {
      unawaited(
        widget.controller.ring.controlCompositeMeasurement(0).catchError((
          Object e,
        ) {
          debugPrint('Stopping composite measurement failed: $e');
        }),
      );
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: widget.controller,
    builder: (context, _) => PopScope(
      canPop: !_busy || !_connected,
      child: AlertDialog(
        title: Text(demoTr('实时综合检测', 'Composite measurement')),
        scrollable: true,
        content: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              _connected
                  ? _status ??
                        demoTr('请佩戴好设备后开始', 'Wear the device before starting')
                  : demoTr(
                      '连接已变化，请重新打开',
                      'Connection changed. Reopen this dialog.',
                    ),
            ),
            for (final record in _results.values)
              ListTile(
                contentPadding: EdgeInsets.zero,
                title: Text(healthDefinitionFor(record.type).title),
                trailing: Text(record.valueText),
              ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: _busy && _connected
                ? null
                : () => Navigator.pop(context),
            child: Text(demoTr('关闭', 'Close')),
          ),
          FilledButton(
            onPressed: _busy || !_connected ? null : _toggle,
            child: Text(_active ? demoTr('停止', 'Stop') : demoTr('开始', 'Start')),
          ),
        ],
      ),
    ),
  );
}
