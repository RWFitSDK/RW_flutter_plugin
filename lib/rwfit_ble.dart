/// RWFIT 智能戒指 BLE Flutter 插件 —— 对外统一入口。
///
/// 用法见 README / example。所有请求-响应方法返回 [Future]（失败抛 [RwfitException]）；
/// 设备主动上报通过 typed [Stream] 暴露。
library;

import 'src/rwfit_channels.dart';
import 'src/rwfit_constants.dart';
import 'src/rwfit_models.dart';

export 'src/rwfit_constants.dart';
export 'src/rwfit_models.dart';
export 'src/rwfit_channels.dart' show RwfitException;

/// RWFIT 戒指插件单例。`RwfitBle.instance` 获取。
class RwfitBle {
  RwfitBle._();
  static final RwfitBle instance = RwfitBle._();

  // ==================== 初始化 ====================

  /// 初始化 SDK（应用启动时调用一次）。
  Future<void> init() => callAsync('initSDK');

  Future<String> getSdkVersion() async =>
      (await callAsync('getSDKVersion'))['version'] as String;

  /// 插件版本（格式 pluginVersion_sdkVersion）。
  Future<String> getPluginVersion() async =>
      (await callAsync('getPluginVersion'))['pluginVersion'] as String;

  // ==================== 扫描 ====================

  /// 开始扫描支持的设备；两端均在 10 秒后自动结束。
  Future<void> startScan() => callAsync('startScan');

  Future<void> stopScan() => callAsync('stopScan');

  Stream<BleDevice> get onScanResult =>
      onEvent(RwfitEvents.scanResult).map(BleDevice.fromMap);

  Stream<void> get onScanFinish => onEvent(RwfitEvents.scanFinish).map((_) {});

  // ==================== 连接 ====================

  /// 直接传扫描得到的 [BleDevice]（含 iOS uuid），内部 toMap 回传原生。
  Future<void> connect(BleDevice device) =>
      callAsync('connectDevice', device.toMap());

  Future<void> disconnect() => callAsync('disconnect');

  /// [iOS 专用] 设置绑定状态；Android no-op。
  Future<void> iosSetBindedStatus(bool isBinded) =>
      callAsync('iOSSetBindedStatus', {'isBinded': isBinded});

  /// 重连已绑定设备。Android 必传 device(mac)；iOS 可传空走内置重连。
  Future<void> reconnect([BleDevice? device]) =>
      callAsync('reconnectDevice', device?.toMap() ?? const {});

  Future<bool> isConnected() async =>
      (await callAsync('isBleConnected'))['connected'] as bool;

  Stream<ConnectStateEvent> get onConnectState =>
      onEvent(RwfitEvents.connectState).map(ConnectStateEvent.fromMap);

  /// 设备功能表就绪（真正可用信号）；收到后才可发业务指令。
  Stream<FunctionMenu> get onFunctionMenu =>
      onEvent(RwfitEvents.functionMenu).map(FunctionMenu.fromMap);

  // ==================== 设备信息 ====================

  Future<int> getPower() async => (await callAsync('getPower'))['power'] as int;

  /// 设备电量变化主动推送（与 [getPower] 查询同源）。
  /// 两端均支持；充电状态依赖设备固件，旧固件未返回时 `charging` 恒为 false。
  Stream<BatteryInfo> get onBatteryChanged =>
      onEvent(RwfitEvents.batteryChanged).map(BatteryInfo.fromMap);

  Future<FirmwareInfo> getFirmwareVersion() async =>
      FirmwareInfo.fromMap(await callAsync('getFirmwareVersion'));

  /// 设备就绪（收到 [onFunctionMenu]）后获取 MAC，如 `FF:FF:FF:FF:FF:FF`。
  /// Android 返回插件保存的设备地址；iOS 通过 SDK 指令读取。
  /// SDK 返回失败或地址为空时抛 [RwfitException]；本地持久化由 App 负责。
  Future<String> getMacAddress() async =>
      (await callAsync('ringGetMacAddress'))['mac'] as String;

