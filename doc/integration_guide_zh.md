# RWFIT 戒指 Flutter 插件 —— 集成文档

---

## 1. 简介

### 1.1 适用平台与语言

- Dart SDK `^3.12.0`、Flutter `>=3.3.0`
- Android minSdk **24**（Android 7.0 及以上）、compileSdk 35
- iOS **15.0+**，蓝牙功能需使用真机测试

### 1.2 相关术语

- **App**：手机/平板上运行的 Flutter 应用
- **设备**：RWFIT 智能戒指
- **上传**：设备向 App 发送数据
- **下发**：App 向设备发送数据
- **全量下发**：修改单个项目时也要提交完整列表，例如闹钟列表

### 1.3 注意事项

1. 使用此插件最好结合示例工程 `example/`；参考例子只需关注扫描页与设备页两个页面代码即可。
2. 使用 `await` 等待请求结果，用 `try/catch` 处理异常。页面销毁时调用订阅的 `cancel()`，避免重复接收事件。
3. **iOS 支持模拟器构建和运行**，但模拟器无法扫描或连接真实蓝牙设备；蓝牙功能请使用真机测试。

---

## 2. 快速开始（Quick Start）

### 第1步：引入插件

> [!NOTE]
> 插件 `0.1.0` 内置 Android `RW_SDK_V2_20261212` 和 iOS `RW_SDK_V2_261212`。

运行示例工程：

```bash
git clone https://github.com/RWFitSDK/RW_flutter_plugin.git
cd RW_flutter_plugin/example
flutter pub get
flutter run   # iOS 模拟器可运行；蓝牙功能需真机
```

集成进你自己的 App：在 App 的 `pubspec.yaml` 声明 git 依赖（用 `ref` 锁定版本 tag），无需拷贝任何文件、无需单独获取 RW SDK：

```yaml
# <your_app>/pubspec.yaml
dependencies:
  rwfit_ble:
    git:
      url: https://github.com/RWFitSDK/RW_flutter_plugin.git
      ref: v0.1.0   # 锁定版本，升级时改这里
  # 下方权限申请示例使用；也可替换为 App 现有的权限管理方案
  permission_handler: ^12.0.2
```

```bash
flutter pub get          # 升级版本改 ref 后：flutter pub upgrade rwfit_ble
```

> 首次构建 iOS 应用时无需手动运行 `pod install`。

### 第2步：平台配置

**Android**

`android/app/build.gradle.kts`：`minSdk = 24`

> **必需**：在 App 中注册下方本地 Maven 仓库。若构建提示 `Could not find com.rwfit:blesdk-rwfit:2.261212`，请检查仓库配置。

在你的 App 根目录 `android/build.gradle.kts` 的 `allprojects.repositories` 中加一行（Kotlin DSL）：

```kotlin
allprojects {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("${project(":rwfit_ble").projectDir}/repo") }
    }
}
```

Groovy DSL（`android/build.gradle`）等价写法：

```groovy
allprojects {
    repositories {
        google()
        mavenCentral()
        maven { url "${project(':rwfit_ble').projectDir}/repo" }
    }
}
```

> 若 App 用了 `settings.gradle(.kts)` 的 `dependencyResolutionManagement { repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS }`，则需把上面的 `maven { ... }` 改加到 settings 的 `dependencyResolutionManagement.repositories` 里（同样用 `project(":rwfit_ble").projectDir`）。

`AndroidManifest.xml`：

```xml
<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30"/>
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30"/>
<uses-permission android:name="android.permission.BLUETOOTH_SCAN" android:usesPermissionFlags="neverForLocation"/>
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT"/>
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"/>
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION"/>
```

Android 12+ 需**运行时动态申请** `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT`。

**iOS**

可在模拟器上调试界面。扫描和连接设备请使用真机。

`Info.plist`：

```xml
<key>NSBluetoothAlwaysUsageDescription</key>
<string>需要蓝牙以连接 RWFIT 智能戒指</string>
<key>NSBluetoothPeripheralUsageDescription</key>
<string>需要蓝牙以连接 RWFIT 智能戒指</string>
```

### 第3步：初始化 SDK 与权限

```dart
import 'dart:io';

import 'package:flutter/foundation.dart' show debugPrint;
import 'package:rwfit_ble/rwfit_ble.dart';
import 'package:permission_handler/permission_handler.dart';

if (Platform.isAndroid) {
  // Android 12+ 需要蓝牙运行时权限；旧版本扫描还需要定位权限。
  await [
    Permission.bluetoothScan,
    Permission.bluetoothConnect,
    Permission.locationWhenInUse,
  ].request();
}
// 初始化 SDK（全应用一次）
await RwfitBle.instance.init();
```

> 无需额外配置混淆规则。

---

## 3. 接口说明（API Reference）

> 调用设备指令时用 `await` 等待结果，失败时捕获 `RwfitException`。普通读写指令返回时已收到设备响应。扫描、连接、查找设备、关机、恢复出厂设置、健康同步及 OTA 等操作返回时仅表示任务已发起，请监听相应事件确认最终状态。
> 使用 `listen()` 订阅事件，页面销毁时调用订阅的 `cancel()`。

下文示例中，`ring` 为 `RwfitBle.instance`，`menu` 为当前设备的 `onFunctionMenu` 事件。每条读写指令请等待返回后再发送下一条。参数和错误处理见 §4.1。

### 3.1 设备搜索、连接、绑定与重连

#### 3.1.1 搜索蓝牙

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `startScan()` | 无 | `Future<void>` | 开始扫描支持的设备；10 秒后自动结束 |
| `onScanResult` | — | `Stream<BleDevice>` | 扫描到设备时触发 |
| `onScanFinish` | — | `Stream<void>` | 自动结束或调用 `stopScan()` 时触发 |

**`BleDevice` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `name` | `String` | 设备名称 |
| `mac` | `String` | MAC 地址 |
| `rssi` | `int` | 信号强度 |
| `deviceForm` | `int` | 产品形态，0/1 戒指、2/3 手链、4/5 手环（每组依次为无屏/有屏），6 手表，-1 未提供或不支持 |
| `deviceBodyColor` | `int` | 0 未设置、1 黑、2 粉、3 红、4 银、5 金，-1 未提供或不支持 |
| `deviceSize` | `int` | 尺寸号，0 未设置，-1 未提供或不支持 |
| `uuid` | `String?` | **仅 iOS**，设备主标识；连接时必须回传 |

```dart
ring.onScanResult.listen((d) => print('${d.name} ${d.mac}'));
await ring.startScan();
```

#### 3.1.2 停止搜索

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `stopScan()` | 无 | `Future<void>` | 停止扫描 |

#### 3.1.3 连接设备与状态监听

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `connect(BleDevice device)` | 扫描得到的完整 `BleDevice` | `Future<void>` | 发起连接 |
| `isConnected()` | 无 | `Future<bool>` | 当前是否已连接 |
| `onConnectState` | — | `Stream<ConnectStateEvent>` | 连接状态变化 |
| `onFunctionMenu` | — | `Stream<FunctionMenu>` | 设备功能表与就绪事件 |

**`ConnectStateEvent` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `state` | `ConnectState` 枚举 | `connecting` / `connected` / `disconnected` / `failed` |
| `name` | `String?` | 设备名 |
| `mac` | `String?` | MAC |
| `uuid` | `String?` | 仅 iOS |
| `reason` | `String?` | 仅 `failed` 时有；Android 返回错误名称，iOS 返回 `"unknown"` |

> [!TIP]
> 连接后，业务操作应在 `onFunctionMenu`（设备就绪）之后才进行；`connected` 早于就绪。

#### 3.1.4 断开连接设备

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `disconnect()` | 无 | `Future<void>` | 断开连接 |

#### 3.1.5 本地绑定、自动重连与解绑

> [!IMPORTANT]
> 连接就绪后保存设备的 `{name, mac, uuid}`，下次启动时读取并重连。iOS 重连前先调用 `iosSetBindedStatus(true)`。示例见 §4.3 和 `example/lib/device_store.dart`。

| 方法 | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `reconnect([BleDevice? device])` | Android 传入含 `mac` 的设备，iOS 可省略参数 | `Future<void>` | 重连已绑定设备 |
| `iosSetBindedStatus(bool isBinded)` | `isBinded`：绑定状态 | `Future<void>` | 仅 iOS |
| `unbind()` | 无 | `Future<void>` | 解除绑定并断开连接，设备离线时也可调用 |

#### 3.1.6 设备功能配置表

> [!IMPORTANT]
> 不同设备型号支持的功能可能不同。通过 `onFunctionMenu` 获取能力表 `FunctionMenu`，App 据此做按钮灰显或隐藏。

**`FunctionMenu` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `name` | `String` | 设备名 |
| `mac` | `String` | MAC |
| `uuid` | `String?` | 可选设备标识 |
| `raw` | `Map<String, dynamic>` | supportMenu 能力表 |
| `supportsWorkout` | `bool` | 是否支持多运动（便捷字段） |

**功能属性：**

收到 `onFunctionMenu` 后，通过 `menu.isSupportCountControl` 等属性检查设备是否支持对应功能。也可按字段名读取 `menu.raw` 或 `(await ring.getFunctionList())['supportMenu']`。

