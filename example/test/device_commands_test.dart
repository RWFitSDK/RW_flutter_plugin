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
  const settings = <String, Map<String, Object>>{
    'CountControl': {'armed': true},
    'PpgSampleRate': {'sampleRate': 1000},
    'CustomerModel': {'model': 'MODEL001'},
    'DeviceSize': {'size': 9},
    'DeviceBodyColor': {'color': 4},
    'VibrationSwitch': {'enabled': false},
    'VibrationDuration': {'durationMs': 350},
  };

  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return {
        'code': 0,
        if (call.method.startsWith('get'))
          ...?settings[call.method.substring(3)],
      };
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test(
    'sends typed settings and reads the corresponding native values',
    () async {
      await ring.setCountControl(true);
      expect(await ring.getCountControl(), true);
      await ring.setPpgSampleRate(1000);
      expect(await ring.getPpgSampleRate(), 1000);
      await ring.setCustomerModel('MODEL001');
      expect(await ring.getCustomerModel(), 'MODEL001');
      await ring.setDeviceSize(9);
      expect(await ring.getDeviceSize(), 9);
      await ring.setDeviceBodyColor(4);
      expect(await ring.getDeviceBodyColor(), 4);
      await ring.setVibrationSwitch(false);
      expect(await ring.getVibrationSwitch(), false);
      await ring.setVibrationDuration(350);
      expect(await ring.getVibrationDuration(), 350);
      expect(calls.map((call) => call.method), [
        for (final key in settings.keys) ...['set$key', 'get$key'],
      ]);
      expect(
        calls
            .where((call) => call.method.startsWith('set'))
            .map((call) => call.arguments),
        settings.values,
      );
    },
  );

  test(
    'limits display length and duration before crossing the channel',
    () async {
      await ring.showCustomText('AbC123', 0);
      await ring.showCustomText('Z', 256);
      expect(calls.first.method, 'showCustomText');
      expect(calls.first.arguments, {'text': 'AbC12', 'durationSeconds': 1});
      expect(calls.last.arguments, {'text': 'Z', 'durationSeconds': 255});
    },
  );

  test('invalid commands never reach the device', () {
    for (final action in [
      () => ring.setPpgSampleRate(-1),
      () => ring.setPpgSampleRate(1001),
      () => ring.setCustomerModel('123456789'),
      () => ring.setCustomerModel('A-B'),
      () => ring.showCustomText('', 5),
      () => ring.showCustomText('你好', 5),
      () => ring.setDeviceSize(-1),
      () => ring.setDeviceSize(256),
      () => ring.setDeviceBodyColor(6),
      () => ring.setVibrationDuration(99),
      () => ring.setVibrationDuration(1001),
      () => ring.controlCompositeMeasurement(2),
    ]) {
      expect(action, throwsArgumentError);
    }
    expect(calls, isEmpty);
  });

  test(
    'maps capabilities and keeps device identity separate from customer model',
    () {
      final menu = FunctionMenu.fromMap({
        'supportMenu': {
          for (final name in [
            ...settings.keys,
            'CustomTextDisplay',
            'CompositeMeasurement',
          ])
            'isSupport$name': true,
        },
      });
      expect(menu.isSupportCountControl, isTrue);
      expect(menu.isSupportPpgSampleRate, isTrue);
      expect(menu.isSupportCustomerModel, isTrue);
      expect(menu.isSupportDeviceSize, isTrue);
      expect(menu.isSupportDeviceBodyColor, isTrue);
      expect(menu.isSupportVibrationSwitch, isTrue);
      expect(menu.isSupportVibrationDuration, isTrue);
      expect(menu.isSupportCustomTextDisplay, isTrue);
      expect(menu.isSupportCompositeMeasurement, isTrue);
      expect(FunctionMenu.fromMap({}).isSupportCompositeMeasurement, isFalse);
      const metadata = {'deviceForm': 1, 'deviceSize': 9, 'deviceBodyColor': 4};
      final scan = BleDevice.fromMap(metadata);
      expect(BleDevice.fromMap(scan.toMap()).deviceSize, 9);
      expect(scan.deviceBodyColor, 4);
      expect(scan.deviceForm, 1);
      expect(BleDevice.fromMap({}).deviceSize, -1);
      final info = FirmwareInfo.fromMap({
        ...metadata,
        'deviceClazz': 'RW1',
        'customerModel': 'TEST',
      });
      expect(info.customerModel, 'TEST');
      expect(info.deviceClazz, 'RW1');
      expect(info.deviceSize, 9);
      expect(info.deviceBodyColor, 4);
      expect(info.deviceForm, 1);
    },
  );

  test(
    'routes count changes, grouped readings and final status independently',
    () async {
      const events = EventChannel('rwfit_ble/events');
      late MockStreamHandlerEventSink sink;
      messenger.setMockStreamHandler(
        events,
        MockStreamHandler.inline(onListen: (_, s) => sink = s),
      );
      final count = ring.onCountControl.first;
      final batches = ring.onCompositeMeasurementData.take(2).toList();
      final completion = ring.onCompositeMeasurementComplete.first;
      await ring.controlCompositeMeasurement(1);
      sink.success({'event': 'rwfit:countControl', 'armed': false});
      sink.success({
        'event': 'rwfit:compositeMeasurementData',
        'results': [
          {'dataType': 4, 'dataValue': 120.0, 'diastolic': 80.0, 'time': 123},
          {'dataType': 11, 'dataValue': 36.6, 'time': 123},
        ],
      });
      sink.success({
        'event': 'rwfit:compositeMeasurementData',
        'results': [
          {'dataType': 1, 'dataValue': 75, 'time': 125},
        ],
      });
      sink.success({
        'event': 'rwfit:compositeMeasurementComplete',
        'isSuccess': false,
        'errorCode': 9,
      });
      expect(await count, isFalse);
      final results = await batches;
      expect(results.first.first.type, HealthType.bloodBp);
      expect(results.first.first.diastolic, 80);
      expect(results.first.last.value, 36.6);
      expect(results.first.last.timestampSec, 123);
      expect(results.last.single.type, HealthType.hr);
      final result = await completion;
      expect(result.isSuccess, isFalse);
      expect(result.errorCode, 9);
      await ring.controlCompositeMeasurement(0);
      expect(
        calls.map((call) => call.method),
        everyElement('controlCompositeMeasurement'),
      );
      expect(calls.map((call) => call.arguments), [
        {'type': 1},
        {'type': 0},
      ]);
    },
  );

  test('preserves measurement error codes and accepts legacy events', () {
    for (final code in [9, 6]) {
      final failed = RealtimeMeasureResult.fromMap({'errorCode': code});
      expect(failed.isSuccess, isFalse);
      expect(failed.errorCode, code);
    }
    final legacy = RealtimeMeasureResult.fromMap({});
    expect(legacy.isSuccess, isTrue);
    expect(legacy.errorCode, 0);
  });

  test('start rejection preserves the SDK error', () async {
    messenger.setMockMethodCallHandler(
      channel,
      (_) async => {'code': 9, 'msg': 'not worn'},
    );
    await expectLater(
      ring.controlCompositeMeasurement(1),
      throwsA(isA<RwfitException>().having((e) => e.code, 'code', 9)),
    );
  });
}