  /// 显示自定义数字 3 秒，再次调用更新数字并重新计时。
  /// 需 [FunctionMenu.isSupportCustomNumberDisplay]；数字限制在 0–9999。
  /// 等待 SDK 操作结果，失败抛 [RwfitException]。
  Future<void> showCustomNumber(int number) =>
      callAsync('showCustomNumber', {'number': number.clamp(0, 9999)});

  /// 控制计数识别，不清零累计计数。
  Future<void> setCountControl(bool armed) =>
      callAsync('setCountControl', {'armed': armed});
  Future<bool> getCountControl() async =>
      (await callAsync('getCountControl'))['armed'] as bool;

  /// 设备主动推送的计数识别开关状态，不含计数值。
  Stream<bool> get onCountControl =>
      onEvent(RwfitEvents.countControl).map((event) => event['armed'] as bool);

  /// 采样率单位为 Hz，可用值取决于固件。
  Future<void> setPpgSampleRate(int sampleRate) {
    RangeError.checkValueInInterval(sampleRate, 0, 1000, 'sampleRate');
    return callAsync('setPpgSampleRate', {'sampleRate': sampleRate});
  }

  Future<int> getPpgSampleRate() async =>
      (await callAsync('getPpgSampleRate'))['sampleRate'] as int;

  /// 客户型号仅用于业务区分，OTA 仍按 [FirmwareInfo.deviceClazz] 匹配。
  Future<void> setCustomerModel(String model) {
    if (!RegExp(r'^[a-zA-Z0-9]{1,8}$').hasMatch(model)) {
      throw ArgumentError.value(model, 'model', '需填写 1–8 个英文字母或数字');
    }
    return callAsync('setCustomerModel', {'model': model});
  }

  Future<String> getCustomerModel() async =>
      (await callAsync('getCustomerModel'))['model'] as String;

  /// 显示前 5 个英文字母或数字，持续 1–255 秒。设备确认后返回。
  Future<void> showCustomText(String text, int durationSeconds) {
    if (!RegExp(r'^[a-zA-Z0-9]+$').hasMatch(text)) {
      throw ArgumentError.value(text, 'text', '需填写英文字母或数字');
    }
    return callAsync('showCustomText', {
      'text': text.length > 5 ? text.substring(0, 5) : text,
      'durationSeconds': durationSeconds.clamp(1, 255),
    });
  }

  /// 设备尺寸号，0 表示未设置。
  Future<void> setDeviceSize(int size) {
    RangeError.checkValueInInterval(size, 0, 255, 'size');
    return callAsync('setDeviceSize', {'size': size});
  }

  Future<int> getDeviceSize() async =>
      (await callAsync('getDeviceSize'))['size'] as int;

  /// 0 未设置、1 黑、2 粉、3 红、4 银、5 金。
  Future<void> setDeviceBodyColor(int color) {
    RangeError.checkValueInInterval(color, 0, 5, 'color');
    return callAsync('setDeviceBodyColor', {'color': color});
  }

  Future<int> getDeviceBodyColor() async =>
      (await callAsync('getDeviceBodyColor'))['color'] as int;

  Future<void> setVibrationSwitch(bool enabled) =>
      callAsync('setVibrationSwitch', {'enabled': enabled});
  Future<bool> getVibrationSwitch() async =>
      (await callAsync('getVibrationSwitch'))['enabled'] as bool;

  /// 单次震动时长（毫秒），与震动间隔、闹钟震动次数独立。
  Future<void> setVibrationDuration(int durationMs) {
    RangeError.checkValueInInterval(durationMs, 100, 1000, 'durationMs');
    return callAsync('setVibrationDuration', {'durationMs': durationMs});
  }