| 属性 | 类型 | 说明 |
|---|---|---|
| `isPushMsgEnableSwitch` | `bool` | 是否启用消息控制开关 |
| `pushMsgSwitchValue` | `int` | 消息类型支持能力低 32 位（bit0-bit31） |
| `pushMsgSwitchValue2` | `int` | 消息类型支持能力高 32 位（bit32-bit63），旧设备默认为 0 |
| `activityDataInterval` | `int` | 当天计步明细间隔，单位分钟；未配置时返回 60 |
| `isAlarm` | `bool` | 是否支持闹钟 |
| `isBrightScreenSleepTime` | `bool` | 是否支持屏幕睡眠时间设置 |
| `isBrightScreenTime` | `bool` | 是否支持亮屏时长设置 |
| `isSupportWorkout` | `bool` | 是否支持多运动 |
| `isRememberSwitch` | `bool` | 是否支持 Muslim 赞念/计数开关 |
| `isSupportHrReminder` | `bool` | 是否支持 HR 报警提示 |
| `isSupportBoReminder` | `bool` | 是否支持 SpO2 报警提示 |
| `isSupportMotoVibrationLevel` | `bool` | 是否支持马达震动等级 |
| `isSupportAlarmVibrationDuration` | `bool` | 是否支持闹钟震动次数设置 |
| `isSupportVibrationInterval` | `bool` | 是否支持震动间隔时长设置 |
| `isSupportVibrationControl` | `bool` | 是否支持自定义震动控制 |
| `isStep` | `bool` | 是否支持计步 |
| `isHr` | `bool` | 是否支持心率 |
| `isBloodPress` | `bool` | 是否支持血压 |
| `isSleep` | `bool` | 是否支持睡眠 |
| `isBloodOxy` | `bool` | 是否支持血氧 |
| `isHrv` | `bool` | 是否支持心率变异性 |
| `isPressure` | `bool` | 是否支持压力 |
| `isBloodSugar` | `bool` | 是否支持血糖 |
| `isMuslimCountData` | `bool` | 是否支持 Muslim 赞念/计数数据 |
| `isBodyTemp` | `bool` | 是否支持体温 |
| `isSupportMuslimTimeDisplayMode` | `bool` | 是否支持 Muslim 时间显示模式 |
| `isSupportSensorRawPPG` | `bool` | 是否支持获取 PPG 原始数据 |
| `isSupportPPGMonitoring` | `bool` | 是否支持 PPG 定时监测 |
| `isSupportTemperatureMonitoring` | `bool` | 是否支持温度定时监测 |
| `isSupportCountReminder` | `bool` | 是否支持计数提醒间隔设置 |
| `isSupportSensorRawACC` | `bool` | 是否支持获取 ACC 原始数据 |
| `isSupportSensorRawPPGRed` | `bool` | 是否支持获取 PPG Red 原始数据 |
| `isSupportSensorRawIR` | `bool` | 是否支持获取 IR 红外原始数据 |
| `isSupportSensorRawSleep` | `bool` | 是否支持睡眠实时数据 |
| `isSupportFallDetect` | `bool` | 是否支持跌落提醒 |
| `isSupportRecording` | `bool` | 是否支持录音 |
| `isSupportSedentary` | `bool` | 是否支持久坐提醒设置 |
| `isDrink` | `bool` | 是否支持喝水提醒设置 |
| `isFindDevice` | `bool` | 是否支持查找设备 |
| `isTakePhoto` | `bool` | 是否支持遥控拍照 |
| `isLedLight` | `bool` | 是否支持 LED 亮度设置 |
| `isWearDirection` | `bool` | 是否支持佩戴方向设置 |
| `isVideoHid` | `bool` | 是否支持视频 HID |
| `isVideoHidBook` | `bool` | 是否支持 Book HID 模式 |
| `isVideoHidMusic` | `bool` | 是否支持 Music HID 模式 |
| `isRaiseBrightScreen` | `bool` | 是否支持抬腕亮屏 |
| `isPowerOff` | `bool` | 是否支持关机 |
| `isFactoryReset` | `bool` | 是否支持恢复出厂设置 |
| `isPushMessage` | `bool` | 是否支持消息推送 |
| `isSupportCustomNumberDisplay` | `bool` | 是否支持自定义数字显示 |
| `isSupportCountControl` | `bool` | 是否支持计数识别 |
| `isSupportPpgSampleRate` | `bool` | 是否支持PPG 采样率 |
| `isSupportCustomerModel` | `bool` | 是否支持客户型号 |
| `isSupportDeviceSize` | `bool` | 是否支持设备尺寸 |
| `isSupportDeviceBodyColor` | `bool` | 是否支持设备颜色 |
| `isSupportVibrationSwitch` | `bool` | 是否支持震动总开关 |
| `isSupportVibrationDuration` | `bool` | 是否支持单次震动时长 |
| `isSupportCustomTextDisplay` | `bool` | 是否支持自定义字符显示 |
| `isSupportCompositeMeasurement` | `bool` | 是否支持实时综合检测 |

**获取方式：**

| 方式 | 返回 | 说明 |
|---|---|---|
| `onFunctionMenu` | `Stream<FunctionMenu>` | 推送设备功能表 |
| `getFunctionList()` | `Future<Map<String, dynamic>>` | 主动获取当前功能表，属性位于返回值的 `supportMenu` 中 |

> [!NOTE]
> 建议优先订阅 `onFunctionMenu`。尚未收到设备功能表时，`getFunctionList()` 的 `supportMenu` 可能为空。

### 3.2 设备功能操作

#### 3.2.1 基础功能指令接口

##### 3.2.1.0 获取 SDK 版本

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getSdkVersion()` | 无 | `Future<String>` | 获取 SDK 版本 |
| `getPluginVersion()` | 无 | `Future<String>` | 获取插件和 SDK 版本，格式为 `pluginVer_sdkVer` |

##### 3.2.1.1 获取蓝牙 MAC 地址

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getMacAddress()` | 无 | `Future<String>` MAC 地址，如 `FF:FF:FF:FF:FF:FF` | Android / iOS 均支持，收到 `onFunctionMenu` 后调用 |

> iOS 系统配对后，扫描结果可能不包含 MAC 地址，可在设备就绪后调用本方法获取。需要本地保存时，由 App 自行保存返回值。

```dart
final mac = await ring.getMacAddress();
debugPrint('MAC: $mac');
```

获取失败时抛出 `RwfitException`，可通过 `code` 和 `message` 查看错误信息。

##### 3.2.1.2 设置用户信息

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `setUserInfo(UserInfo info)` | `UserInfo` 对象 | `Future<void>` | 设置用户体征 |

**`UserInfo` 字段（构造参数）：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `gender` | `int` | 0=女, 1=男 |
| `age` | `int` | 年龄 |
| `height` | `double` | 身高(cm) |
| `weight` | `double` | 体重(kg) |

##### 3.2.1.3 获取设备信息

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getFirmwareVersion()` | 无 | `Future<FirmwareInfo>` | 固件版本信息 |

**`FirmwareInfo` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `deviceClazz` | `String` | 设备型号 |
| `deviceNo` | `String` | 固件版本号 |
| `uiVersion` | `String` | UI 版本 |
| `customerModel` | `String` | 客户型号 |
| `deviceForm` | `int` | 产品形态，0/1 戒指、2/3 手链、4/5 手环（每组依次为无屏/有屏），6 手表，-1 未提供或不支持 |
| `deviceBodyColor` | `int` | 0 未设置、1 黑、2 粉、3 红、4 银、5 金，-1 未提供或不支持 |
| `deviceSize` | `int` | 尺寸号，0 未设置，-1 未提供或不支持 |

> [!CAUTION]
> `deviceClazz` 是 OTA 固件匹配的关键字段。升级前必须确认设备返回的 `deviceClazz` 与设备厂家提供的升级文件适用型号完全一致。

##### 3.2.1.4 获取电量

| 方法 / Stream | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getPower()` | 无 | `Future<int>` | 主动查询，电量百分比 0–100 |
| `onBatteryChanged` | — | `Stream<BatteryInfo>` | 电量变化主动推送，两端均支持 |

**`BatteryInfo` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `power` | `int` | 电量百分比 0–100 |
| `charging` | `bool` | 是否正在充电；充电状态依赖设备固件，旧固件未返回时恒为 `false` |

##### 3.2.1.5 获取与设置视频控制开关

> [!IMPORTANT]
> Android 视频控制依赖系统蓝牙 HID 配对，仅连接 BLE 或调用
> `setVideoHid()` 不会完成该配对。未配对时调用
> `createOrRemoveBond(1, mac)` 发起配对；传入 `type=2` 可解除配对。

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getVideoHid()` | 无 | `Future<int>` hidOpen 值 | 获取 HID 模式 |
| `setVideoHid(int hidOpen)` | `hidOpen`：0=关闭, 1=视频, 2=Book, 3=Music | `Future<void>` | 设置 HID 模式 |
| `createOrRemoveBond(int type, String mac)` | `type`：1=配对，2=取消<br>`mac`：设备 MAC | `Future<bool>` 是否成功发起操作 | 仅限 Android，用于视频 HID 系统配对 |

##### 3.2.1.6 获取与设置LED亮屏强度

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getRingLedLevel()` | 无 | `Future<LedLevel>` | 获取 LED 亮度 |
| `setRingLedLevel(LedLevel c)` | 配置 | `Future<void>` | 设置 LED 亮度 |

**`LedLevel` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `isOpen` | `bool` | 是否开启 LED |
| `lcdLevel` | `int` | 亮度等级：1=微光, 2=柔光, 3=强光 |

##### 3.2.1.7 获取与设置佩戴位置

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getRingWearDir()` | 无 | `Future<bool>` true=右手, false=左手 | |
| `setRingWearHand(bool isRight)` | `isRight`：true=右手佩戴 | `Future<void>` | |

##### 3.2.1.8 启动与关闭拍照

> 功能配置表属性：`isTakePhoto`，通过 `menu.raw['isTakePhoto'] == true` 判断是否支持。
>
> 请在 App 的相机页面申请相机权限、接收拍照事件并保存照片。仅打开系统相机无法使用遥控拍照。

| 方法 | 参数 | 返回 |
|------|------|------|
| `controlPhoto(int state)` | 1=进入拍照模式，0=退出 | `Future<void>` |

使用步骤：

1. 设备就绪后，进入 App 相机页面并初始化相机，先订阅拍照事件，再开启拍照模式。
2. 收到 `TouchAction.cameraTakePicture` 时，调用 App 相机拍照并保存。
3. 退出相机页面时，关闭拍照模式并取消订阅。

进入相机页面：

```dart
final photoSub = ring.onTouchEvent.listen((event) {
  if (event.action == TouchAction.cameraTakePicture) {
    // 调用 App 相机拍照并保存照片
  }
});
await ring.controlPhoto(1);
```

退出相机页面：

```dart
try {
  await ring.controlPhoto(0);
} finally {
  await photoSub.cancel();
}
```

##### 3.2.1.9 查找设备

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `findDevice()` | 无 | `Future<void>` | 发出查找设备指令后返回；设备灯或屏幕表现取决于设备 |

##### 3.2.1.10 关机,恢复出厂设置

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `powerOff()` | 无 | `Future<void>` | 发出关机指令后返回 |
| `factoryReset()` | 无 | `Future<void>` | 发出恢复出厂指令后返回 |

##### 3.2.1.11 闹钟

###### 3.2.1.11.1 获取已设置闹钟

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getAlarm()` | 无 | `Future<List<Alarm>>` | 获取当前所有闹钟 |

###### 3.2.1.11.2 设置闹钟

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `setAlarm(List<Alarm> alarms)` | 完整闹钟列表 | `Future<void>` | **全量下发**所有闹钟 |

