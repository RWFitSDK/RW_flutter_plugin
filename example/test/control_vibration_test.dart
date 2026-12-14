import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:rwfit_ble/rwfit_ble.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('rwfit_ble/methods');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final ring = RwfitBle.instance;
  final calls = <MethodCall>[];

  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return {'code': 0};
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('reads the vibration capability and defaults to unsupported', () {
    expect(FunctionMenu.fromMap({}).isSupportVibrationControl, isFalse);
    final menu = FunctionMenu.fromMap({
      'supportMenu': {'isSupportVibrationControl': true},
    });
    expect(menu.isSupportVibrationControl, isTrue);
  });

  test(
    'single and continuous vibration default to zero loop parameters',
    () async {
      for (final mode in [1, 15, 255]) {
        await ring.controlVibration(mode: mode, strength: 2);
        expect(calls.last.method, 'controlVibration');
        expect(calls.last.arguments, {
          'mode': mode,
          'strength': 2,
          'groupCount': 0,
          'frequency': 0,
          'pause': 0,
        });
      }
    },
  );

  test('passes loop parameters in SDK units and clears them on stop', () async {
    for (final strength in [3, 0]) {
      await ring.controlVibration(
        mode: 255,
        strength: strength,
        groupCount: 15,
        frequency: 10,
        pause: 255,
      );
      expect(calls.last.arguments, {
        'mode': 255,
        'strength': strength,
        'groupCount': strength == 0 ? 0 : 15,
        'frequency': strength == 0 ? 0 : 10,
        'pause': strength == 0 ? 0 : 255,
      });
    }
  });

  test('rejects invalid and incomplete patterns before sending', () {
    for (final (mode, strength, count, frequency, pause) in [
      (0, 1, 0, 0, 0),
      (16, 1, 0, 0, 0),
      (1, 4, 0, 0, 0),
      (3, 1, 3, 2, 10),
      (255, 1, 1, 0, 0),
      (255, 1, 16, 1, 1),
      (255, 1, 1, 11, 1),
      (255, 1, 1, 1, 256),
    ]) {
      expect(
        () => ring.controlVibration(
          mode: mode,
          strength: strength,
          groupCount: count,
          frequency: frequency,
          pause: pause,
        ),
        throwsArgumentError,
      );
    }
    expect(calls, isEmpty);
  });

  test('preserves the native error code', () async {
    messenger.setMockMethodCallHandler(
      channel,
      (_) async => {'code': 42, 'msg': 'controlVibration failed'},
    );
    await expectLater(
      ring.controlVibration(mode: 3, strength: 2),
      throwsA(isA<RwfitException>().having((e) => e.code, 'code', 42)),
    );
  });
}