  Future<int> getVibrationDuration() async =>
      (await callAsync('getVibrationDuration'))['durationMs'] as int;

  Future<void> setUserInfo(UserInfo info) =>
      callAsync('setUserInfo', info.toMap());

  Future<void> setTimeFormat(int format) =>
      callAsync('setTimeFormat', {'format': format});

  /// 设备支持的功能列表（动态结构，保留 Map 逃生舱）。
  Future<Map<String, dynamic>> getFunctionList() =>
      callAsync('getFunctionList');

  Future<void> setRingBtName(String name) =>
      callAsync('setRingBtName', {'name': name});

  // =============== 7 项全天健康检测 + PPG（共用 TimedConfig）===============

  Future<TimedConfig> getTimedHeartRate() async =>
      TimedConfig.fromMap(await callAsync('getTimedHeartRate'));
  Future<void> setTimedHeartRate(TimedConfig c) =>
      callAsync('setTimedHeartRate', c.toMap());

  Future<TimedConfig> getTimedBloodOxygen() async =>
      TimedConfig.fromMap(await callAsync('getTimedBloodOxygen'));
  Future<void> setTimedBloodOxygen(TimedConfig c) =>
      callAsync('setTimedBloodOxygen', c.toMap());

  Future<TimedConfig> getTimedHRV() async =>
      TimedConfig.fromMap(await callAsync('getTimedHRV'));
  Future<void> setTimedHRV(TimedConfig c) =>
      callAsync('setTimedHRV', c.toMap());

  Future<TimedConfig> getTimedStress() async =>
      TimedConfig.fromMap(await callAsync('getTimedStress'));
  Future<void> setTimedStress(TimedConfig c) =>
      callAsync('setTimedStress', c.toMap());

  Future<TimedConfig> getTimedBloodSugar() async =>
      TimedConfig.fromMap(await callAsync('getTimedBloodSugar'));
  Future<void> setTimedBloodSugar(TimedConfig c) =>
      callAsync('setTimedBloodSugar', c.toMap());

  Future<TimedConfig> getTimedBloodPressure() async =>
      TimedConfig.fromMap(await callAsync('getTimedBloodPressure'));
  Future<void> setTimedBloodPressure(TimedConfig c) =>
      callAsync('setTimedBloodPressure', c.toMap());

  Future<TimedConfig> getTimedBodyTemperature() async =>
      TimedConfig.fromMap(await callAsync('getTimedBodyTemperature'));
  Future<void> setTimedBodyTemperature(TimedConfig c) =>
      callAsync('setTimedBodyTemperature', c.toMap());

  Future<TimedConfig> getTimedPPG() async =>
      TimedConfig.fromMap(await callAsync('getTimedPPG'));
  Future<void> setTimedPPG(TimedConfig c) =>
      callAsync('setTimedPPG', c.toMap());

  // ==================== 实时测量 ====================

  /// 同一时间只能开启一种；切换前先 [stopRealtimeMeasure]。
  ///
  /// Android 端 [stopRealtimeMeasure] 会等会话真正结束（收到结束帧或超时）才完成，
  /// 失败（如超时）抛 [RwfitException]；iOS 端下发停止指令后立即完成。
  Future<void> startRealtimeMeasure(RealtimeMetric m) =>
      callAsync('controlHealthData', {'key': m.key, 'state': 1});

  Future<void> stopRealtimeMeasure(RealtimeMetric m) =>
      callAsync('controlHealthData', {'key': m.key, 'state': 0});

  Stream<RealtimeData> get onRealtimeData =>
      onEvent(RwfitEvents.healthData).map(RealtimeData.fromMap);

  /// 当前单次实时测量完成。应在 [startRealtimeMeasure] 前订阅。
  ///
  /// 两端均返回本次检测的 [RealtimeMeasureResult.isSuccess] 和 [RealtimeMeasureResult.errorCode]。
  Stream<RealtimeMeasureResult> get onRealtimeMeasureComplete => onEvent(
    RwfitEvents.realtimeMeasureComplete,
  ).map(RealtimeMeasureResult.fromMap);