> 修改任一闹钟时，先用 `getAlarm()` 读取全部闹钟，再用 `copyWith()` 修改目标项，最后用 `setAlarm()` 提交完整列表。

**`Alarm` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `alarmId` | `int` | 闹钟 ID |
| `startHour` | `int` | 时(0–23) |
| `startMin` | `int` | 分(0–59) |
| `isOpen` | `bool` | 是否启用 |
| `repeats` | `List<int>` | 长度 7，按**周日到周六**排列，1=开、0=关 |

可通过 `copyWith(...)` 复制当前闹钟并修改指定字段，未指定的字段保持不变。

###### 3.2.1.11.3 删除所有闹钟

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `deleteAllAlarm()` | 无 | `Future<void>` | 删除全部闹钟 |

##### 3.2.1.12 震动次数设置与获取

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getVibrationCount()` | 无 | `Future<VibrationConfig>` | 获取振动配置 |
| `setVibrationCount(VibrationConfig c)` | 配置 | `Future<void>` | 设置振动配置 |

**`VibrationConfig` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `count` | `int` | 振动次数：0–6；0 表示不振动 |
| `level` | `int` | 振动强度：0=关闭，1=低，2=中，3=高 |

##### 3.2.1.13 屏幕睡眠模式设置与获取

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getBrightScreenSleepTime()` | 无 | `Future<ScheduleToggle>` | 获取睡眠模式亮屏配置 |
| `setBrightScreenSleepTime(ScheduleToggle c)` | 配置 | `Future<void>` | 设置睡眠模式亮屏 |

**`ScheduleToggle` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `isOpen` | `bool` | 是否开启 |
| `startHour` | `int` | 开始时-小时 |
| `startMin` | `int` | 开始时-分钟 |
| `endHour` | `int` | 结束时-小时 |
| `endMin` | `int` | 结束时-分钟 |

##### 3.2.1.14 消息与来电

###### 3.2.1.14.1 消息推送

| 方法 | 参数 | 返回 | 平台 | 说明 |
|------|------|------|------|------|
| `pushMessage(Map<String, dynamic> msg)` | 见下表 | `Future<void>` | **Android** | APP 主动推消息到设备显示 |
| `setNotificationSwitch(Map<String, dynamic> switches)` | 见下表 | `Future<void>` | **iOS** | 设置 ANCS 通知转发开关 |
| `getNotificationSwitch()` | 无 | `Future<Map<String, dynamic>>` | **iOS** | 获取通知开关状态；Android 返回 `{}` |

**`pushMessage` 参数 Map：**

| key | 类型 | 必填 | 说明 |
|-----|------|------|------|
| `appId` | `String` | ✓ | App 标识 |
| `title` | `String` | ✓ | 消息标题 |
| `content` | `String` | ✓ | 消息内容 |
| `msgType` | `int` | 选填 | 消息类型 |
| `timeMill` | `int` | 选填 | 时间戳(毫秒) |

**`setNotificationSwitch` 参数 Map（key 为开关名，value 为 bool）：**

| key | 说明 | key | 说明 |
|-----|------|-----|------|
| `isCall` | 来电 | `isSMS` | 短信 |
| `isQQ` | QQ | `isWechat` | 微信 |
| `isWhatsapp` | WhatsApp | `isTwitter` | Twitter |
| `isLinkedin` | LinkedIn | `isInstagram` | Instagram |
| `isFacebook` | Facebook | `isLine` | Line |
| `isEmail` | 邮件 | `isSkype` | Skype |
| `isKakaotalk` | KakaoTalk | `isYoutube` | YouTube |
| `isGmail` | Gmail | `isJLSinaWeiBo` | 微博 |
| `isJLBand` | Band | `isJLTelegram` | Telegram |
| `isJLBetween` | Between | `isJLNavercafe` | Naver Cafe |
| `isJLNetflix` | Netflix | `isMax` | MAX |
| `isVkim` | VK Messenger | `isRuMail` | Mail.ru |
| `isYandexMail` | Yandex Mail | `isYandexTaxi` | Yandex Go |
| `isVkontakte` | VK | `isWildberries` | Wildberries |
| `isOzon` | Ozon | `isMakc` | МАКС |
| `isYandexMarket` | Yandex Market | `isGosuslugi` | Gosuslugi |
| `isYandexFood` | Yandex Food | `isOther` | 其他 |

###### 3.2.1.14.2 来电控制

| 方法 / Stream | 参数 | 返回 | 平台 | 说明 |
|--------------|------|------|------|------|
| `controlPhone(CallControlAction action)` | `answer` 或 `reject` | `Future<void>` | **Android** | 向设备发送接听/拒接状态 |
| `onCallControl` | — | `Stream<CallControlEvent>` | **Android** | 设备主动发来的接听/拒接动作 |

**`CallControlEvent` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `action` | `CallControlAction?` | `answer`=接听，`reject`=拒接；未知值为 null |
| `rawValue` | `int` | 1 接听，2 拒接 |

> 仅在 Android 上调用 `controlPhone` 和订阅 `onCallControl`。

###### 3.2.1.14.3 音乐控制

Android 连接设备后，调用 `setVideoHid(3)` 设置 Music 模式。设置成功后，
上下晃动戒指即可控制上一曲或下一曲，无需额外监听事件。

iOS 音乐控制由系统处理。

##### 3.2.1.15 获取与设置赞念是否打开

仅在功能属性 `isRememberSwitch == true` 时使用。此功能仅用于打开或关闭设备上的赞念功能。

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getMuslimCountEnabled()` | 无 | `Future<bool>` | 获取设备赞念功能开关 |
| `setMuslimCountEnabled(bool enabled)` | 是否开启 | `Future<void>` | 设置设备赞念功能开关 |

##### 3.2.1.16 获取与设置心率/血氧报警配置

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `getHeartRateAlert()` | 无 | `Future<HeartRateAlertConfig>` | 获取心率报警配置 |
| `setHeartRateAlert(HeartRateAlertConfig config)` | 心率配置 | `Future<void>` | 设置心率过高/过低报警 |
| `getBloodOxygenAlert()` | 无 | `Future<BloodOxygenAlertConfig>` | 获取血氧报警配置 |
| `setBloodOxygenAlert(BloodOxygenAlertConfig config)` | 血氧配置 | `Future<void>` | 设置血氧过低报警 |
| `onHealthAlert` | — | `Stream<HealthAlertEvent>` | 设备主动上报的健康报警 |

**`HeartRateAlertConfig` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `isOpen` | `bool` | 是否开启 |
| `highThreshold` | `int` | 心率高于该值时报警，范围 0–254 bpm |
| `lowThreshold` | `int?` | 心率低于该值时报警，范围 0–254 bpm；null 表示设备不支持低心率报警 |

**`BloodOxygenAlertConfig` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `isOpen` | `bool` | 是否开启 |
| `lowThreshold` | `int` | 血氧低于该值时报警，范围 0–254 |

**`HealthAlertEvent` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `type` | `HealthAlertType` | `highHeartRate`、`lowBloodOxygen`、`lowHeartRate` 或 `unknown` |
| `rawType` | `int` | 原始报警类型值 |
| `value` | `int` | 触发报警的实际测量值 |

##### 3.2.1.17 获取与设置亮屏时长

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getBrightScreenTime()` | 无 | `Future<int>` 亮屏时长(秒) | |
| `setBrightScreenTime(int timeSecond)` | `timeSecond`：亮屏时长(秒) | `Future<void>` | |

##### 3.2.1.18 获取与设置抬腕亮屏时长

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getRaiseBrightScreen()` | 无 | `Future<ScheduleToggle>` | 获取抬腕亮屏配置 |
| `setRaiseBrightScreen(ScheduleToggle c)` | 配置 | `Future<void>` | 设置抬腕亮屏 |

> `ScheduleToggle` 字段见 3.2.1.13。

##### 3.2.1.19 设置时间格式12/24小时制

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `setTimeFormat(int format)` | `format`：0=24小时制, 1=12小时制 | `Future<void>` | 仅对带时间显示的设备有效 |

##### 3.2.1.20 闹钟振动次数设置与获取

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getAlarmVibrationDuration()` | 无 | `Future<int>` 振动次数 0–6 | 获取闹钟振动次数 |
| `setAlarmVibrationDuration(int duration)` | `duration`：振动次数，0–6 | `Future<void>` | 0 表示不振动 |



##### 3.2.1.21 触摸事件通知

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `onTouchEvent` | — | `Stream<TouchEvent>` | 触摸、跌落、拍照及音乐控制事件 |

**`TouchEvent` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `action` | `TouchAction` 枚举 | 动作类型 |
| `rawAction` | `String` | 原始动作字符串 |
| `keyType` | `int` | 1=触摸按键，2=跌落；拍照/音乐事件为 0 |
| `touchType` | `int` | 1=单击，2=双击，3=三击，4=长按，5=甩动；拍照/音乐事件为 0 |

**`TouchAction` 枚举值：** `singleTap`, `doubleTap`, `tripleTap`, `longPress`, `swing`, `fallDetected`, `cameraTakePicture`, `musicPlay`, `musicPause`, `musicPrev`, `musicNext`, `musicVolumeUp`, `musicVolumeDown`, `unknown`