  /// 综合检测，1 启动，0 停止。与单项检测互斥。
  /// 启动前订阅 [onCompositeMeasurementData] 和 [onCompositeMeasurementComplete]。
  /// 启动等待设备确认，停止等待当前会话结束。
  Future<void> controlCompositeMeasurement(int type) {
    RangeError.checkValueInInterval(type, 0, 1, 'type');
    return callAsync('controlCompositeMeasurement', {'type': type});
  }

  /// 每个事件保留同一批的全部检测项，收到数据不代表整轮结束。
  Stream<List<RealtimeData>> get onCompositeMeasurementData =>
      onEvent(RwfitEvents.compositeMeasurementData).map(
        (event) => (event['results'] as List)
            .cast<Map<dynamic, dynamic>>()
            .map(RealtimeData.fromMap)
            .toList(growable: false),
      );

  /// 成功启动后每轮只推送一次结束结果。错误码仅说明本轮检测的失败原因。
  Stream<RealtimeMeasureResult> get onCompositeMeasurementComplete => onEvent(
    RwfitEvents.compositeMeasurementComplete,
  ).map(RealtimeMeasureResult.fromMap);

  // ==================== 多运动 ====================

  /// 查询设备当前运动类型和控制状态。开始新运动前应先调用。
  Future<WorkoutState> getWorkoutState() async =>
      WorkoutState.fromMap(await callAsync('getWorkoutState'));

  /// 开始/继续/暂停/结束多运动。两端统一只返回成功或失败。
  Future<void> controlWorkout(int sportType, WorkoutControlType controlType) {
    if (sportType < 7 || sportType > 161) {
      throw RangeError.range(sportType, 7, 161, 'sportType');
    }
    if (controlType == WorkoutControlType.unknown) {
      throw ArgumentError.value(controlType, 'controlType', '不能发送 unknown');
    }
    return callAsync('controlWorkout', {
      'sportType': sportType,
      'controlType': controlType.value,
    });
  }

  /// 开启或关闭设备实时运动数据通知。
  ///
  /// 连接设备后，先订阅 [onWorkoutRealtimeData]，再传入 `true` 开启实时数据。
  /// 离开运动页面时传入 `false` 关闭，并取消订阅。
  ///
  /// 两端均等待设备 ACK 才完成（SDK 260922 起），失败抛 [RwfitException]。
  Future<void> setWorkoutRealtimeEnabled(bool enabled) =>
      callAsync('setWorkoutRealtimeEnabled', {'enabled': enabled});

  Stream<WorkoutRealtimeData> get onWorkoutRealtimeData =>
      onEvent(RwfitEvents.workoutRealtimeData).map(WorkoutRealtimeData.fromMap);

  /// 同步设备保存的多运动报告。
  Future<List<WorkoutReport>> getWorkoutReports() async {
    final data =
        (await callAsync('getWorkoutReports'))['data'] as List? ?? const [];
    return data.map((item) => WorkoutReport.fromMap(item as Map)).toList();
  }

  // ==================== 设备控制 ====================

  Future<void> findDevice() => callAsync('controlFindDevice');

  Future<void> powerOff() =>
      callAsync('setPowerOff', {'type': PowerOffType.shutdown.value});

  Future<void> factoryReset() =>
      callAsync('setPowerOff', {'type': PowerOffType.factoryReset.value});

  /// 拍照控制：state=1 进入拍照模式, 0 退出。触发经 [onTouchEvent]（action=cameraTakePicture）。
  Future<void> controlPhoto(int state) =>
      callAsync('controlTakePhoto', {'state': state});

  /// 拍照触发 / 物理键 / 音乐控制统一从这里来（按 action 区分）。
  Stream<TouchEvent> get onTouchEvent =>
      onEvent(RwfitEvents.touchEvent).map(TouchEvent.fromMap);

  /// 来电控制是平台系统能力；当前仅 Android 原生 SDK 支持。
  Future<void> controlPhone(CallControlAction action) =>
      callAsync('controlPhone', {'action': action.commandValue});

  /// 设备发起的接听/拒接动作；当前仅 Android 上报。
  Stream<CallControlEvent> get onCallControl =>
      onEvent(RwfitEvents.callControl).map(CallControlEvent.fromMap);

  Future<bool> getMuslimCountEnabled() async {
    final enabled = (await callAsync('getMuslimCountEnabled'))['enabled'];
    return enabled == true || (enabled is num && enabled != 0);
  }

  Future<void> setMuslimCountEnabled(bool enabled) =>
      callAsync('setMuslimCountEnabled', {'enabled': enabled});

  Future<HeartRateAlertConfig> getHeartRateAlert() async =>
      HeartRateAlertConfig.fromMap(await callAsync('getHeartRateAlert'));

  Future<void> setHeartRateAlert(HeartRateAlertConfig config) {
    _validateAlertThreshold(config.highThreshold, 'highThreshold');
    if (config.lowThreshold != null) {
      _validateAlertThreshold(config.lowThreshold!, 'lowThreshold');
    }
    return callAsync('setHeartRateAlert', config.toMap());
  }

  Future<BloodOxygenAlertConfig> getBloodOxygenAlert() async =>
      BloodOxygenAlertConfig.fromMap(await callAsync('getBloodOxygenAlert'));

  Future<void> setBloodOxygenAlert(BloodOxygenAlertConfig config) {
    _validateAlertThreshold(config.lowThreshold, 'lowThreshold');
    return callAsync('setBloodOxygenAlert', config.toMap());
  }

  Stream<HealthAlertEvent> get onHealthAlert =>
      onEvent(RwfitEvents.healthAlert).map(HealthAlertEvent.fromMap);

  /// 主动控制震动。需 [FunctionMenu.isSupportVibrationControl]，请等上次调用完成。
  ///
  /// [mode] 为 1–15 次或 255（持续或循环）。[strength] 为 1 弱、2 中、3 强，
  /// 传 0 停止并忽略循环参数。持续震动时保留三个默认值。
  /// 节奏循环需设 [mode] 为 255，并同时指定 [groupCount]（每组 1–15 次）、
  /// [frequency]（每秒 1–10 次）和 [pause]（组间停顿 1–255，单位 100 ms）。
  Future<void> controlVibration({
    required int mode,
    required int strength,
    int groupCount = 0,
    int frequency = 0,
    int pause = 0,
  }) {
    if (mode != 255) RangeError.checkValueInInterval(mode, 1, 15, 'mode');
    RangeError.checkValueInInterval(strength, 0, 3, 'strength');
    if (strength == 0) {
      groupCount = frequency = pause = 0;
    } else if (groupCount != 0 || frequency != 0 || pause != 0) {
      if (mode != 255) {
        throw ArgumentError.value(mode, 'mode', '节奏循环需要 mode = 255');
      }
      RangeError.checkValueInInterval(groupCount, 1, 15, 'groupCount');
      RangeError.checkValueInInterval(frequency, 1, 10, 'frequency');
      RangeError.checkValueInInterval(pause, 1, 255, 'pause');
    }
    return callAsync('controlVibration', {
      'mode': mode,
      'strength': strength,
      'groupCount': groupCount,
      'frequency': frequency,
      'pause': pause,
    });
  }

  Future<int> getVibrationInterval() async =>
      (await callAsync('getVibrationInterval'))['intervalMs'] as int;

  Future<void> setVibrationInterval(int intervalMs) {
    if (intervalMs < 100 || intervalMs > 1000) {
      throw RangeError.range(intervalMs, 100, 1000, 'intervalMs');
    }
    return callAsync('setVibrationInterval', {'intervalMs': intervalMs});
  }