> 先开启 [3.2.1.24 跌落提醒设置](#32124-跌落提醒设置)，再监听 `onTouchEvent`。当 `keyType == 2` 且 `action == TouchAction.fallDetected` 时，表示设备检测到跌落。

> Android 和 iOS 均支持拍照事件。音乐控制事件仅限 Android。

##### 3.2.1.22 震动间隔时长设置与获取

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getVibrationInterval()` | 无 | `Future<int>` | 获取每次震动之间的间隔，单位 ms |
| `setVibrationInterval(int intervalMs)` | `intervalMs`：100–1000 | `Future<void>` | 设置震动间隔；设备默认通常为 500 ms |

##### 3.2.1.23 心率校正

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `startHeartRateCalibration()` | 无 | `Future<void>` | 启动心率校正 |
| `onHeartRateCalibration` | — | `Stream<HeartRateCalibrationResult>` | 校正过程及最终结果 |

**`HeartRateCalibrationResult` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `testMode` | `int` | 校正类型标识 |
| `result` | `int` | 0=校正中，非 0=校正完成结果 |
| `isCalibrating` | `bool` | `result == 0` |
| `isCompleted` | `bool` | `result != 0` |

##### 3.2.1.24 跌落提醒设置

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getFallDetect()` | 无 | `Future<bool>` | 获取跌落提醒开关 |
| `setFallDetect(bool enabled)` | 是否开启 | `Future<void>` | 设置跌落提醒开关 |

开启后，设备检测到跌落会通过 `onTouchEvent` 上报，`action == TouchAction.fallDetected`。

##### 3.2.1.25 计数提醒间隔设置

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getCountReminderInterval()` | 无 | `Future<int>` | 获取提醒间隔，单位分钟 |
| `setCountReminderInterval(int intervalMinutes)` | 0、30、60、90 或 120 | `Future<void>` | 0=关闭，其余为提醒间隔 |

##### 3.2.1.29 久坐提醒设置与获取

> 先检查 `menu.isSupportSedentary`。在指定时段内，持续久坐超过提醒间隔时，设备会震动提醒。

方法说明：

`Future<ReminderConfig> getSedentaryReminder()`

`Future<void> setSedentaryReminder(ReminderConfig config)`

ReminderConfig 参数说明：

| 参数            | 类型 | 说明             | 值                                 |
| --------------- | ---- | ---------------- | ---------------------------------- |
| isOpen          | bool | 久坐提醒开关     | true: 开启; false: 关闭            |
| startHour/startMin | int | 提醒时段开始  | 0-23 / 0-59                        |
| endHour/endMin  | int  | 提醒时段结束     | 0-23 / 0-59                        |
| intervalMinutes | int  | 提醒间隔，单位分钟 | 时段内持续久坐触发提醒的时间     |

调用示例：

```dart
// 查询当前配置
final config = await ring.getSedentaryReminder();
debugPrint('久坐提醒 ${config.isOpen ? "开" : "关"} '
    '${config.startHour}:${config.startMin}-${config.endHour}:${config.endMin} '
    '间隔 ${config.intervalMinutes} 分钟');

// 设置：开启，09:00-18:00，间隔 60 分钟
await ring.setSedentaryReminder(ReminderConfig(
  isOpen: true,
  startHour: 9, startMin: 0,
  endHour: 18, endMin: 0,
  intervalMinutes: 60,
));
```

##### 3.2.1.30 喝水提醒设置与获取

> 先检查 `menu.isDrink`。在指定时段内，设备会按设定间隔震动提醒喝水。

方法说明：

`Future<ReminderConfig> getDrinkReminder()`

`Future<void> setDrinkReminder(ReminderConfig config)`

ReminderConfig 参数说明：与 3.2.1.29 相同（`isOpen` 为喝水提醒开关，`intervalMinutes` 为时段内喝水提醒的触发间隔）。

调用示例：

```dart
// 查询当前配置
final config = await ring.getDrinkReminder();
debugPrint(config.intervalMinutes.toString());

// 设置：开启，08:00-22:00，间隔 30 分钟
await ring.setDrinkReminder(ReminderConfig(
  isOpen: true,
  startHour: 8, startMin: 0,
  endHour: 22, endMin: 0,
  intervalMinutes: 30,
));
```

##### 3.2.1.31 自定义震动控制

收到 `onFunctionMenu` 后，先检查 `menu.isSupportVibrationControl`。每条指令返回后再发送下一条。

`Future<void> controlVibration({required int mode, required int strength, int groupCount = 0, int frequency = 0, int pause = 0})`

| 参数 | 取值 |
| --- | --- |
| `mode` | 1–15 表示单轮震动次数，255 表示持续或循环震动 |
| `strength` | 1 弱，2 中，3 强，0 停止并忽略循环参数 |
| `groupCount` | 每组 1–15 次 |
| `frequency` | 组内每秒 1–10 次 |
| `pause` | 组间停顿 1–255，单位为 100 毫秒 |

单轮及持续震动使用后三项的默认值 0。循环震动需将 `mode` 设为 255 并同时填写后三项。参数无效时抛出 `ArgumentError`，设备指令失败时抛出 `RwfitException`。

```dart
if (menu.isSupportVibrationControl) {
  await ring.controlVibration(mode: 3, strength: 2);
  // 上例为中强度震动 3 次。下方依次为持续、循环、停止，按需单独调用。
  // await ring.controlVibration(mode: 255, strength: 2);
  // await ring.controlVibration(
  //   mode: 255, strength: 2, groupCount: 3, frequency: 2, pause: 10,
  // );
  // await ring.controlVibration(mode: 255, strength: 0);
}
```

##### 3.2.1.32 自定义数字显示

功能配置表属性：`isSupportCustomNumberDisplay`。仅支持该能力的设备可使用。

`Future<void> showCustomNumber(int number)`

将 App 指定的数字显示到设备，3 秒后退出。再次调用会更新数字并重新计时 3 秒。请传入 0–9999 的整数。调用成功后无需等待 3 秒即可继续操作；失败抛出 `RwfitException`。

```dart
// 收到 onFunctionMenu 并确认支持后调用
if (menu.isSupportCustomNumberDisplay) {
  await ring.showCustomNumber(1234);
}
```

##### 3.2.1.33 计数识别开关与状态推送

调用前检查 `menu.isSupportCountControl`。开启或关闭识别会保留累计计数。`getCountControl()` 读取当前状态，`onCountControl` 只推送状态变化。实时计数值仍从 `onRealtimeData` 的 `HealthType.muslimCount` 获取。

- `Future<void> setCountControl(bool armed)`
- `Future<bool> getCountControl()`
- `Stream<bool> get onCountControl`

```dart
if (menu.isSupportCountControl) {
  final changes = ring.onCountControl.listen((armed) => debugPrint('armed=$armed'));
  try {
    await ring.setCountControl(true);
    debugPrint((await ring.getCountControl()).toString());
  } finally {
    await changes.cancel();
  }
}
```

##### 3.2.1.34 客户型号设置与查询

调用前检查 `menu.isSupportCustomerModel`。`model` 由 1–8 个英文字母或数字组成。可通过 `FirmwareInfo.customerModel` 读取。此设置只改变业务标识，OTA 固件匹配仍使用 `FirmwareInfo.deviceClazz`。

- `Future<void> setCustomerModel(String model)`
- `Future<String> getCustomerModel()`

```dart
if (menu.isSupportCustomerModel) {
  await ring.setCustomerModel('MODEL001');
  debugPrint((await ring.getCustomerModel()).toString());
}
```

##### 3.2.1.35 自定义字符显示与时长

调用前检查 `menu.isSupportCustomTextDisplay`。`text` 只能包含英文字母或数字，不能为空。超过 5 个字符时显示前 5 个。`durationSeconds` 取 1–255 秒。设备确认指令后即返回，再次调用会更新内容并重新计时。

- `Future<void> showCustomText(String text, int durationSeconds)`

```dart
if (menu.isSupportCustomTextDisplay) {
  await ring.showCustomText('A627', 5);
}
```

##### 3.2.1.36 设备外观颜色设置与查询

调用前检查 `menu.isSupportDeviceBodyColor`。`color` 可取 0 未设置、1 黑、2 粉、3 红、4 银、5 金。扫描结果和设备信息中的 `deviceBodyColor` 为 `-1` 时表示设备未提供该字段或不支持该功能。`-1` 不能用于设置。

- `Future<void> setDeviceBodyColor(int color)`
- `Future<int> getDeviceBodyColor()`

```dart
if (menu.isSupportDeviceBodyColor) {
  await ring.setDeviceBodyColor(4);
  debugPrint((await ring.getDeviceBodyColor()).toString());
}
```

##### 3.2.1.37 震动总开关设置与查询

调用前检查 `menu.isSupportVibrationSwitch`。`enabled` 为 `true` 时开启设备震动，为 `false` 时关闭。主动发送一次震动指令见 §3.2.1.31。

- `Future<void> setVibrationSwitch(bool enabled)`
- `Future<bool> getVibrationSwitch()`

```dart
if (menu.isSupportVibrationSwitch) {
  await ring.setVibrationSwitch(true);
  debugPrint((await ring.getVibrationSwitch()).toString());
}
```

##### 3.2.1.38 设备尺寸设置与查询

调用前检查 `menu.isSupportDeviceSize`。`size` 为 0–255 的整数，9 表示 9 号，0 表示未设置。扫描结果和设备信息中的 `deviceSize` 为 `-1` 时表示未提供或不支持，不能将该值传给设置接口。

- `Future<void> setDeviceSize(int size)`
- `Future<int> getDeviceSize()`

```dart
if (menu.isSupportDeviceSize) {
  await ring.setDeviceSize(9);
  debugPrint((await ring.getDeviceSize()).toString());
}
```

##### 3.2.1.39 单次震动时长设置与查询

调用前检查 `menu.isSupportVibrationDuration`。`durationMs` 为一次震动持续的毫秒数，范围 100–1000。震动之间的间隔见 §3.2.1.22，闹钟震动次数见 §3.2.1.20。

- `Future<void> setVibrationDuration(int durationMs)`
- `Future<int> getVibrationDuration()`

```dart
if (menu.isSupportVibrationDuration) {
  await ring.setVibrationDuration(300);
  debugPrint((await ring.getVibrationDuration()).toString());
}
```

#### 3.2.2 健康数据同步(实时单次与全天检测)

##### 3.2.2.0 实时单项检测

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `startRealtimeMeasure(RealtimeMetric m)` | `m`：测量项枚举 | `Future<void>` | 开启实时测量 |
| `stopRealtimeMeasure(RealtimeMetric m)` | `m`：测量项枚举 | `Future<void>` | 停止实时测量 |
| `onRealtimeData` | — | `Stream<RealtimeData>` | 实时数据回调 |
| `onRealtimeMeasureComplete` | — | `Stream<RealtimeMeasureResult>` | 两端均返回本次检测的 `isSuccess` 和 `errorCode` |

单项和综合检测中，`!result.isSuccess && result.errorCode == 9` 表示本次检测因未佩戴而失败。请提示用户佩戴后重试，勿根据检测结果判断当前佩戴状态。

> ⚠️ **互斥约束**：同一时间只能开启一种测量类型，切换前必须先 `stop` 当前类型。

`startRealtimeMeasure()` 返回成功仅表示设备已接受启动指令。请在启动前监听
`onRealtimeMeasureComplete`，收到回调后表示本次测量完成：

```dart
final completeSub = ring.onRealtimeMeasureComplete.listen((result) {
  if (!result.isSuccess) debugPrint('errorCode=${result.errorCode}');
});
try {
  await ring.startRealtimeMeasure(RealtimeMetric.hr);
  // 需要提前结束时调用 await ring.stopRealtimeMeasure(RealtimeMetric.hr)。
} catch (_) {
  await completeSub.cancel();
  rethrow;
}
// 将 completeSub 保存在页面中，退出时调用 completeSub.cancel()。
```

**`RealtimeMetric` 枚举：**

| 值 | 说明 |
|----|------|
| `RealtimeMetric.hr` | 心率 |
| `RealtimeMetric.bloodOxy` | 血氧 |
| `RealtimeMetric.hrv` | HRV |
| `RealtimeMetric.pressure` | 压力 |
| `RealtimeMetric.bloodSugar` | 血糖 |
| `RealtimeMetric.bloodPressure` | 血压 |
| `RealtimeMetric.temperature` | 体温 |

体温测量的 `RealtimeData.value` 直接返回摄氏度，例如 `36.5`。

**`RealtimeData` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `type` | `HealthType?` | 数据类型枚举 |
| `value` | `double` | 测量主值；血糖保留小数，体温为摄氏度实际值，其他整数测量值以 `.0` 表示 |
| `diastolic` | `int?` | 舒张压（仅血压测量时有值） |
| `timestampSec` | `int` | 测量时间戳，Unix 秒 |
| `timestampMs` | `int` | 已弃用，请改用 `timestampSec`。如需毫秒，请使用 `timestampSec * 1000` |

**`HealthType` 枚举：**

| 值 | int value | 说明 |
|----|-----------|------|
| `HealthType.hr` | 1 | 心率 |
| `HealthType.bloodOxy` | 3 | 血氧 |
| `HealthType.bloodBp` | 4 | 血压 |
| `HealthType.pressure` | 8 | 压力 |
| `HealthType.bloodSugar` | 9 | 血糖 |
| `HealthType.muslimCount` | 10 | 赞念实时计数 |
| `HealthType.temperature` | 11 | 实时体温（℃） |
| `HealthType.hrv` | 13 | HRV |

##### 3.2.2.1 实时综合检测

先检查 `menu.isSupportCompositeMeasurement`。单项检测和综合检测互斥。启动前先订阅数据和结束事件，等待当前检测结束再切换。

| 接口 | 返回 | 说明 |
| --- | --- | --- |
| `controlCompositeMeasurement(int type)` | `Future<void>` | 1 启动，设备确认后返回。0 停止，等待当前会话结束 |
| `onCompositeMeasurementData` | `Stream<List<RealtimeData>>` | 每个事件保留同一批次的全部检测项 |
| `onCompositeMeasurementComplete` | `Stream<RealtimeMeasureResult>` | 成功启动后，每轮返回一次结束状态和错误码 |

一次检测可上报多个批次，每批的项目由设备决定。批内各项共用 Unix 秒时间戳 `timestampSec`，用 `type` 区分。血压的 `value` 为收缩压，`diastolic` 为舒张压。收到数据后仍需等待结束事件。启动被拒时直接抛出 `RwfitException`，不会产生本轮结束事件。

```dart
if (menu.isSupportCompositeMeasurement) {
  final data = ring.onCompositeMeasurementData.listen((batch) {
    for (final item in batch) {
      debugPrint('${item.timestampSec} ${item.type} ${item.value} ${item.diastolic}');
    }
  });
  final done = ring.onCompositeMeasurementComplete.listen((result) {
    if (!result.isSuccess && result.errorCode == 9) {
      debugPrint('本次检测因未佩戴而结束');
    }
  });
  try {
    await ring.controlCompositeMeasurement(1);
  } catch (_) {
    await data.cancel();
    await done.cancel();
    rethrow;
  }
  // 需要提前结束时调用 await ring.controlCompositeMeasurement(0)。
  // 保存两个订阅，页面退出时调用 data.cancel() 和 done.cancel()。
}
```

##### 3.2.2.2 全天检测-设置健康数据全天监听间隔

7 项全天健康检测与 PPG 定时监测共用 `TimedConfig`：get 返回 `Future<TimedConfig>`，set 接收 `TimedConfig` 返回 `Future<void>`。本节详列 7 项全天健康检测，PPG 见 §3.2.5.0。

> [!IMPORTANT]
> 心率和体温间隔可设为 30 或 60 分钟；血氧、HRV、压力、血糖和血压固定为 60 分钟。PPG 默认间隔为 30 分钟，应优先读取设备当前配置后修改开关。所有检测的开始与结束时间固定为 `00:00–23:59`，不支持自定义时段。

**`TimedConfig` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `isOpen` | `bool` | 是否开启 |
| `duration` | `int` | 检测间隔（分钟），具体限制见各小节 |
| `startHour` | `int` | 固定为 0 |
| `startMin` | `int` | 固定为 0 |
| `endHour` | `int` | 固定为 23 |
| `endMin` | `int` | 固定为 59 |

支持 `copyWith(...)` 便于修改开关或间隔后回发；开始和结束时间字段应保持上述全天固定值。

###### 3.2.2.2.1 心率检测设置与获取

`getTimedHeartRate()` / `setTimedHeartRate(TimedConfig c)` — 全天心率检测，间隔仅支持 30 或 60 分钟。

###### 3.2.2.2.2 血氧检测设置与获取

`getTimedBloodOxygen()` / `setTimedBloodOxygen(TimedConfig c)` — 全天血氧检测，间隔固定 60 分钟。

###### 3.2.2.2.3 心率变异性(HRV)检测设置与获取

`getTimedHRV()` / `setTimedHRV(TimedConfig c)` — 全天 HRV 检测，间隔固定 60 分钟。

###### 3.2.2.2.4 压力检测设置与获取

`getTimedStress()` / `setTimedStress(TimedConfig c)` — 全天压力检测，间隔固定 60 分钟。

###### 3.2.2.2.5 血糖检测设置与获取

`getTimedBloodSugar()` / `setTimedBloodSugar(TimedConfig c)` — 全天血糖检测，间隔固定 60 分钟。

###### 3.2.2.2.6 血压检测设置与获取

`getTimedBloodPressure()` / `setTimedBloodPressure(TimedConfig c)` — 全天血压检测，间隔固定 60 分钟。

###### 3.2.2.2.7 体温检测设置与获取

`getTimedBodyTemperature()` / `setTimedBodyTemperature(TimedConfig c)` — 全天体温检测，间隔支持 30 或 60 分钟。

##### 3.2.2.3 全天检测-同步健康历史数据

先订阅同步事件，再调用 `syncAllHealthData()`。方法返回仅表示已发起同步。每次 `onSyncResult` 返回一种健康数据，可包含多天记录。全部同步完成时收到 `onSyncFinish`，失败时收到 `onSyncError`。

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `syncAllHealthData()` | 无 | `Future<void>` | 发起全量健康数据同步 |
| `removeHealthDataCallback()` | 无 | `Future<void>` | 停止健康同步事件的继续回调 |
| `onSyncProgress` | — | `Stream<double>`，值为 100 | 同步完成标记；紧接着触发 `onSyncFinish` |
| `onSyncResult` | — | `Stream<SyncResult>` | 同步到的数据 |
| `onSyncFinish` | — | `Stream<void>` | 同步完成 |
| `onSyncError` | — | `Stream<Map>` payload: `{code}` | 同步错误 |

##### 3.2.2.4 全天检测-健康数据说明

> [!IMPORTANT]
> 本节中的 `time`、`beginTime`、`endTime` 及明细项 `time` 均为 Unix 时间戳，单位为**秒**；转换为 Dart `DateTime` 的毫秒时间戳时需乘以 `1000`。

###### 3.2.2.4.1 健康数据回调总览

**`SyncResult` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `type` | `String` | 数据类型，见下表 |
| `data` | `List<Map<String, dynamic>>` | 该类型的数据明细列表 |

**`type` 取值与 data 内字段：**

| type | data item 典型字段 | 说明 |
|------|-------------------|------|
| `step` | `time`, `date`, `activityDataInterval`, `totalSteps`, `totalCalorie`, `totalDistance`, `items[{time,index,steps,calorie,distance}]` | 步数 |
| `sleep` | `time`, `date`, `sleepCategory`, `duration`, `beginTime`, `endTime`, `items[{len,sleepType}]` | 睡眠 |
| `hr` | `time`, `date`, `items[{time,hr}]` | 心率 |
| `bo` | `time`, `date`, `items[{time,bloodOxy}]` | 血氧 |
| `bp` | `time`, `date`, `items[{time,systolic,diastolic}]` | 血压 |
| `hrv` | `time`, `date`, `items[{time,hrv}]` | HRV |
| `pressure` | `time`, `date`, `items[{time,pressure}]` | 压力 |
| `bloodSugar` | `time`, `date`, `items[{time,bloodSugar}]` | 血糖 |
| `temp` | `time`, `date`, `items[{time,temp}]` | 体温 |
| `muslimCount` | `time`, `date`, `totalCount`, `items[{time,count}]` | 念珠计数 |

###### 3.2.2.4.2 普通测量数据明细

除计步、睡眠和赞念外，普通测量类型均按日期返回 `time`、`date` 和 `items`。数值字段与单位如下：

| 数据 | 数值字段 | 单位 / 换算 |
|------|---------|-------------|
| 心率 | `hr` | bpm |
| 血压 | `systolic`, `diastolic` | mmHg，分别为收缩压和舒张压 |
| 血氧 | `bloodOxy` | % |
| 体温 | `temp` | 实际温度为 `temp / 10` ℃，例如 365 表示 36.5 ℃ |
| 压力 | `pressure` | 设备压力值，无单位 |
| 血糖 | `bloodSugar` | 实际血糖数值，`double`，保留小数精度 |
| HRV | `hrv` | ms |

###### 3.2.2.4.3 计步数据

`step` 每个日期对象包含：

| 字段 | 类型 | 说明 |
|------|------|------|
| `time` | `int` | 日期 Unix 时间戳，单位秒 |
| `date` | `String` | 日期，格式 `yyyyMMdd` |
| `totalSteps` | `int` | 当天总步数 |
| `totalCalorie` | `int` | 当天总热量，单位 cal |
| `totalDistance` | `int` | 当天总距离，单位 m |
| `activityDataInterval` | `int` | 计步明细间隔，单位分钟 |
| `items` | `List<Map>` | 明细项：`{time, index, steps, calorie, distance}`，`time` 为 Unix 秒 |

###### 3.2.2.4.4 睡眠数据

同一天可以有多条睡眠记录。请逐条读取 `SyncResult.data`，用 `sleepCategory` 区分夜睡与小睡，避免按日期覆盖同一天的记录。

| 字段 | 类型 | 说明 |
|------|------|------|
| `time` | `int` | 睡眠记录 Unix 时间戳，单位秒 |
| `date` | `String` | 日期，格式 `yyyyMMdd` |
| `duration` | `int` | 睡眠总时长，单位分钟 |
| `beginTime` / `endTime` | `int` | 入睡/醒来 Unix 时间戳，单位秒 |
| `sleepCategory` | `int` | 整条记录的睡眠类别，0 夜睡，1 小睡 |
| `items` | `List<Map>` | `{len, sleepType}`；`len` 单位分钟 |

`sleepType`：0=清醒，1=浅睡，2=深睡，3=REM。

> 实时睡眠数据（§3.2.5.3）使用不同的状态值。请勿与这里的 `sleepType` 混用。

###### 3.2.2.4.5 赞念数据

`muslimCount` 每个日期对象包含：

| 字段 | 类型 | 说明 |
|------|------|------|
| `time` | `int` | 日期 Unix 时间戳，单位秒 |
| `date` | `String` | 日期，格式 `yyyyMMdd` |
| `totalCount` | `int` | 当天总计数 |
| `items` | `List<Map>` | 明细项：`{time, count}`，其中 `time` 为 Unix 秒 |

#### 3.2.3 OTA升级

##### 3.2.3.1 获取可用固件

可用固件列表可通过以下接口获取：

```http
GET https://ruiwo168.com/api/device/getOtaListByModel?model=<deviceClazz>
```

查询参数 `model` 对应 `getFirmwareVersion()` 返回的 `deviceClazz`。请求前应先读取设备固件信息，并使用实际的 `deviceClazz` 作为 `model`：

```dart
import 'dart:convert';
import 'dart:io';

final firmware = await ring.getFirmwareVersion();
final uri = Uri.https(
  'ruiwo168.com',
  '/api/device/getOtaListByModel',
  {'model': firmware.deviceClazz},
);

final client = HttpClient();
try {
  final request = await client.getUrl(uri);
  final response = await request.close();
  final body = await response.transform(utf8.decoder).join();
  final result = jsonDecode(body) as Map<String, dynamic>;
  debugPrint(result['code'].toString());
} finally {
  client.close();
}
```

接口返回示例：

```json
{
  "code": 0,
  "msg": "操作成功",
  "data": [
    {
      "deviceModel": "DEVICE_MODEL",
      "toVersion": "X.Y.Z",
      "size": 123456,
      "downloadUrl": "https://example.com/path/firmware.bin"
    }
  ]
}
```

OTA 流程只需关注 `data` 中的以下字段，其他字段可以忽略：

| 字段 | 类型 | 说明 |
|------|------|------|
| `deviceModel` | `String` | 固件适用的设备型号，应与 `getFirmwareVersion()` 返回的 `deviceClazz` 完全一致 |
| `toVersion` | `String` | `downloadUrl` 指向的固件版本号；仅当该版本高于设备当前版本时才应升级 |
| `size` | `int` | 固件文件大小，单位为字节（Byte） |
| `downloadUrl` | `String` | 固件文件下载地址 |

设备当前固件版本为 `getFirmwareVersion()` 返回的 `deviceNo`，目标版本为接口返回的 `toVersion`。发起升级前必须比较两个版本号，仅当 `toVersion` 高于 `deviceNo` 时才下载并升级；版本相同或 `toVersion` 更低时不应升级。对于 `X.Y.Z` 格式，应按各段数值依次比较，不能直接按字符串比较（例如 `2.10.0` 高于 `2.9.0`）。如果版本号不符合约定格式或无法比较，应停止升级并确认版本信息。

如果客户使用自己的服务器管理固件升级，可先通过 `downloadUrl` 下载对应的 `.bin` 固件包，再将固件包保存到自己的服务器，并自行维护 `deviceModel`、`toVersion` 与固件包之间的对应关系。其中，`toVersion` 即该固件包的版本号。

从 `downloadUrl` 下载固件到 App 本地后，将本地文件路径传给 `ringOta(path)`。发起升级前须再次确认 `deviceModel` 与设备的 `deviceClazz` 完全一致。

##### 3.2.3.2 发起并监听 OTA

> [!CAUTION]
> OTA 固件必须使用上述接口提供的版本。升级前先调用 `getFirmwareVersion()`，并确认返回的 `deviceClazz` 与接口返回的 `deviceModel` 均非空且完全一致，同时确认 `toVersion` 高于设备当前的 `deviceNo`；型号不一致、目标版本不高于当前版本或版本号无法比较时禁止升级，否则可能导致设备无法使用。

版本判断由 App 在选择固件时完成；以下示例仅展示型号校验和 OTA 发起。

```dart
final firmware = await ring.getFirmwareVersion();
const otaDeviceModel = '<接口返回的 deviceModel>';
const otaPath = '<下载后的 .bin 固件本地路径>';
if (firmware.deviceClazz.isEmpty ||
    otaDeviceModel.isEmpty ||
    firmware.deviceClazz != otaDeviceModel) {
  throw StateError(
    'OTA 型号不匹配: device=${firmware.deviceClazz}, firmware=$otaDeviceModel',
  );
}
await ring.ringOta(otaPath);
```

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `ringOta(String path)` | `path`：固件文件本地路径 | `Future<void>` | OTA 任务成功提交后返回；不代表升级完成 |
| `onOtaProgress` | — | `Stream<double>` 0.0–1.0 | OTA 进度 |
| `onOtaFinish` | — | `Stream<OtaResult>` | OTA 完成 |

OTA 进度范围为 `0.0–1.0`。

**`OtaResult` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | `bool` | 是否成功 |
| `code` | `int?` | 错误码（仅失败时有值） |

#### 3.2.4 多运动Workout

仅在 `FunctionMenu.supportsWorkout == true` 时启用此功能。开始新运动前应先查询设备状态，避免覆盖正在进行的运动。App 断开或关闭不会结束设备上的运动；运动时长超过 2 分钟后，设备才会保存历史报告。

##### 3.2.4.1 获取设备多运动状态

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getWorkoutState()` | 无 | `Future<WorkoutState>` | 查询当前运动类型与控制状态 |

**`WorkoutState` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `sportType` | `int` | 当前运动类型 |
| `controlType` | `WorkoutControlType` | 当前控制状态 |
| `isRunning` | `bool` | 是否存在正在进行的运动 |

##### 3.2.4.2 控制设备进入多运动

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `controlWorkout(int sportType, WorkoutControlType type)` | `sportType`：7～161；`type`：开始/继续/暂停/结束 | `Future<void>` | 控制运动状态；失败时抛出 `RwfitException` |

**`WorkoutControlType` 枚举：**

| 值 | int value | 说明 |
|----|-----------|------|
| `WorkoutControlType.start` | `0x01` | 开始 |
| `WorkoutControlType.resume` | `0x02` | 继续 |
| `WorkoutControlType.pause` | `0x03` | 暂停 |
| `WorkoutControlType.end` | `0x04` | 结束 |
| `WorkoutControlType.unknown` | `-1` | 未识别状态；不可作为控制参数发送 |

##### 3.2.4.3 控制开启/关闭设备实时通知运动数据

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `setWorkoutRealtimeEnabled(bool enabled)` | 是否开启实时数据 | `Future<void>` | 进入运动页面时开启，离开页面时关闭；调用成功表示设备已确认，失败抛 `RwfitException` |
| `onWorkoutRealtimeData` | — | `Stream<WorkoutRealtimeData>` | 实时运动统计 |

连接设备后，先订阅 `onWorkoutRealtimeData`，再调用 `setWorkoutRealtimeEnabled(true)` 开启实时数据；离开运动页面时调用 `setWorkoutRealtimeEnabled(false)`，并取消订阅。

**`WorkoutRealtimeData` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `duration` | `int` | 运动时长（秒） |
| `steps` | `int` | 步数 |
| `distance` | `int` | 距离（米） |
| `calorie` | `int` | 热量（cal），除以 1000 得到 kcal |
| `heartRate` | `int` | 实时心率 |
| `dataType` | `WorkoutDataType` | 固定为 `appWorkoutData` |
| `rawDataType` | `int` | 固定为 `0x0223` |

**`WorkoutDataType` 枚举：**

| 值 | int value | 说明 |
|----|-----------|------|
| `WorkoutDataType.appWorkoutData` | `0x0223` | 运动过程中的实时数据 |
| `WorkoutDataType.enterOrExitWorkout` | `0x0274` | 保留的兼容枚举；当前 Flutter 事件不返回该值 |
| `WorkoutDataType.unknown` | `-1` | 未识别类型 |

##### 3.2.4.4 获取多运动数据报告

| 方法 | 参数 | 返回 | 说明 |
|------|------|------|------|
| `getWorkoutReports()` | 无 | `Future<List<WorkoutReport>>` | 同步设备保存的运动报告 |

> [!IMPORTANT]
> 多运动报告为**读取即删除**：每次获取成功后设备端即清空该批报告，App 应及时自行保存；之后再次获取返回空列表。设备无已存报告（或个别异常帧）时同样返回空列表，不作为错误。

**`WorkoutReport` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `startTime` / `endTime` | `int` | 开始/结束时间戳（秒） |
| `date` | `String` | 日期，格式 `yyyyMMdd` |
| `sportType` | `int` | 运动类型 |
| `duration` | `int` | 运动时长（秒） |
| `step` / `distance` / `calorie` | `int` | 步数 / 距离（米）/ 热量（cal），除以 1000 得到 kcal |
| `height` / `pressure` | `int` | 高度 / 气压 |
| `cadence` / `speed` / `pace` | `int` / `double` / `int` | 步频 / 速度（m/h）/ 配速 |
| `averageHeartRate` | `int` | 平均心率 |
| `maxHeartRate` / `minHeartRate` | `int` | 最大/最小心率 |
| `maxCadence` / `minCadence` | `int` | 最大/最小步频 |
| `maxPace` / `minPace` | `int` | 最大/最小配速 |
| `heartRateCount` | `int` | 心率数据数量 |
| `viewType` | `int` | 运动数据显示类型 |
| `heartRateItems` | `List<WorkoutValueItem>` | 心率明细 |
| `pacePerKmItems` | `List<WorkoutValueItem>` | 每公里配速明细 |

`WorkoutValueItem` 包含 `index` 和 `value` 两个 `int` 字段。

**多运动使用示例：**

```dart
final ring = RwfitBle.instance;

final sub = ring.onWorkoutRealtimeData.listen((data) {
  print('${data.duration}s, ${data.steps} steps, HR=${data.heartRate}');
});
await ring.setWorkoutRealtimeEnabled(true);

final state = await ring.getWorkoutState();
final sportType = state.isRunning ? state.sportType : 7; // 7=跑步
if (!state.isRunning) {
  await ring.controlWorkout(sportType, WorkoutControlType.start);
}
```

用户点击结束运动时，使用上面的 `sportType` 和订阅 `sub`。

```dart
await ring.controlWorkout(sportType, WorkoutControlType.end);
await ring.setWorkoutRealtimeEnabled(false);
await sub.cancel();

final reports = await ring.getWorkoutReports();
debugPrint(reports.length.toString());
```

#### 3.2.5 传感器原始数据（定制功能）

使用前，请通过 `onFunctionMenu` 确认设备支持所需的数据类型，详见 [3.1.6 设备功能配置表](#316-设备功能配置表)。

传感器控制组合由 `SensorRawSelection` 枚举统一约束：

| 枚举 | 值 | 采集组合 |
|------|----|----------|
| `acc` | 1 | ACC |
| `ppgGreen` | 2 | 绿光 PPG |
| `ppgGreenAndAcc` | 3 | 绿光 PPG + ACC |
| `ppgRed` | 4 | 红光 PPG |
| `ppgRedAndAcc` | 5 | 红光 PPG + ACC |
| `ppgGreenAndIr` | 10 | 绿光 PPG + IR |
| `ppgGreenAccAndIr` | 11 | 绿光 PPG + ACC + IR |
| `ppgRedAndIr` | 12 | 红光 PPG + IR |
| `ppgRedAccAndIr` | 13 | 红光 PPG + ACC + IR |

> 绿光与红光不能同时采集；IR 不能单独启动。控制组合的编号与返回数据类型编号不同，业务代码不要自行拼位，直接使用枚举。

##### 3.2.5.0 PPG定时监测

`getTimedPPG()` / `setTimedPPG(TimedConfig c)` — PPG 定时监测；默认间隔为 30 分钟，时间范围固定为 `00:00–23:59`。

> [!IMPORTANT]
> 设备只保存最近一份 PPG 定时监测原始数据，下一次监测可能覆盖尚未同步的数据。每次监测完成后，设备会通过 `onSensorRawStopped` 发出停止通知；收到通知后应及时调用 `getSensorRawHistory()` 同步并持久化数据。

##### 3.2.5.1 启动与关闭传感器原始数据

| 方法 / Stream | 参数 | 返回 | 说明 |
|--------------|------|------|------|
| `controlSensorRaw(bool enabled, SensorRawSelection selection)` | `enabled`：开启/关闭；`selection`：合法采集组合 | `Future<void>` | 控制原始数据采集 |
| `onSensorRawData` | — | `Stream<SensorRawPacket>` | 设备主动推送的原始数据包 |
| `onSensorRawStopped` | — | `Stream<SensorRawStoppedEvent>` | 设备主动停止采集；`reason` 为停止原因，0 表示未提供原因 |

离开采集页面时应使用相同的 `selection` 调用 `controlSensorRaw(false, selection)`。

##### 3.2.5.2 历史原始数据获取

`getSensorRawHistory()` 返回 `Future<List<SensorRawPacket>>`。每个历史包包含数据类型、包序号和该包的采样数组。

**`SensorRawPacket` 字段：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `type` | `SensorRawDataType` | 已解析的数据类型 |
| `rawType` | `int` | 原始类型值，用于兼容新增类型 |
| `sequence` | `int?` | 历史包序号；实时包通常为空 |
| `timestampSec` | `int?` | Unix 秒；仅设备提供时间戳时有值 |
| `ppg` | `List<int>` | 绿光 PPG，int32 |
| `acc` | `List<AccRawSample>` | ACC 三轴值；每项含 `x`、`y`、`z`（int16） |
| `ppgRed` | `List<int>` | 红光 PPG，int32 |
| `ir` | `List<int>` | IR，int32 |
| `sleep` | `List<SleepRawSample>` | 睡眠实时状态；每项含 `timestampSec`、`mode` |

**`SensorRawDataType`：** `timestamp(0)`、`ppg(1)`、`acc(2)`、`ppgRed(3)`、`ir(4)`、`sleep(5)`、`unknown(-1)`。

> 原始数据设备通常最多保存约 1 分钟测试数据。

##### 3.2.5.3 睡眠状态实时推送

支持该功能时，设备会在睡眠过程中自动通过 `onSensorRawData` 推送，无需调用 `controlSensorRaw()`。判断 `packet.type == SensorRawDataType.sleep` 后读取 `packet.sleep`。

| `SleepRawSample.mode` | 说明 |
|-----------------------|------|
| 17 | 睡眠开始 |
| 34 | 睡眠结束 |
| 1 | 深睡 |
| 2 | 浅睡 |
| 3 | 清醒 |
| 4 | REM |

请勿将实时睡眠状态值与历史睡眠数据的 `sleepType`（§3.2.2.4.4）混用。

##### 3.2.5.4 PPG 采样率设置与查询

调用前检查 `menu.isSupportPpgSampleRate`。`sampleRate` 单位为 Hz，范围 0–1000。请选择固件支持的采样率。设置采样率不会启动采集，定时监测间隔另见 §3.2.5.0。

- `Future<void> setPpgSampleRate(int sampleRate)`
- `Future<int> getPpgSampleRate()`

```dart
if (menu.isSupportPpgSampleRate) {
  await ring.setPpgSampleRate(100);
  debugPrint((await ring.getPpgSampleRate()).toString());
}
```

#### 3.2.6 AI录音

> 仅在设备配有麦克风且 `menu.isSupportRecording` 为 `true` 时调用录音接口。

##### 3.2.6.1 开始/停止录音

> 控制设备开始或停止录音; 设备开始录音后本地保存文件.

方法说明:

`Future<int> recordControl(bool start)`

参数说明:

| 参数   | 类型 | 说明     | 值                    |
| ------ | ---- | -------- | --------------------- |
| start  | bool | 布尔类型 | true: 开始录音; false: 停止录音; |

返回值为操作后的录音状态:

| 值   | 说明   |
| ---- | ------ |
| 0x01 | 录音中 |
| 0x00 | 空闲   |

调用示例:

```dart
final status = await ring.recordControl(true);
debugPrint(status == 0x01 ? '录音中' : '空闲');
```

##### 3.2.6.2 查询录音状态

> 查询设备当前是否正在录音, 以及录音区容量信息; APP连接后建议先查询一次, 确认设备录音状态.

方法说明:

`Future<RecordStatus> getRecordStatus()`

返回数据 RecordStatus 参数说明:

| RecordStatus参数 | 类型 | 说明 | 值                                 |
| ---------------- | ---- | ---- | ---------------------------------- |
| status           | int  |      | 0x01: 录音中; 0x00: 空闲;         |
| recording        | bool |      | 是否录音中                         |
| startTime        | int  |      | 本次录音开始时间戳, 单位秒(s), 仅在录音时有效。 |
| duration         | int  |      | 已录音时长, 单位秒(s), 仅在录音时有效。 |
| totalCapacity    | int  |      | 录音区总容量, 单位字节(B);         |
| remainingCapacity| int  |      | 录音区剩余容量, 单位字节(B);       |

调用示例:

```dart
final status = await ring.getRecordStatus();
if (status.recording) {
  debugPrint('录音中，已录 ${status.duration}s，'
      '剩余 ${status.remainingCapacity}/${status.totalCapacity} B');
}
```

录音状态实时推送: `Stream<RecordStatus> get onRecordStatus`。设备侧操作导致录音状态变化时主动推送；主动查询仍使用 `getRecordStatus()`。两端均支持。

查询失败不代表设备空闲。应重新查询并确认当前状态后，再决定调用 `recordControl(true)` 开始录音或 `recordControl(false)` 停止录音。

##### 3.2.6.3 获取录音文件列表

> 调用 `getRecordFileList()` 一次即可获取设备上全部录音文件的信息。

方法说明:

`Future<List<RecordFileItem>> getRecordFileList()`

返回数据 RecordFileItem 参数说明:

| RecordFileItem参数 | 类型 | 说明 | 值                                             |
| ------------------ | ---- | ---- | ---------------------------------------------- |
| fileId             | int  |      | 文件ID, 下载(3.2.6.4)/删除(3.2.6.6)时使用;    |
| fileSize           | int  |      | 文件大小, 单位字节(B);                         |
| duration           | int  |      | 录音时长, 单位秒(s);                           |
| timestamp | int | | 录音时间，Unix 时间戳，单位为秒 |

调用示例:

```dart
final files = await ring.getRecordFileList();
for (final f in files) {
  debugPrint('fileId=${f.fileId} ${f.duration}s ${f.fileSize}B');
}
```

##### 3.2.6.4 下载录音文件

> 按文件 ID 逐个下载录音。下载成功后可获取本地 Ogg Opus（`.opus`）文件的绝对路径。下载失败时需从头重试。

方法说明:

`Future<String> transferRecordFile(int fileId)`

参数说明:

| 参数   | 类型 | 说明 | 值                                                   |
| ------ | ---- | ---- | ---------------------------------------------------- |
| fileId | int  |      | 文件ID, 来自 `getRecordFileList()` 返回的 `fileId`;  |

下载进度与失败事件: `Stream<RecordFileTransfer> get onRecordTransfer`。

返回数据 RecordFileTransfer 参数说明:

| RecordFileTransfer参数 | 类型    | 说明 | 值                                        |
| ---------------------- | ------- | ---- | ----------------------------------------- |
| fileType               | int     |      | 0x01: 录音;                               |
| duration               | int     |      | 录音时长, 单位秒(s);                      |
| timestamp              | int     |      | 录音时间, Unix秒时间戳;                   |
| fileId                 | int     |      | 文件ID;                                   |
| format                 | int     |      | 0x02: OPUS;                               |
| fileSize               | int     |      | 文件总大小, 单位字节(B);                  |
| received               | int     |      | 已接收字节数, 单位字节(B);                |
| progress               | double  |      | 传输进度 0~1;                             |
| complete               | bool    |      | 是否传输完成;                             |
| completedAt            | int     |      | 传输完成时间戳, 单位秒(s);                |
| filePath               | String? |      | complete=true 时的本地 Ogg Opus 文件路径; |
| errorCode              | int?    |      | 下载失败时的错误码, 成功时为 null;        |

调用示例:

```dart
final sub = ring.onRecordTransfer.listen((e) {
  debugPrint('下载 ${e.fileId}: ${(e.progress * 100).toStringAsFixed(0)}%');
  if (e.errorCode != null) debugPrint('下载失败: ${e.errorCode}');
});
try {
  final path = await ring.transferRecordFile(fileId);
  debugPrint(path);
} finally {
  await sub.cancel();
}
```

使用返回的路径打开录音文件。需要查看所有已下载的录音时，调用 `getLocalRecordFileList()`。

##### 3.2.6.5 获取本地录音文件列表

> 已下载保存到本地的录音文件列表, 按最后修改时间倒序.

方法说明:

`Future<List<LocalRecordFile>> getLocalRecordFileList()`

返回数据 LocalRecordFile 参数说明:

| LocalRecordFile参数 | 类型    | 说明 | 值                                                  |
| ------------------- | ------- | ---- | --------------------------------------------------- |
| name                | String  |      | 文件名, 格式 `{fileId}_{duration}_{downloadAt}.opus` |
| path                | String  |      | 文件绝对路径;                                       |
| fileSize            | int     |      | 文件大小, 单位字节(B);                              |
| lastModified        | int     |      | 最后修改时间, 单位毫秒(ms);                         |
| fileId              | int?    |      | 从文件名解析的文件ID; 解析失败为 null;              |
| duration            | int?    |      | 从文件名解析的录制时长(秒), 与设备端一致; 解析失败为 null; |

调用示例:

```dart
final local = await ring.getLocalRecordFileList();
for (final file in local) {
  debugPrint(file.name);
}
```

##### 3.2.6.6 删除录音文件

> 按文件ID删除设备上的单个录音文件.

> 删除不可恢复；调用前应让用户确认，尤其是尚未下载的文件。

方法说明:

`Future<int> deleteRecordFile(int fileId)`

参数说明:

| 参数   | 类型 | 说明 | 值                                                   |
| ------ | ---- | ---- | ---------------------------------------------------- |
| fileId | int  |      | 文件ID, 来自 `getRecordFileList()` 返回的 `fileId`;  |

返回值状态码:

| 值   | 说明 |
| ---- | ---- |
| 0x00 | 成功 |
| 其它 | 失败 |

调用示例:

```dart
// 在 UI 中获得用户确认后调用
final result = await ring.deleteRecordFile(fileId); // 0x00 成功
debugPrint(result.toString());
```

##### 3.2.6.7 格式化录音区

> 清空设备录音区, **删除设备上全部录音文件, 不可恢复, 需二次确认后调用.**

方法说明:

`Future<int> formatRecordStorage()`

返回值状态码: 0x00 成功, 其它失败。

调用示例:

```dart
// UI 二次确认后调用
final result = await ring.formatRecordStorage();
debugPrint(result.toString());
```

##### 3.2.6.8 录音播放与格式转换

下载的 `.opus` 文件为 Ogg Opus 格式，App 应使用支持该格式的播放器播放。

`Future<String> convertOggToWav(String path)` 保留供已有集成调用，`path` 为本地录音文件路径：

| 平台 | 行为 |
|------|------|
| Android | 原样返回输入路径，不进行转换 |
| iOS | 不支持转换；非空路径调用抛出 `RwfitException`，`code == -2`。请直接使用支持 Ogg Opus 的播放器 |


---

## 4. 附录

### 4.1 错误处理

指令失败时，捕获 `RwfitException` 并读取 `code` 和 `message`。参数无效时，还需处理 `ArgumentError` 或其子类 `RangeError`。

```dart
try {
  await ring.getPower();
} on RwfitException catch (e) {
  print('错误码: ${e.code}, 消息: ${e.message}');
}
```

测量启动后还需检查结束事件的 `isSuccess` 和 `errorCode`，见 §3.2.2.0 和 §3.2.2.1。

### 4.2 关键约束

| 约束 | 说明 |
|------|------|
| **就绪信号** | 连接成功后**必须等 `onFunctionMenu`** 才可发指令；`connected` 早于就绪 |
| **实时测量互斥** | 切换前先等待本轮结束，或用 `stopRealtimeMeasure(...)` 停止单项检测、`controlCompositeMeasurement(0)` 停止综合检测 |
| **闹钟全量下发** | 改一条也要 `getAlarm → copyWith → setAlarm` 整批回发 |
| **功能检查** | 根据 `onFunctionMenu` 返回的功能属性，隐藏或禁用不支持的操作 |
| **Android 12+ 权限** | `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT` 运行时动态申请 |
| **iOS 设备标识** | 优先用 `uuid` 关联（非 MAC），重连需先 `iosSetBindedStatus(true)` |
| **Stream 订阅清理** | 页面 `dispose` 时取消所有 Stream 订阅，避免事件叠加 |
| **平台专用方法** | 先检查当前平台，仅在支持的平台上调用 |

### 4.3 重连与设备持久化

推荐做法（参考 `example/lib/device_store.dart`）：

1. 连接就绪(`onFunctionMenu`)时：保存设备 `{name, mac, uuid}` 到本地存储 + `iosSetBindedStatus(true)`
2. 下次启动：读取已保存设备，调 `reconnect(savedDevice)` 重连
3. 更换设备时，先调用 `await ring.unbind()`。成功后清除本地保存的设备、功能表和上次同步时间，再开始扫描。失败时保留原绑定。
4. 临时断开时，只调用 `await ring.disconnect()`，保留绑定信息以便重连。

```dart
import 'dart:io';

// 重连
final saved = await DeviceStore.load();
if (saved != null) {
  if (Platform.isIOS) {
    await ring.iosSetBindedStatus(true);
  }
  await ring.reconnect(saved);
}
```

### 4.4 完整使用示例

```dart
import 'dart:async';

import 'package:rwfit_ble/rwfit_ble.dart';

Future<void> connectAndRead() async {
  final ring = RwfitBle.instance;
  await ring.init();

  // 扫描并取第一个设备。正式 App 应让用户从扫描结果中选择。
  final firstDevice = Completer<BleDevice>();
  final scanSub = ring.onScanResult.listen((device) {
    if (!firstDevice.isCompleted) firstDevice.complete(device);
  });
  final BleDevice device;
  try {
    await ring.startScan();
    device = await firstDevice.future.timeout(const Duration(seconds: 15));
  } finally {
    await scanSub.cancel();
    await ring.stopScan();
  }

  final ready = Completer<FunctionMenu>();
  final readySub = ring.onFunctionMenu.listen((menu) {
    if (!ready.isCompleted) ready.complete(menu);
  });
  final FunctionMenu menu;
  try {
    await ring.connect(device);
    menu = await ready.future.timeout(const Duration(seconds: 15));
  } finally {
    await readySub.cancel();
  }

  final power = await ring.getPower();
  print('电量: $power%');

  if (menu.raw['isHr'] != true) return;
  // 全天心率仅支持 30 或 60 分钟，时间段固定为全天。
  final hr = await ring.getTimedHeartRate();
  await ring.setTimedHeartRate(hr.copyWith(isOpen: true, duration: 30));

  final realtimeSub = ring.onRealtimeData.listen((d) {
    if (d.type == HealthType.hr) print('心率: ${d.value}');
  });
  final done = Completer<RealtimeMeasureResult>();
  final completeSub = ring.onRealtimeMeasureComplete.listen((result) {
    if (!done.isCompleted) done.complete(result);
  });
  try {
    await ring.startRealtimeMeasure(RealtimeMetric.hr);
    final result = await done.future;
    if (!result.isSuccess) print('errorCode=${result.errorCode}');
  } finally {
    await realtimeSub.cancel();
    await completeSub.cancel();
  }
}
```

---

## Flutter 插件修订记录

**v0.1.0_20261212** (2026.12.14)

- Android 和 iOS SDK 升级至 `261212`
- 新增自定义震动、计数识别、字符显示、实时综合检测等功能，相关功能属性见 [3.1.6 设备功能配置表](#316-设备功能配置表)
- 扫描结果和设备信息补充设备属性，睡眠记录增加夜睡和小睡分类
- 修正 Android 实时运动数据和运动报告中的热量值

**v0.0.10_20261012** (2026.10.12)

- 原生 SDK 更新至 Android `RW_SDK_V2_20261012`、iOS `RW_SDK_V2_261012`
- 新增 `getMacAddress()`，Android / iOS 均支持获取设备 MAC 地址
- 新增自定义数字显示 `showCustomNumber()` 及能力属性 `isSupportCustomNumberDisplay`，Demo 设备页增加测试入口

**v0.0.9_20260922** (2026.09.22)

- 修复获取多运动报告在设备无已存数据时返回 201 的问题：无数据按空列表返回，与 iOS 行为一致
- 新增录音功能：录音控制、状态查询与实时推送、录音文件列表与下载、本地录音列表、删除、格式化
- 新增久坐提醒设置与获取（3.2.1.29）
- 新增喝水提醒设置与获取（3.2.1.30）
- 原生 SDK 升级至 260922 版本（Android `RW_SDK_V2_20260922`、iOS `RW_SDK_V2_260922`）；iOS 最低系统要求提升至 iOS 15

**v0.0.8_20260920** (2026.09.20)

- 修复开启/关闭实时运动数据时调用一直等待的问题
- Android SDK 更新至 `RW_SDK_V2.0.0_20260920`，最低支持 Android 7.0（API 24）
- 适配新版 Android SDK 的运动报告速度字段

**v0.0.7_20260902** (2026.09.02)

- 支持在 iOS 模拟器上构建和运行

**v0.0.5_20260815** (2026.08.15)

- 新增赞念计数实时上报
- 新增体温单次实时测量，统一 Android/iOS 实时体温值为摄氏度

**v0.0.4_20260806** (2026.08.06)

- 修复部分环境通过 GitHub 依赖解析 `pubspec.yaml` 注释失败的问题
- Demo 新增中英文切换并完善双语集成文档
- 更新原生 SDK 版本说明及公开仓库发布内容

**v0.0.3_20260731** (2026.07.31)

- 统一 Android/iOS 的能力字段、事件及错误语义
- 补充定时监测、健康提醒、设备控制和传感器原始数据等功能
- 新增实时单次测量完成通知，优化健康同步与连接状态处理
- Demo 增加设备能力门控并完善相关功能页面
- 补充 PPG 定时监测单份数据保留及完成后及时同步说明

**v0.0.2_20260729** (2026.07.29)

- 新增多运动状态查询、运动控制、实时运动数据和历史运动报告接口
- 新增运动类型列表和实时运动示例页面
- 实时健康数据时间戳统一为 Unix 秒，新增 `timestampSec`；保留 `timestampMs` 兼容 getter

---

## 联系方式与技术支持

developer@dhouse88.com