  /// 启动心率校正；过程与最终结果从 [onHeartRateCalibration] 接收。
  Future<void> startHeartRateCalibration() =>
      callAsync('startHeartRateCalibration');

  Stream<HeartRateCalibrationResult> get onHeartRateCalibration => onEvent(
    RwfitEvents.heartRateCalibration,
  ).map(HeartRateCalibrationResult.fromMap);

  Future<bool> getFallDetect() async =>
      (await callAsync('getFallDetect'))['enabled'] as bool;

  Future<void> setFallDetect(bool enabled) =>
      callAsync('setFallDetect', {'enabled': enabled});

  Future<int> getCountReminderInterval() async =>
      (await callAsync('getCountReminderInterval'))['intervalMinutes'] as int;

  Future<void> setCountReminderInterval(int intervalMinutes) {
    if (!const [0, 30, 60, 90, 120].contains(intervalMinutes)) {
      throw ArgumentError.value(
        intervalMinutes,
        'intervalMinutes',
        '仅支持 0、30、60、90、120 分钟',
      );
    }
    return callAsync('setCountReminderInterval', {
      'intervalMinutes': intervalMinutes,
    });
  }

  // ---- 久坐 / 喝水提醒 ----

  /// 久坐提醒配置。功能表位 [FunctionMenu.isSupportSedentary]；
  /// 时段内持续久坐超过间隔后设备震动提醒。
  Future<ReminderConfig> getSedentaryReminder() async =>
      ReminderConfig.fromMap(await callAsync('getSedentaryRemind'));

  Future<void> setSedentaryReminder(ReminderConfig c) =>
      callAsync('setSedentaryRemind', c.toMap());

  /// 喝水提醒配置。功能表位 [FunctionMenu.isDrink]；
  /// 时段内设备按间隔周期性震动提醒喝水。
  Future<ReminderConfig> getDrinkReminder() async =>
      ReminderConfig.fromMap(await callAsync('getDrinkRemind'));

  Future<void> setDrinkReminder(ReminderConfig c) =>
      callAsync('setDrinkRemind', c.toMap());

  /// 开启或关闭 PPG/ACC/PPG Red/IR 原始数据采集。
  Future<void> controlSensorRaw(bool enabled, SensorRawSelection selection) =>
      callAsync('controlSensorRaw', {
        'enabled': enabled,
        'sensorType': selection.value,
      });

  Future<List<SensorRawPacket>> getSensorRawHistory() async {
    final data =
        (await callAsync('getSensorRawHistory'))['data'] as List? ?? const [];
    return data.map((item) => SensorRawPacket.fromMap(item as Map)).toList();
  }

  Stream<SensorRawPacket> get onSensorRawData =>
      onEvent(RwfitEvents.sensorRawData).map(SensorRawPacket.fromMap);

  Stream<SensorRawStoppedEvent> get onSensorRawStopped =>
      onEvent(RwfitEvents.sensorRawStopped).map(SensorRawStoppedEvent.fromMap);

  void _validateAlertThreshold(int value, String name) {
    if (value < 0 || value > 254) {
      throw RangeError.range(value, 0, 254, name);
    }
  }

  // ---- 闹钟（全量下发）----

  Future<List<Alarm>> getAlarm() async {
    final data = (await callAsync('getAlarm'))['data'] as List? ?? const [];
    return data.map((e) => Alarm.fromMap(e as Map)).toList();
  }

  Future<void> setAlarm(List<Alarm> alarms) =>
      callAsync('setAlarm', {'alarms': alarms.map((a) => a.toMap()).toList()});

  Future<void> deleteAllAlarm() => callAsync('deleteAllAlarm');

  // ---- 屏幕 ----

  Future<ScheduleToggle> getRaiseBrightScreen() async =>
      ScheduleToggle.fromMap(await callAsync('getRaiseBrightScreen'));
  Future<void> setRaiseBrightScreen(ScheduleToggle c) =>
      callAsync('setRaiseBrightScreen', c.toMap());

  Future<int> getBrightScreenTime() async =>
      (await callAsync('getBrightScreenTime'))['timeSecond'] as int;
  Future<void> setBrightScreenTime(int timeSecond) =>
      callAsync('setBrightScreenTime', {'timeSecond': timeSecond});

  Future<ScheduleToggle> getBrightScreenSleepTime() async =>
      ScheduleToggle.fromMap(await callAsync('getBrightScreenSleepTime'));
  Future<void> setBrightScreenSleepTime(ScheduleToggle c) =>
      callAsync('setBrightScreenSleepTime', c.toMap());

  Future<LedLevel> getRingLedLevel() async =>
      LedLevel.fromMap(await callAsync('getRingLedLevel'));
  Future<void> setRingLedLevel(LedLevel c) =>
      callAsync('setRingLedLevel', c.toMap());

  // ---- 视频 HID / HID 配对 ----

  Future<int> getVideoHid() async =>
      (await callAsync('getVideoHid'))['hidOpen'] as int;

  /// 设置 HID 模式。hidOpen: 0=关闭, 1=视频, 2=Book, 3=Music。
  Future<void> setVideoHid(int hidOpen) =>
      callAsync('setVideoHid', {'hidOpen': hidOpen});

  /// [Android 专用] 蓝牙 HID 配对/取消（type: 1=配对, 2=取消）；iOS no-op。
  Future<bool> createOrRemoveBond(int type, String mac) async =>
      (await callAsync('createOrRemoveBond', {
            'type': type,
            'mac': mac,
          }))['result']
          as bool? ??
      false;

  // ---- 佩戴方向 ----

  Future<bool> getRingWearDir() async =>
      (await callAsync('getRingWearDir'))['isRight'] as bool;
  Future<void> setRingWearHand(bool isRight) =>
      callAsync('setRingWearHand', {'isRight': isRight});

  // ---- 振动 ----

  Future<VibrationConfig> getVibrationCount() async =>
      VibrationConfig.fromMap(await callAsync('getVibrationCount'));
  Future<void> setVibrationCount(VibrationConfig c) =>
      callAsync('setVibrationCount', c.toMap());

  Future<int> getAlarmVibrationDuration() async =>
      (await callAsync('getAlarmVibrationDuration'))['duration'] as int;
  Future<void> setAlarmVibrationDuration(int duration) =>
      callAsync('setAlarmVibrationDuration', {'duration': duration});

  // ==================== 数据同步 ====================

  Future<void> syncAllHealthData() => callAsync('syncAllHealthData');

  Future<void> removeHealthDataCallback() =>
      callAsync('removeHealthDataCallback');

  /// 跨平台同步完成标记，当前仅发出 100；终态以 [onSyncFinish] /
  /// [onSyncError] 为准，不应作为连续百分比进度使用。
  Stream<double> get onSyncProgress => onEvent(
    RwfitEvents.syncProgress,
  ).map((m) => (m['progress'] as num).toDouble());

  Stream<SyncResult> get onSyncResult =>
      onEvent(RwfitEvents.syncResult).map(SyncResult.fromMap);

  Stream<void> get onSyncFinish => onEvent(RwfitEvents.syncFinish).map((_) {});

  Stream<Map<String, dynamic>> get onSyncError =>
      onEvent(RwfitEvents.syncError);

  // ==================== OTA ====================

  Future<void> ringOta(String path) => callAsync('ringOta', {'path': path});

  Stream<double> get onOtaProgress => onEvent(
    RwfitEvents.otaProgress,
  ).map((m) => (m['progress'] as num).toDouble());

  Stream<OtaResult> get onOtaFinish =>
      onEvent(RwfitEvents.otaFinish).map(OtaResult.fromMap);

  // ==================== 解绑 ====================

  Future<void> unbind() => callAsync('unbind');

  // ==================== 消息推送 / 通知开关 ====================

  /// [Android 专用] APP 主动推消息到设备；iOS no-op。
  Future<void> pushMessage(Map<String, dynamic> msg) =>
      callAsync('pushMessage', msg);

  /// [iOS 专用] 设置 ANCS 转发开关；Android no-op。
  Future<void> setNotificationSwitch(Map<String, dynamic> switches) =>
      callAsync('setNotificationSwitch', switches);

  /// [iOS 专用] 获取 ANCS 转发开关；Android 返回 {}。
  Future<Map<String, dynamic>> getNotificationSwitch() async {
    final switches = (await callAsync('getNotificationSwitch'))['switches'];
    return switches is Map ? switches.cast<String, dynamic>() : const {};
  }

  // ==================== 录音 ====================

  /// 开始或停止设备录音。调用前应检查功能表的 `isSupportRecording`
  /// （[FunctionMenu.isSupportRecording]）。返回操作后的状态（0x01 录音中 / 0x00 空闲）。
  Future<int> recordControl(bool start) async =>
      (await callAsync('recordControl', {'start': start}))['result'] as int;

  /// 查询录音状态与录音区容量。连接后建议先查询一次。
  Future<RecordStatus> getRecordStatus() async =>
      RecordStatus.fromMap(await callAsync('getRecordStatus'));

  /// 设备侧操作导致录音状态变化时主动推送；主动查询仍使用 [getRecordStatus]。
  /// 两端均支持（iOS 经 ProtocolPush 推送，字段已归一化）。
  Stream<RecordStatus> get onRecordStatus =>
      onEvent(RwfitEvents.recordStatus).map(RecordStatus.fromMap);

  /// 获取设备上全部录音文件的元信息。
  Future<List<RecordFileItem>> getRecordFileList() async {
    final data =
        (await callAsync('getRecordFileList'))['data'] as List? ?? const [];
    return data.map((e) => RecordFileItem.fromMap(e as Map)).toList();
  }

  /// 桥接层已保存到 App 专属 Recording 目录中的本地录音文件。
  Future<List<LocalRecordFile>> getLocalRecordFileList() async {
    final data =
        (await callAsync('getLocalRecordFileList'))['data'] as List? ??
        const [];
    return data.map((e) => LocalRecordFile.fromMap(e as Map)).toList();
  }

  /// 下载录音文件；完成后由桥接层转换并保存为 Ogg Opus，返回文件绝对路径。
  /// 不支持断点续传，失败整文件重下。
  Future<String> transferRecordFile(int fileId) async =>
      (await callAsync('transferRecordFile', {'fileId': fileId}))['filePath']
          as String;

  /// 下载进度（0.0~1.0）及失败事件。失败时 [RecordFileTransfer.errorCode] 非空。
  Stream<RecordFileTransfer> get onRecordTransfer =>
      onEvent(RwfitEvents.recordTransfer).map(RecordFileTransfer.fromMap);

  /// 删除设备上的单个录音文件。返回状态码（0x00 成功）。
  Future<int> deleteRecordFile(int fileId) async =>
      (await callAsync('deleteRecordFile', {'fileId': fileId}))['result']
          as int;

  /// 格式化会清空设备端全部录音（不可恢复），UI 中先二次确认。
  Future<int> formatRecordStorage() async =>
      (await callAsync('formatRecordStorage'))['result'] as int;

  /// Android 原样返回文件路径，不进行转换。
  /// iOS 不支持转换，非空路径调用抛出 code=-2 的 [RwfitException]。
  /// 播放录音请使用支持 Ogg Opus 的播放器。
  Future<String> convertOggToWav(String path) async =>
      (await callAsync('convertOggToWav', {'path': path}))['path'] as String;
}
