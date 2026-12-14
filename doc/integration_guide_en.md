# RWFIT Ring Flutter Plugin — Integration Guide

---

## 1. Introduction

### 1.1 Supported Platforms and Languages

- Dart SDK `^3.12.0`, Flutter `>=3.3.0`
- Android minSdk **24** (Android 7.0+), compileSdk 35
- iOS **15.0+**. Use a physical device to test BLE features.

### 1.2 Terminology

- **App**: the Flutter application running on a phone or tablet
- **Device**: an RWFIT smart ring
- **Upload**: data sent from the device to the app
- **Command**: data or an operation sent from the app to the device
- **Full replacement** means submitting the entire list even when changing only one item, such as an alarm.

### 1.3 Notes

1. Use this plugin together with the `example/` project where possible. For a basic integration, focus on the scan page and device page.
2. Await requests and handle errors with `try/catch`. Call `cancel()` on each subscription in `dispose` to avoid duplicate events.
3. **iOS simulator builds and execution are supported**, but a simulator cannot scan for or connect to physical Bluetooth devices. Use a physical device to test BLE features.

---

## 2. Quick Start

### Step 1: Add the Plugin

> [!NOTE]
> Plugin `0.1.0` bundles Android `RW_SDK_V2_20261212` and iOS `RW_SDK_V2_261212`.

To run the example app, use the following commands.

```bash
git clone https://github.com/RWFitSDK/RW_flutter_plugin.git
cd RW_flutter_plugin/example
flutter pub get
flutter run   # iOS simulators work; BLE features require a physical device
```

To integrate the plugin into your own app, declare a git dependency in the app's `pubspec.yaml` and pin the release tag with `ref`. No files need to be copied and no separate RW SDK is required:

```yaml
# <your_app>/pubspec.yaml
dependencies:
  rwfit_ble:
    git:
      url: https://github.com/RWFitSDK/RW_flutter_plugin.git
      ref: v0.1.0   # Pin the version; change this when upgrading
  # Used by the permission example below. You may use the app's existing
  # permission-management solution instead.
  permission_handler: ^12.0.2
```

```bash
flutter pub get          # After changing ref: flutter pub upgrade rwfit_ble
```

> You can skip the manual `pod install` step on the first iOS build.

### Step 2: Platform Configuration

**Android**

Set `minSdk = 24` in `android/app/build.gradle.kts`.

> **Required** — Register the local Maven repository shown below in your app. If the build reports `Could not find com.rwfit:blesdk-rwfit:2.261212`, check this configuration.

Add the following to `allprojects.repositories` in the app's root `android/build.gradle.kts`:

```kotlin
allprojects {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("${project(":rwfit_ble").projectDir}/repo") }
    }
}
```

Groovy DSL equivalent (`android/build.gradle`):

```groovy
allprojects {
    repositories {
        google()
        mavenCentral()
        maven { url "${project(':rwfit_ble').projectDir}/repo" }
    }
}
```

> If the app uses `settings.gradle(.kts)` with `dependencyResolutionManagement { repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS }`, add the `maven { ... }` entry to `dependencyResolutionManagement.repositories` instead, still using `project(":rwfit_ble").projectDir`.

`AndroidManifest.xml`:

```xml
<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30"/>
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30"/>
<uses-permission android:name="android.permission.BLUETOOTH_SCAN" android:usesPermissionFlags="neverForLocation"/>
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT"/>
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"/>
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION"/>
```

Android 12+ requires runtime requests for `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT`.

**iOS**

Use the simulator for UI debugging and a physical device for scanning and connecting.

`Info.plist`:

```xml
<key>NSBluetoothAlwaysUsageDescription</key>
<string>Bluetooth is needed to connect to the RWFIT smart ring</string>
<key>NSBluetoothPeripheralUsageDescription</key>
<string>Bluetooth is needed to connect to the RWFIT smart ring</string>
```

### Step 3: Initialize the SDK and Request Permissions

```dart
import 'dart:io';

import 'package:flutter/foundation.dart' show debugPrint;
import 'package:rwfit_ble/rwfit_ble.dart';
import 'package:permission_handler/permission_handler.dart';

if (Platform.isAndroid) {
  // Android 12+ needs runtime Bluetooth permissions. Older versions also
  // need location permission for scanning.
  await [
    Permission.bluetoothScan,
    Permission.bluetoothConnect,
    Permission.locationWhenInUse,
  ].request();
}
// Initialize once per application.
await RwfitBle.instance.init();
```

> No additional obfuscation rules are required.

---

## 3. API Reference

> Await each command and catch `RwfitException` on failure. Read and write commands complete after the device responds. For scanning, connecting, finding a device, powering off, factory reset, health sync and OTA, a successful call only confirms that the task started. Listen for the corresponding event to determine the outcome.
> Subscribe with `listen()` and call `cancel()` on each subscription when the page is disposed.

In the examples, `ring` is `RwfitBle.instance` and `menu` is the current device’s `onFunctionMenu` event. Wait for each read or write to return before issuing another command. See §4.1 for argument validation and errors.

### 3.1 Device Scanning, Connection, Binding, and Reconnection

#### 3.1.1 Scan for Bluetooth Devices

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `startScan()` | None | `Future<void>` | Start scanning supported devices; stops automatically after 10 seconds |
| `onScanResult` | — | `Stream<BleDevice>` | Emitted when a device is discovered |
| `onScanFinish` | — | `Stream<void>` | Emitted after automatic completion or `stopScan()` |

**`BleDevice` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `name` | `String` | Device name |
| `mac` | `String` | MAC address |
| `rssi` | `int` | Signal strength |
| `deviceForm` | `int` | Product form, 0/1 ring, 2/3 bracelet, 4/5 wristband (without/with a screen), 6 watch, -1 unavailable |
| `deviceBodyColor` | `int` | 0 unset, 1 black, 2 pink, 3 red, 4 silver, 5 gold, -1 unavailable |
| `deviceSize` | `int` | Size number, 0 unset, -1 unavailable |
| `uuid` | `String?` | **iOS only**; primary device identifier that must be passed back when connecting |

```dart
ring.onScanResult.listen((d) => print('${d.name} ${d.mac}'));
await ring.startScan();
```

#### 3.1.2 Stop Scanning

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `stopScan()` | None | `Future<void>` | Stop scanning |

#### 3.1.3 Connect and Listen for State Changes

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `connect(BleDevice device)` | Complete `BleDevice` returned by scanning | `Future<void>` | Initiate a connection |
| `isConnected()` | None | `Future<bool>` | Whether the device is currently connected |
| `onConnectState` | — | `Stream<ConnectStateEvent>` | Connection-state changes |
| `onFunctionMenu` | — | `Stream<FunctionMenu>` | Capability-table and ready event |

**`ConnectStateEvent` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `state` | `ConnectState` enum | `connecting` / `connected` / `disconnected` / `failed` |
| `name` | `String?` | Device name |
| `mac` | `String?` | MAC address |
| `uuid` | `String?` | iOS only |
| `reason` | `String?` | Present only for `failed`; Android returns an error name and iOS returns `"unknown"` |

> [!TIP]
> `connected` is emitted before the device is ready. Send business commands only after `onFunctionMenu`.

#### 3.1.4 Disconnect

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `disconnect()` | None | `Future<void>` | Disconnect the device |

#### 3.1.5 Local Binding, Automatic Reconnection, and Unbinding

> [!IMPORTANT]
> Save `{name, mac, uuid}` when the connection is ready and load it on the next launch to reconnect. On iOS, call `iosSetBindedStatus(true)` first. See §4.3 and `example/lib/device_store.dart`.

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `reconnect([BleDevice? device])` | Pass a device with a `mac` on Android. On iOS, you can omit the argument. | `Future<void>` | Reconnect a bound device |
| `iosSetBindedStatus(bool isBinded)` | `isBinded` indicates binding status | `Future<void>` | iOS only |
| `unbind()` | None | `Future<void>` | Unbind and disconnect the device. You can also call this while the device is offline. |

#### 3.1.6 Device Capability Table

> [!IMPORTANT]
> Device models support different features. Read `FunctionMenu` from `onFunctionMenu` and use it to disable or hide unsupported controls.

**`FunctionMenu` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `name` | `String` | Device name |
| `mac` | `String` | MAC address |
| `uuid` | `String?` | Optional device identifier |
| `raw` | `Map<String, dynamic>` | `supportMenu` capability map |
| `supportsWorkout` | `bool` | Typed shortcut indicating multi-sport support |

**Capability properties:**

After receiving `onFunctionMenu`, check the relevant flag, such as `menu.isSupportCountControl`. You can also look up flags by name in `menu.raw` or `(await ring.getFunctionList())['supportMenu']`.

| Property | Type | Description |
|----------|------|-------------|
| `isPushMsgEnableSwitch` | `bool` | Whether the notification-control switch is enabled |
| `pushMsgSwitchValue` | `int` | Low 32 message-capability bits (bit 0–31) |
| `pushMsgSwitchValue2` | `int` | High 32 message-capability bits (bit 32–63); defaults to 0 on older devices |
| `activityDataInterval` | `int` | Intraday step-detail interval in minutes; returns 60 when not configured |
| `isAlarm` | `bool` | Alarm support |
| `isBrightScreenSleepTime` | `bool` | Sleep-mode screen schedule support |
| `isBrightScreenTime` | `bool` | Screen-on duration support |
| `isSupportWorkout` | `bool` | Multi-sport support |
| `isRememberSwitch` | `bool` | Dhikr count (Tasbih counter) switch support |
| `isSupportHrReminder` | `bool` | Heart-rate alert support |
| `isSupportBoReminder` | `bool` | SpO2 alert support |
| `isSupportMotoVibrationLevel` | `bool` | Motor vibration-level support |
| `isSupportAlarmVibrationDuration` | `bool` | Alarm vibration-count support |
| `isSupportVibrationInterval` | `bool` | Vibration-interval support |
| `isSupportVibrationControl` | `bool` | Custom vibration control |
| `isStep` | `bool` | Step support |
| `isHr` | `bool` | Heart-rate support |
| `isBloodPress` | `bool` | Blood-pressure support |
| `isSleep` | `bool` | Sleep support |
| `isBloodOxy` | `bool` | Blood-oxygen support |
| `isHrv` | `bool` | HRV support |
| `isPressure` | `bool` | Stress support |
| `isBloodSugar` | `bool` | Blood-sugar support |
| `isMuslimCountData` | `bool` | Dhikr count data support |
| `isBodyTemp` | `bool` | Body-temperature data support |
| `isSupportMuslimTimeDisplayMode` | `bool` | Muslim time-display mode support |
| `isSupportSensorRawPPG` | `bool` | Raw PPG support |
| `isSupportPPGMonitoring` | `bool` | Timed PPG monitoring support |
| `isSupportTemperatureMonitoring` | `bool` | Timed temperature monitoring support |
| `isSupportCountReminder` | `bool` | Count-reminder interval support |
| `isSupportSensorRawACC` | `bool` | Raw ACC support |
| `isSupportSensorRawPPGRed` | `bool` | Raw red PPG support |
| `isSupportSensorRawIR` | `bool` | Raw IR support |
| `isSupportSensorRawSleep` | `bool` | Real-time sleep data support |
| `isSupportFallDetect` | `bool` | Fall-alert support |
| `isSupportRecording` | `bool` | Recording support |
| `isSupportSedentary` | `bool` | Sedentary-reminder support |
| `isDrink` | `bool` | Drink-reminder support |
| `isFindDevice` | `bool` | Find-device support |
| `isTakePhoto` | `bool` | Remote-camera support |
| `isLedLight` | `bool` | LED brightness support |
| `isWearDirection` | `bool` | Wear-direction support |
| `isVideoHid` | `bool` | Video HID support |
| `isVideoHidBook` | `bool` | Book HID mode support |
| `isVideoHidMusic` | `bool` | Music HID mode support |
| `isRaiseBrightScreen` | `bool` | Raise-to-wake support |
| `isPowerOff` | `bool` | Power-off support |
| `isFactoryReset` | `bool` | Factory-reset support |
| `isPushMessage` | `bool` | Message-push support |
| `isSupportCustomNumberDisplay` | `bool` | Custom number display support |
| `isSupportCountControl` | `bool` | Count recognition |
| `isSupportPpgSampleRate` | `bool` | PPG sample rate |
| `isSupportCustomerModel` | `bool` | Customer model |
| `isSupportDeviceSize` | `bool` | Device size |
| `isSupportDeviceBodyColor` | `bool` | Device color |
| `isSupportVibrationSwitch` | `bool` | Master vibration switch |
| `isSupportVibrationDuration` | `bool` | Vibration duration |
| `isSupportCustomTextDisplay` | `bool` | Custom text |
| `isSupportCompositeMeasurement` | `bool` | Composite measurement |

**How to obtain capabilities:**

| Source | Returns | Description |
|--------|---------|-------------|
| `onFunctionMenu` | `Stream<FunctionMenu>` | Emits the capability table |
| `getFunctionList()` | `Future<Map<String, dynamic>>` | Actively gets the current table under `supportMenu` |

> [!NOTE]
> Prefer subscribing to `onFunctionMenu`. Until the first event arrives, `(await ring.getFunctionList())['supportMenu']` may be empty.

### 3.2 Device Operations

#### 3.2.1 Basic Command APIs

##### 3.2.1.0 Get SDK Version

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getSdkVersion()` | None | `Future<String>` | Get the SDK version |
| `getPluginVersion()` | None | `Future<String>` | Get the plugin and SDK versions in `pluginVer_sdkVer` format |

##### 3.2.1.1 Get Bluetooth MAC Address

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getMacAddress()` | None | `Future<String>` MAC address, e.g. `FF:FF:FF:FF:FF:FF` | Supported on Android and iOS; call after `onFunctionMenu` |

> After iOS system pairing, scan results may not include the MAC address. Call this method once the device is ready to obtain it. If local storage is needed, the app should save the returned value.

```dart
final mac = await ring.getMacAddress();
debugPrint('MAC: $mac');
```

Failures throw `RwfitException`. Check `code` and `message` for error details.

##### 3.2.1.2 Set User Information

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `setUserInfo(UserInfo info)` | `UserInfo` object | `Future<void>` | Set user biometrics |

**`UserInfo` constructor fields:**

| Field | Type | Description |
|-------|------|-------------|
| `gender` | `int` | 0=female, 1=male |
| `age` | `int` | Age |
| `height` | `double` | Height in cm |
| `weight` | `double` | Weight in kg |

##### 3.2.1.3 Get Device Information

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getFirmwareVersion()` | None | `Future<FirmwareInfo>` | Firmware information |

**`FirmwareInfo` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `deviceClazz` | `String` | Device model |
| `deviceNo` | `String` | Firmware version |
| `uiVersion` | `String` | UI version |
| `customerModel` | `String` | Customer model |
| `deviceForm` | `int` | Product form, 0/1 ring, 2/3 bracelet, 4/5 wristband (without/with a screen), 6 watch, -1 unavailable |
| `deviceBodyColor` | `int` | 0 unset, 1 black, 2 pink, 3 red, 4 silver, 5 gold, -1 unavailable |
| `deviceSize` | `int` | Size number, 0 unset, -1 unavailable |

> [!CAUTION]
> `deviceClazz` is the key field for matching OTA firmware. Before upgrading, confirm that the device value exactly matches the model declared by the firmware vendor.

##### 3.2.1.4 Get Battery Level

| Method / Stream | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getPower()` | None | `Future<int>` | Active query, battery percentage 0–100 |
| `onBatteryChanged` | — | `Stream<BatteryInfo>` | Battery-change push, supported on both platforms |

**`BatteryInfo` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `power` | `int` | Battery percentage 0–100 |
| `charging` | `bool` | Whether charging; depends on device firmware — always `false` when not reported by old firmware |

##### 3.2.1.5 Get and Set Video Control

> [!IMPORTANT]
> Android video control requires system Bluetooth HID pairing. A BLE connection or `setVideoHid()` does not perform this pairing. Call `createOrRemoveBond(1, mac)` to initiate pairing, or pass `type=2` to unpair.

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getVideoHid()` | None | `Future<int>` | Get the `hidOpen` mode |
| `setVideoHid(int hidOpen)` | 0=off, 1=video, 2=Book, 3=Music | `Future<void>` | Set HID mode |
| `createOrRemoveBond(int type, String mac)` | `type`: 1=pair, 2=unpair<br>`mac`: device MAC | `Future<bool>` indicating whether the operation was initiated | **Android only**, for system HID pairing |

##### 3.2.1.6 Get and Set LED Brightness

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getRingLedLevel()` | None | `Future<LedLevel>` | Get LED brightness |
| `setRingLedLevel(LedLevel c)` | Configuration | `Future<void>` | Set LED brightness |

**`LedLevel` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `isOpen` | `bool` | Whether the LED is enabled |
| `lcdLevel` | `int` | 1=dim, 2=soft, 3=bright |

##### 3.2.1.7 Get and Set Wear Direction

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getRingWearDir()` | None | `Future<bool>` | true=right hand, false=left hand |
| `setRingWearHand(bool isRight)` | `isRight`: true for right hand | `Future<void>` | Set the wearing hand |

##### 3.2.1.8 Start and Stop Camera Mode

> Capability: `isTakePhoto`. Check support with `menu.raw['isTakePhoto'] == true`.
>
> Request camera permission, handle shutter events and save photos on the camera page in your app. Opening the system camera alone does not enable remote capture.

| Method | Parameters | Returns |
|--------|------------|---------|
| `controlPhoto(int state)` | 1=enter camera mode, 0=exit | `Future<void>` |

Steps:

1. Once the device is ready, open the app's camera page and initialize the camera. Subscribe to capture events before enabling camera mode.
2. On `TouchAction.cameraTakePicture`, use the app's camera to take and save a photo.
3. When leaving the camera page, disable camera mode and cancel the subscription.

On entering the camera page:

```dart
final photoSub = ring.onTouchEvent.listen((event) {
  if (event.action == TouchAction.cameraTakePicture) {
    // Use the app's camera to take and save a photo
  }
});
await ring.controlPhoto(1);
```

On leaving the camera page:

```dart
try {
  await ring.controlPhoto(0);
} finally {
  await photoSub.cancel();
}
```

##### 3.2.1.9 Find Device

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `findDevice()` | None | `Future<void>` | Returns after issuing the command; LED or screen behavior depends on the model |

##### 3.2.1.10 Power Off and Factory Reset

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `powerOff()` | None | `Future<void>` | Returns after issuing the power-off command |
| `factoryReset()` | None | `Future<void>` | Returns after issuing the factory-reset command |

##### 3.2.1.11 Alarms

###### 3.2.1.11.1 Get Configured Alarms

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getAlarm()` | None | `Future<List<Alarm>>` | Get all current alarms |

###### 3.2.1.11.2 Set Alarms

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `setAlarm(List<Alarm> alarms)` | Complete alarm list | `Future<void>` | **Full replacement** of all alarms |

> To change one alarm, read the full list with `getAlarm()`, edit the target entry with `copyWith()`, then submit the entire list with `setAlarm()`.

**`Alarm` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `alarmId` | `int` | Alarm ID |
| `startHour` | `int` | Hour, 0–23 |
| `startMin` | `int` | Minute, 0–59 |
| `isOpen` | `bool` | Whether enabled |
| `repeats` | `List<int>` | Length 7, **Sunday through Saturday**; 1=on, 0=off |

Use `copyWith(...)` to change selected fields while preserving the others.

###### 3.2.1.11.3 Delete All Alarms

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `deleteAllAlarm()` | None | `Future<void>` | Delete all alarms |

##### 3.2.1.12 Get and Set Vibration Count

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getVibrationCount()` | None | `Future<VibrationConfig>` | Get vibration configuration |
| `setVibrationCount(VibrationConfig c)` | Configuration | `Future<void>` | Set vibration configuration |

**`VibrationConfig` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `count` | `int` | Vibration count, 0–6; 0 means no vibration |
| `level` | `int` | 0=off, 1=low, 2=medium, 3=high |

##### 3.2.1.13 Get and Set Screen Sleep Mode

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getBrightScreenSleepTime()` | None | `Future<ScheduleToggle>` | Get the sleep-mode screen configuration |
| `setBrightScreenSleepTime(ScheduleToggle c)` | Configuration | `Future<void>` | Set the sleep-mode screen configuration |

**`ScheduleToggle` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `isOpen` | `bool` | Whether enabled |
| `startHour` | `int` | Start hour |
| `startMin` | `int` | Start minute |
| `endHour` | `int` | End hour |
| `endMin` | `int` | End minute |

##### 3.2.1.14 Messages and Calls

###### 3.2.1.14.1 Message Push

| Method | Parameters | Returns | Platform | Description |
|--------|------------|---------|----------|-------------|
| `pushMessage(Map<String, dynamic> msg)` | See below | `Future<void>` | **Android** | App pushes a message to the device display |
| `setNotificationSwitch(Map<String, dynamic> switches)` | See below | `Future<void>` | **iOS** | Set ANCS notification-forwarding switches |
| `getNotificationSwitch()` | None | `Future<Map<String, dynamic>>` | **iOS** | Get notification switches; Android returns `{}` |

**`pushMessage` parameter map:**

| Key | Type | Required | Description |
|-----|------|----------|-------------|
| `appId` | `String` | Yes | App identifier |
| `title` | `String` | Yes | Message title |
| `content` | `String` | Yes | Message content |
| `msgType` | `int` | Optional | Message type |
| `timeMill` | `int` | Optional | Timestamp in milliseconds |

**`setNotificationSwitch` parameter map (key=switch name, value=`bool`):**

| Key | Description | Key | Description |
|-----|-------------|-----|-------------|
| `isCall` | Calls | `isSMS` | SMS |
| `isQQ` | QQ | `isWechat` | WeChat |
| `isWhatsapp` | WhatsApp | `isTwitter` | Twitter |
| `isLinkedin` | LinkedIn | `isInstagram` | Instagram |
| `isFacebook` | Facebook | `isLine` | Line |
| `isEmail` | Email | `isSkype` | Skype |
| `isKakaotalk` | KakaoTalk | `isYoutube` | YouTube |
| `isGmail` | Gmail | `isJLSinaWeiBo` | Sina Weibo |
| `isJLBand` | Band | `isJLTelegram` | Telegram |
| `isJLBetween` | Between | `isJLNavercafe` | Naver Cafe |
| `isJLNetflix` | Netflix | `isMax` | MAX |
| `isVkim` | VK Messenger | `isRuMail` | Mail.ru |
| `isYandexMail` | Yandex Mail | `isYandexTaxi` | Yandex Go |
| `isVkontakte` | VK | `isWildberries` | Wildberries |
| `isOzon` | Ozon | `isMakc` | МАКС |
| `isYandexMarket` | Yandex Market | `isGosuslugi` | Gosuslugi |
| `isYandexFood` | Yandex Food | `isOther` | Other |

###### 3.2.1.14.2 Call Control

| Method / Stream | Parameters | Returns | Platform | Description |
|-----------------|------------|---------|----------|-------------|
| `controlPhone(CallControlAction action)` | `answer` or `reject` | `Future<void>` | **Android** | Send answer/reject state to the device |
| `onCallControl` | — | `Stream<CallControlEvent>` | **Android** | Device-originated answer/reject action |

**`CallControlEvent` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `action` | `CallControlAction?` | `answer` or `reject`; null for an unknown value |
| `rawValue` | `int` | 1 for answer, 2 for reject |

> Only call `controlPhone` and subscribe to `onCallControl` on Android.

###### 3.2.1.14.3 Music Control

On Android, connect the device and call `setVideoHid(3)` to select Music mode. After it succeeds, move the ring upward or downward to select the previous or next track; no additional listener is required.

iOS music control is handled by the system.

##### 3.2.1.15 Get and Set the Dhikr Count Switch

Use this API only when `isRememberSwitch == true`. It enables or disables the Dhikr count feature on the device.

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getMuslimCountEnabled()` | None | `Future<bool>` | Get the Dhikr count switch |
| `setMuslimCountEnabled(bool enabled)` | Enable state | `Future<void>` | Set the Dhikr count switch |

##### 3.2.1.16 Get and Set Heart-Rate/Blood-Oxygen Alerts

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `getHeartRateAlert()` | None | `Future<HeartRateAlertConfig>` | Get heart-rate alerts |
| `setHeartRateAlert(HeartRateAlertConfig config)` | Configuration | `Future<void>` | Set high/low heart-rate alerts |
| `getBloodOxygenAlert()` | None | `Future<BloodOxygenAlertConfig>` | Get blood-oxygen alerts |
| `setBloodOxygenAlert(BloodOxygenAlertConfig config)` | Configuration | `Future<void>` | Set the low blood-oxygen alert |
| `onHealthAlert` | — | `Stream<HealthAlertEvent>` | Device-originated health alerts |

**`HeartRateAlertConfig` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `isOpen` | `bool` | Whether enabled |
| `highThreshold` | `int` | Alert above this value; range 0–254 bpm |
| `lowThreshold` | `int?` | Alert below this value; range 0–254 bpm, or null when low-heart-rate alerts are unsupported |

**`BloodOxygenAlertConfig` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `isOpen` | `bool` | Whether enabled |
| `lowThreshold` | `int` | Alert below this value; range 0–254 |

**`HealthAlertEvent` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `type` | `HealthAlertType` | `highHeartRate`, `lowBloodOxygen`, `lowHeartRate`, or `unknown` |
| `rawType` | `int` | Raw alert type |
| `value` | `int` | Measurement that triggered the alert |

##### 3.2.1.17 Get and Set Screen-On Duration

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getBrightScreenTime()` | None | `Future<int>` | Screen-on duration in seconds |
| `setBrightScreenTime(int timeSecond)` | `timeSecond`: duration in seconds | `Future<void>` | Set screen-on duration |

##### 3.2.1.18 Get and Set Raise-to-Wake Schedule

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getRaiseBrightScreen()` | None | `Future<ScheduleToggle>` | Get raise-to-wake configuration |
| `setRaiseBrightScreen(ScheduleToggle c)` | Configuration | `Future<void>` | Set raise-to-wake configuration |

> See 3.2.1.13 for `ScheduleToggle` fields.

##### 3.2.1.19 Set 12/24-Hour Time Format

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `setTimeFormat(int format)` | `format`: 0=24-hour, 1=12-hour | `Future<void>` | Only effective on devices with a time display |

##### 3.2.1.20 Get and Set Alarm Vibration Count

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getAlarmVibrationDuration()` | None | `Future<int>` | Vibration count, 0–6 |
| `setAlarmVibrationDuration(int duration)` | `duration`: vibration count, 0–6 | `Future<void>` | 0 means no vibration |

##### 3.2.1.21 Touch Event Notifications

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `onTouchEvent` | — | `Stream<TouchEvent>` | Touch, fall, camera, and music-control events |

**`TouchEvent` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `action` | `TouchAction` enum | Action type |
| `rawAction` | `String` | Raw action string |
| `keyType` | `int` | 1=touch key, 2=fall; 0 for camera/music events |
| `touchType` | `int` | 1=single, 2=double, 3=triple, 4=long press, 5=swing; 0 for camera/music events |

**`TouchAction` values:** `singleTap`, `doubleTap`, `tripleTap`, `longPress`, `swing`, `fallDetected`, `cameraTakePicture`, `musicPlay`, `musicPause`, `musicPrev`, `musicNext`, `musicVolumeUp`, `musicVolumeDown`, `unknown`.

> Enable [3.2.1.24 Set Fall Detection](#32124-set-fall-detection) and listen to `onTouchEvent`. A fall event has `keyType == 2` and `action == TouchAction.fallDetected`.

> Camera events are available on both platforms. Music control events are available only on Android.

##### 3.2.1.22 Get and Set Vibration Interval

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getVibrationInterval()` | None | `Future<int>` | Interval between vibrations in ms |
| `setVibrationInterval(int intervalMs)` | `intervalMs`: 100–1000 | `Future<void>` | Set the interval; device default is typically 500 ms |

##### 3.2.1.23 Heart-Rate Calibration

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `startHeartRateCalibration()` | None | `Future<void>` | Start heart-rate calibration |
| `onHeartRateCalibration` | — | `Stream<HeartRateCalibrationResult>` | Calibration progress and result |

**`HeartRateCalibrationResult` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `testMode` | `int` | Calibration type identifier |
| `result` | `int` | 0=calibrating; non-zero=completed result |
| `isCalibrating` | `bool` | `result == 0` |
| `isCompleted` | `bool` | `result != 0` |

##### 3.2.1.24 Set Fall Detection

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getFallDetect()` | None | `Future<bool>` | Get the fall-detection switch |
| `setFallDetect(bool enabled)` | Enable state | `Future<void>` | Set the fall-detection switch |

When enabled, detected falls are emitted through `onTouchEvent` with `action == TouchAction.fallDetected`.

##### 3.2.1.25 Set Count Reminder Interval

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getCountReminderInterval()` | None | `Future<int>` | Get the reminder interval in minutes |
| `setCountReminderInterval(int intervalMinutes)` | 0, 30, 60, 90, or 120 | `Future<void>` | 0=off; other values are the interval |

##### 3.2.1.29 Sedentary Reminder

> Check `menu.isSupportSedentary` first. During the configured period, the device vibrates when continuous sitting exceeds the reminder interval.

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getSedentaryReminder()` | None | `Future<ReminderConfig>` | Query current configuration |
| `setSedentaryReminder(ReminderConfig config)` | See below | `Future<void>` | Set switch, period, and interval |

**`ReminderConfig` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `isOpen` | `bool` | Reminder switch |
| `startHour` / `startMin` | `int` | Period start, 0–23 / 0–59 |
| `endHour` / `endMin` | `int` | Period end, 0–23 / 0–59 |
| `intervalMinutes` | `int` | Reminder interval in minutes |

```dart
final config = await ring.getSedentaryReminder();
debugPrint(config.intervalMinutes.toString());

// Enable, 09:00–18:00, remind after 60 minutes of continuous inactivity
await ring.setSedentaryReminder(ReminderConfig(
  isOpen: true,
  startHour: 9, startMin: 0,
  endHour: 18, endMin: 0,
  intervalMinutes: 60,
));
```

##### 3.2.1.30 Hydration Reminder

> Check `menu.isDrink` first. During the configured period, the device vibrates at the selected interval.

Methods: `getDrinkReminder()` / `setDrinkReminder(ReminderConfig config)`. `ReminderConfig` is shared with 3.2.1.29 (`isOpen` is the drink-reminder switch, `intervalMinutes` the trigger interval).

```dart
final config = await ring.getDrinkReminder();
debugPrint(config.intervalMinutes.toString());

// Enable, 08:00–22:00, every 30 minutes
await ring.setDrinkReminder(ReminderConfig(
  isOpen: true,
  startHour: 8, startMin: 0,
  endHour: 22, endMin: 0,
  intervalMinutes: 30,
));
```

##### 3.2.1.31 Custom Vibration Control

Check `menu.isSupportVibrationControl` after receiving `onFunctionMenu`. Wait for each call to complete before sending another command.

`Future<void> controlVibration({required int mode, required int strength, int groupCount = 0, int frequency = 0, int pause = 0})`

| Parameter | Values |
| --- | --- |
| `mode` | 1–15 pulses for a single burst, or 255 for continuous or repeating vibration |
| `strength` | 1 low, 2 medium, 3 high, or 0 to stop and ignore the pattern |
| `groupCount` | 1–15 pulses per group |
| `frequency` | 1–10 pulses per second within a group |
| `pause` | 1–255 in units of 100 ms between groups |

Leave the last three parameters at zero for a single burst or continuous vibration. To repeat a pattern, set `mode` to 255 and supply all three. Invalid arguments throw `ArgumentError`. Device command failures throw `RwfitException`.

```dart
if (menu.isSupportVibrationControl) {
  await ring.controlVibration(mode: 3, strength: 2);
  // The example sends three medium pulses. Use the following commands separately for continuous vibration, a repeating pattern or stop.
  // await ring.controlVibration(mode: 255, strength: 2);
  // await ring.controlVibration(
  //   mode: 255, strength: 2, groupCount: 3, frequency: 2, pause: 10,
  // );
  // await ring.controlVibration(mode: 255, strength: 0);
}
```

##### 3.2.1.32 Custom Number Display

Capability: `isSupportCustomNumberDisplay`. Available only on devices that support this capability.

`Future<void> showCustomNumber(int number)`

Displays an app-defined number on the device for 3 seconds. Calling again updates the number and restarts the 3-second timer. The app defines what the number means. Pass an integer from 0 to 9999. After a successful call, the app can continue without waiting for the 3-second display period to end. Failures throw `RwfitException`.

```dart
// Call after onFunctionMenu confirms support
if (menu.isSupportCustomNumberDisplay) {
  await ring.showCustomNumber(1234);
}
```

##### 3.2.1.33 Count Recognition and State Changes

Check `menu.isSupportCountControl`. Changing the switch preserves the accumulated count. Read the initial state with `getCountControl()` and listen for changes on `onCountControl`. Live counts still arrive on `onRealtimeData` as `HealthType.muslimCount`.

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

##### 3.2.1.34 Customer Model

Check `menu.isSupportCustomerModel`. Use 1–8 ASCII letters or digits. The value also appears in `FirmwareInfo.customerModel`. This setting changes the business identifier only. Continue to use `FirmwareInfo.deviceClazz` for OTA matching.

- `Future<void> setCustomerModel(String model)`
- `Future<String> getCustomerModel()`

```dart
if (menu.isSupportCustomerModel) {
  await ring.setCustomerModel('MODEL001');
  debugPrint((await ring.getCustomerModel()).toString());
}
```

##### 3.2.1.35 Custom Text and Display Duration

Check `menu.isSupportCustomTextDisplay`. Pass a nonempty string of ASCII letters or digits. The device displays the first five characters. Set `durationSeconds` to 1–255 seconds. The call completes when the device accepts the command. Sending new text restarts the timer.

- `Future<void> showCustomText(String text, int durationSeconds)`

```dart
if (menu.isSupportCustomTextDisplay) {
  await ring.showCustomText('A627', 5);
}
```

##### 3.2.1.36 Device Body Color

Check `menu.isSupportDeviceBodyColor`. Use 0 for unset, 1 for black, 2 for pink, 3 for red, 4 for silver or 5 for gold. In scan results and firmware information, `deviceBodyColor` can be `-1` when unavailable. The setter accepts only 0–5.

- `Future<void> setDeviceBodyColor(int color)`
- `Future<int> getDeviceBodyColor()`

```dart
if (menu.isSupportDeviceBodyColor) {
  await ring.setDeviceBodyColor(4);
  debugPrint((await ring.getDeviceBodyColor()).toString());
}
```

##### 3.2.1.37 Master Vibration Switch

Check `menu.isSupportVibrationSwitch`. Pass `true` to enable vibration or `false` to disable it. For a direct vibration command, see §3.2.1.31.

- `Future<void> setVibrationSwitch(bool enabled)`
- `Future<bool> getVibrationSwitch()`

```dart
if (menu.isSupportVibrationSwitch) {
  await ring.setVibrationSwitch(true);
  debugPrint((await ring.getVibrationSwitch()).toString());
}
```

##### 3.2.1.38 Device Size

Check `menu.isSupportDeviceSize`. Use a size number from 0 to 255. For example, 9 means size 9 and 0 clears the setting. A `deviceSize` of `-1` in scan results or firmware information means unavailable. Do not send that value to the setter.

- `Future<void> setDeviceSize(int size)`
- `Future<int> getDeviceSize()`

```dart
if (menu.isSupportDeviceSize) {
  await ring.setDeviceSize(9);
  debugPrint((await ring.getDeviceSize()).toString());
}
```

##### 3.2.1.39 Vibration Pulse Duration

Check `menu.isSupportVibrationDuration`. Set the length of one pulse to 100–1000 milliseconds. See §3.2.1.22 for the interval between pulses and §3.2.1.20 for the alarm vibration count.

- `Future<void> setVibrationDuration(int durationMs)`
- `Future<int> getVibrationDuration()`

```dart
if (menu.isSupportVibrationDuration) {
  await ring.setVibrationDuration(300);
  debugPrint((await ring.getVibrationDuration()).toString());
}
```

#### 3.2.2 Health Data: Real-Time Measurement and All-Day Monitoring

##### 3.2.2.0 Single Measurement

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `startRealtimeMeasure(RealtimeMetric m)` | `m`: measurement enum | `Future<void>` | Start real-time measurement |
| `stopRealtimeMeasure(RealtimeMetric m)` | `m`: measurement enum | `Future<void>` | Stop real-time measurement |
| `onRealtimeData` | — | `Stream<RealtimeData>` | Real-time measurement data |
| `onRealtimeMeasureComplete` | — | `Stream<RealtimeMeasureResult>` | Both platforms return `isSuccess` and `errorCode` for this measurement. |

For single and composite measurements, `!result.isSuccess && result.errorCode == 9` means the measurement failed because the device was unworn. Ask the user to put it on and retry. Do not infer current wear status from the result.

> ⚠️ **Mutual exclusion:** only one measurement type can be active. Stop the current type before starting another.

A successful `startRealtimeMeasure()` means only that the device accepted the start command. Subscribe to `onRealtimeMeasureComplete` before starting; the event indicates completion:

```dart
final completeSub = ring.onRealtimeMeasureComplete.listen((result) {
  if (!result.isSuccess) debugPrint('errorCode=${result.errorCode}');
});
try {
  await ring.startRealtimeMeasure(RealtimeMetric.hr);
  // To stop early, call await ring.stopRealtimeMeasure(RealtimeMetric.hr).
} catch (_) {
  await completeSub.cancel();
  rethrow;
}
// Keep completeSub in the page state and call completeSub.cancel() on disposal.
```

**`RealtimeMetric` enum:**

| Value | Description |
|-------|-------------|
| `RealtimeMetric.hr` | Heart rate |
| `RealtimeMetric.bloodOxy` | Blood oxygen |
| `RealtimeMetric.hrv` | HRV |
| `RealtimeMetric.pressure` | Stress |
| `RealtimeMetric.bloodSugar` | Blood sugar |
| `RealtimeMetric.bloodPressure` | Blood pressure |
| `RealtimeMetric.temperature` | Body temperature |

For body-temperature measurements, `RealtimeData.value` directly returns degrees
Celsius, for example `36.5`.

**`RealtimeData` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `type` | `HealthType?` | Data type |
| `value` | `double` | Primary value; blood sugar retains decimal precision, body temperature is the actual Celsius value, and other integer-valued measurements use `.0` |
| `diastolic` | `int?` | Diastolic pressure, only for blood-pressure measurements |
| `timestampSec` | `int` | Unix timestamp in seconds |
| `timestampMs` | `int` | **Deprecated compatibility getter**, equal to `timestampSec * 1000`; do not use in new code |

**`HealthType` enum:**

| Value | int value | Description |
|-------|-----------|-------------|
| `HealthType.hr` | 1 | Heart rate |
| `HealthType.bloodOxy` | 3 | Blood oxygen |
| `HealthType.bloodBp` | 4 | Blood pressure |
| `HealthType.pressure` | 8 | Stress |
| `HealthType.bloodSugar` | 9 | Blood sugar |
| `HealthType.muslimCount` | 10 | Real-time Dhikr count |
| `HealthType.temperature` | 11 | Real-time body temperature (°C) |
| `HealthType.hrv` | 13 | HRV |

##### 3.2.2.1 Composite Measurement

Check `menu.isSupportCompositeMeasurement`. Single and composite measurements are mutually exclusive. Subscribe to both streams before starting and finish the active measurement before switching.

| API | Returns | Behavior |
| --- | --- | --- |
| `controlCompositeMeasurement(int type)` | `Future<void>` | 1 starts and waits for device confirmation. 0 stops and waits for the active session to finish. |
| `onCompositeMeasurementData` | `Stream<List<RealtimeData>>` | Each event contains every metric in a single report. |
| `onCompositeMeasurementComplete` | `Stream<RealtimeMeasureResult>` | Each started session emits one completion result with the SDK error code. |

A session may send multiple batches. The device determines the available metrics. Items in a batch share `timestampSec` in Unix seconds. Use `type` to identify each metric. Blood pressure uses `value` for systolic and `diastolic` for diastolic pressure. Wait for completion even after receiving data. A rejected start throws `RwfitException` without a completion event.

```dart
if (menu.isSupportCompositeMeasurement) {
  final data = ring.onCompositeMeasurementData.listen((batch) {
    for (final item in batch) {
      debugPrint('${item.timestampSec} ${item.type} ${item.value} ${item.diastolic}');
    }
  });
  final done = ring.onCompositeMeasurementComplete.listen((result) {
    if (!result.isSuccess && result.errorCode == 9) {
      debugPrint('Put on the device and retry this measurement.');
    }
  });
  try {
    await ring.controlCompositeMeasurement(1);
  } catch (_) {
    await data.cancel();
    await done.cancel();
    rethrow;
  }
  // To stop early, call await ring.controlCompositeMeasurement(0).
  // Keep both subscriptions and call data.cancel() and done.cancel() on disposal.
}
```

##### 3.2.2.2 Configure All-Day Health Monitoring Intervals

Seven all-day health-monitoring types and timed PPG monitoring share `TimedConfig`. Getters return `Future<TimedConfig>` and setters accept `TimedConfig` and return `Future<void>`. This section lists the seven health types; timed PPG is covered in 3.2.5.0.

> [!IMPORTANT]
> Heart-rate and body-temperature intervals support 30 or 60 minutes. Blood oxygen, HRV, stress, blood sugar, and blood pressure use 60 minutes. Timed PPG defaults to 30 minutes; read the current device configuration before changing its switch. All monitoring windows are fixed to `00:00–23:59`; custom windows are not supported.

**`TimedConfig` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `isOpen` | `bool` | Whether enabled |
| `duration` | `int` | Interval in minutes; constraints are listed below |
| `startHour` | `int` | Fixed to 0 |
| `startMin` | `int` | Fixed to 0 |
| `endHour` | `int` | Fixed to 23 |
| `endMin` | `int` | Fixed to 59 |

Use `copyWith(...)` to change the switch or interval while retaining other fields. Keep the start and end fields at the fixed full-day values shown above.

###### 3.2.2.2.1 Get and Set Heart-Rate Monitoring

`getTimedHeartRate()` / `setTimedHeartRate(TimedConfig c)` — all-day heart-rate monitoring; interval must be 30 or 60 minutes.

###### 3.2.2.2.2 Get and Set Blood-Oxygen Monitoring

`getTimedBloodOxygen()` / `setTimedBloodOxygen(TimedConfig c)` — all-day blood-oxygen monitoring; interval is fixed at 60 minutes.

###### 3.2.2.2.3 Get and Set HRV Monitoring

`getTimedHRV()` / `setTimedHRV(TimedConfig c)` — all-day HRV monitoring; interval is fixed at 60 minutes.

###### 3.2.2.2.4 Get and Set Stress Monitoring

`getTimedStress()` / `setTimedStress(TimedConfig c)` — all-day stress monitoring; interval is fixed at 60 minutes.

###### 3.2.2.2.5 Get and Set Blood-Sugar Monitoring

`getTimedBloodSugar()` / `setTimedBloodSugar(TimedConfig c)` — all-day blood-sugar monitoring; interval is fixed at 60 minutes.

###### 3.2.2.2.6 Get and Set Blood-Pressure Monitoring

`getTimedBloodPressure()` / `setTimedBloodPressure(TimedConfig c)` — all-day blood-pressure monitoring; interval is fixed at 60 minutes.

###### 3.2.2.2.7 Get and Set Body-Temperature Monitoring

`getTimedBodyTemperature()` / `setTimedBodyTemperature(TimedConfig c)` — all-day body-temperature monitoring; interval must be 30 or 60 minutes.

##### 3.2.2.3 Synchronize All-Day Health History

Subscribe to the sync events before calling `syncAllHealthData()`. The call returns once synchronization starts. Each `onSyncResult` event contains one data type and may include several days of records. Use `onSyncFinish` to detect completion and `onSyncError` to handle failures.

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `syncAllHealthData()` | None | `Future<void>` | Start full health-data synchronization |
| `removeHealthDataCallback()` | None | `Future<void>` | Stop further health-sync event callbacks |
| `onSyncProgress` | — | `Stream<double>`, value 100 | Completion marker, immediately followed by `onSyncFinish` |
| `onSyncResult` | — | `Stream<SyncResult>` | Synchronized data |
| `onSyncFinish` | — | `Stream<void>` | Synchronization complete |
| `onSyncError` | — | `Stream<Map>` payload `{code}` | Synchronization error |

##### 3.2.2.4 All-Day Health Data Reference

> [!IMPORTANT]
> `time`, `beginTime`, `endTime`, and each detail item's `time` in this section are Unix timestamps in **seconds**. Multiply by `1000` when constructing a Dart `DateTime` from milliseconds.

###### 3.2.2.4.1 Health Callback Overview

**`SyncResult` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `type` | `String` | Data type; see below |
| `data` | `List<Map<String, dynamic>>` | Detailed records for that type |

**`type` values and typical fields in `data`:**

| type | Typical fields | Description |
|------|----------------|-------------|
| `step` | `time`, `date`, `activityDataInterval`, `totalSteps`, `totalCalorie`, `totalDistance`, `items[{time,index,steps,calorie,distance}]` | Steps |
| `sleep` | `time`, `date`, `sleepCategory`, `duration`, `beginTime`, `endTime`, `items[{len,sleepType}]` | Sleep |
| `hr` | `time`, `date`, `items[{time,hr}]` | Heart rate |
| `bo` | `time`, `date`, `items[{time,bloodOxy}]` | Blood oxygen |
| `bp` | `time`, `date`, `items[{time,systolic,diastolic}]` | Blood pressure |
| `hrv` | `time`, `date`, `items[{time,hrv}]` | HRV |
| `pressure` | `time`, `date`, `items[{time,pressure}]` | Stress |
| `bloodSugar` | `time`, `date`, `items[{time,bloodSugar}]` | Blood sugar |
| `temp` | `time`, `date`, `items[{time,temp}]` | Body temperature |
| `muslimCount` | `time`, `date`, `totalCount`, `items[{time,count}]` | Dhikr count |

###### 3.2.2.4.2 Standard Measurement Details

Except for step, sleep, and Dhikr count data, measurement types are grouped by date and contain `time`, `date`, and `items`. Values and units are:

| Data | Value fields | Unit / Conversion |
|------|--------------|-------------------|
| Heart rate | `hr` | bpm |
| Blood pressure | `systolic`, `diastolic` | mmHg; systolic and diastolic pressure |
| Blood oxygen | `bloodOxy` | % |
| Body temperature | `temp` | Actual temperature is `temp / 10` °C; for example, 365 means 36.5 °C |
| Stress | `pressure` | Device stress value; unitless |
| Blood sugar | `bloodSugar` | Actual value as a `double`, retaining decimal precision |
| HRV | `hrv` | ms |

###### 3.2.2.4.3 Step Data

Each `step` date object contains:

| Field | Type | Description |
|-------|------|-------------|
| `time` | `int` | Date Unix timestamp in seconds |
| `date` | `String` | Date in `yyyyMMdd` format |
| `totalSteps` | `int` | Total steps for the day |
| `totalCalorie` | `int` | Total calories in cal |
| `totalDistance` | `int` | Total distance in m |
| `activityDataInterval` | `int` | Detail interval in minutes |
| `items` | `List<Map>` | `{time, index, steps, calorie, distance}`; `time` is Unix seconds |

###### 3.2.2.4.4 Sleep Data

A day may contain multiple sleep records. Read each entry in `SyncResult.data` and use `sleepCategory` to distinguish night sleep from naps. Using the date as a unique key can overwrite records.

| Field | Type | Description |
|-------|------|-------------|
| `time` | `int` | Sleep-record Unix timestamp in seconds |
| `date` | `String` | Date in `yyyyMMdd` format |
| `duration` | `int` | Total sleep duration in minutes |
| `beginTime` / `endTime` | `int` | Sleep/wake Unix timestamps in seconds |
| `sleepCategory` | `int` | Category for the whole record, 0 for night sleep and 1 for a nap |
| `items` | `List<Map>` | `{len, sleepType}`; `len` is in minutes |

Historical `sleepType`: 0=awake, 1=light sleep, 2=deep sleep, 3=REM.

> Real-time sleep data (§3.2.5.3) uses different status values. Keep these separate from historical `sleepType` values.

###### 3.2.2.4.5 Dhikr Count Data

Each `muslimCount` date object contains:

| Field | Type | Description |
|-------|------|-------------|
| `time` | `int` | Date Unix timestamp in seconds |
| `date` | `String` | Date in `yyyyMMdd` format |
| `totalCount` | `int` | Total count for the day |
| `items` | `List<Map>` | `{time, count}`; `time` is Unix seconds |

#### 3.2.3 OTA Upgrade

##### 3.2.3.1 Get Available Firmware

The available firmware list can be retrieved from the following endpoint:

```http
GET https://ruiwo168.com/api/device/getOtaListByModel?model=<deviceClazz>
```

The `model` query parameter corresponds to the `deviceClazz` returned by
`getFirmwareVersion()`. Read the device firmware information first and pass its
actual `deviceClazz` as `model`:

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

Example response:

```json
{
  "code": 0,
  "msg": "Success",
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

Only the following fields in `data` are required for the OTA workflow. Other
fields can be ignored:

| Field | Type | Description |
|-------|------|-------------|
| `deviceModel` | `String` | Device model supported by the firmware; it must exactly match the `deviceClazz` returned by `getFirmwareVersion()` |
| `toVersion` | `String` | Version of the firmware package referenced by `downloadUrl`; upgrade only when it is newer than the device's current version |
| `size` | `int` | Firmware file size in bytes |
| `downloadUrl` | `String` | Firmware file download URL |

The device's current firmware version is the `deviceNo` returned by
`getFirmwareVersion()`, and the target version is the `toVersion` returned by
the endpoint. Compare them before downloading or starting OTA, and proceed only
when `toVersion` is newer than `deviceNo`. Do not upgrade to the same or an older
version. For versions in `X.Y.Z` format, compare each segment numerically rather
than comparing the raw strings (for example, `2.10.0` is newer than `2.9.0`). If
a version does not follow the expected format or cannot be compared, stop the
upgrade and verify the version information.

If the customer manages firmware upgrades on their own server, they can download
the corresponding `.bin` package from `downloadUrl`, store it on their server,
and maintain the mapping between `deviceModel`, `toVersion`, and the firmware
package. `toVersion` is the version of that firmware package.

Download the firmware from `downloadUrl` to the app's local storage, then pass
the local file path to `ringOta(path)`. Before starting OTA, verify again that
`deviceModel` exactly matches the device's `deviceClazz`.

##### 3.2.3.2 Start and Monitor OTA

> [!CAUTION]
> Use only firmware provided by the endpoint above. First call `getFirmwareVersion()` and confirm that its non-empty `deviceClazz` exactly matches the non-empty `deviceModel` returned by the endpoint, and that `toVersion` is newer than the device's current `deviceNo`. Do not upgrade if the models differ, the target version is not newer, or the versions cannot be compared; an incompatible upgrade may make the device unusable.

The app performs version comparison when selecting firmware. The following
example only demonstrates model validation and starting OTA.

```dart
final firmware = await ring.getFirmwareVersion();
const otaDeviceModel = '<deviceModel returned by the endpoint>';
const otaPath = '<local path to the downloaded .bin firmware file>';
if (firmware.deviceClazz.isEmpty ||
    otaDeviceModel.isEmpty ||
    firmware.deviceClazz != otaDeviceModel) {
  throw StateError(
    'OTA model mismatch: device=${firmware.deviceClazz}, '
    'firmware=$otaDeviceModel',
  );
}
await ring.ringOta(otaPath);
```

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `ringOta(String path)` | Local firmware-file path | `Future<void>` | Returns when the OTA task is accepted, not when the upgrade completes |
| `onOtaProgress` | — | `Stream<double>` 0.0–1.0 | OTA progress |
| `onOtaFinish` | — | `Stream<OtaResult>` | OTA completion |

OTA progress ranges from `0.0` to `1.0`.

**`OtaResult` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `success` | `bool` | Whether the upgrade succeeded |
| `code` | `int?` | Error code, present only on failure |

#### 3.2.4 Multi-Sport Workout

Enable this feature only when `FunctionMenu.supportsWorkout == true`. Query device state before starting a new workout to avoid replacing one already in progress. Disconnecting or closing the app does not stop the workout on the device. A workout must exceed two minutes before the device saves a history report.

##### 3.2.4.1 Get Device Workout State

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getWorkoutState()` | None | `Future<WorkoutState>` | Get the current sport type and control state |

**`WorkoutState` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `sportType` | `int` | Current sport type |
| `controlType` | `WorkoutControlType` | Current control state |
| `isRunning` | `bool` | Whether a workout is active |

##### 3.2.4.2 Control a Device Workout

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `controlWorkout(int sportType, WorkoutControlType type)` | `sportType`: 7–161; start/resume/pause/end | `Future<void>` | Control workout state; throws `RwfitException` on failure |

**`WorkoutControlType` enum:**

| Value | int value | Description |
|-------|-----------|-------------|
| `WorkoutControlType.start` | `0x01` | Start |
| `WorkoutControlType.resume` | `0x02` | Resume |
| `WorkoutControlType.pause` | `0x03` | Pause |
| `WorkoutControlType.end` | `0x04` | End |
| `WorkoutControlType.unknown` | `-1` | Unrecognized; must not be sent as a control parameter |

##### 3.2.4.3 Enable or Disable Real-Time Workout Data

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `setWorkoutRealtimeEnabled(bool enabled)` | Enable state | `Future<void>` | Enable on workout-page entry and disable on exit; a successful call means the device has confirmed the change; failures throw `RwfitException` |
| `onWorkoutRealtimeData` | — | `Stream<WorkoutRealtimeData>` | Real-time workout statistics |

After connecting the device, subscribe to `onWorkoutRealtimeData`, then call `setWorkoutRealtimeEnabled(true)` to enable real-time data. When leaving the workout page, call `setWorkoutRealtimeEnabled(false)` and cancel the subscription.

**`WorkoutRealtimeData` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `duration` | `int` | Workout duration in seconds |
| `steps` | `int` | Step count |
| `distance` | `int` | Distance in m |
| `calorie` | `int` | Energy in cal, divide by 1000 for kcal |
| `heartRate` | `int` | Real-time heart rate |
| `dataType` | `WorkoutDataType` | Always `appWorkoutData` |
| `rawDataType` | `int` | Always `0x0223` |

**`WorkoutDataType` enum:**

| Value | int value | Description |
|-------|-----------|-------------|
| `WorkoutDataType.appWorkoutData` | `0x0223` | Real-time workout data |
| `WorkoutDataType.enterOrExitWorkout` | `0x0274` | Compatibility value; current Flutter events do not return it |
| `WorkoutDataType.unknown` | `-1` | Unrecognized type |

##### 3.2.4.4 Get Workout Reports

| Method | Parameters | Returns | Description |
|--------|------------|---------|-------------|
| `getWorkoutReports()` | None | `Future<List<WorkoutReport>>` | Synchronize saved workout reports |

> [!IMPORTANT]
> Workout reports are **deleted from the device after being read**: each successful fetch clears
> that batch, so persist the data yourself; subsequent fetches return an empty list. An empty list
> (not an error) is also returned when the device has no stored reports or an occasional malformed
> frame occurs.

**`WorkoutReport` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `startTime` / `endTime` | `int` | Start/end Unix timestamps in seconds |
| `date` | `String` | Date in `yyyyMMdd` format |
| `sportType` | `int` | Sport type |
| `duration` | `int` | Duration in seconds |
| `step` / `distance` / `calorie` | `int` | Steps / distance in m / energy in cal, divide by 1000 for kcal |
| `height` / `pressure` | `int` | Height / air pressure |
| `cadence` / `speed` / `pace` | `int` / `double` / `int` | Cadence / speed in m/h / pace |
| `averageHeartRate` | `int` | Average heart rate |
| `maxHeartRate` / `minHeartRate` | `int` | Maximum/minimum heart rate |
| `maxCadence` / `minCadence` | `int` | Maximum/minimum cadence |
| `maxPace` / `minPace` | `int` | Maximum/minimum pace |
| `heartRateCount` | `int` | Number of heart-rate samples |
| `viewType` | `int` | Workout data display type |
| `heartRateItems` | `List<WorkoutValueItem>` | Heart-rate details |
| `pacePerKmItems` | `List<WorkoutValueItem>` | Per-kilometer pace details |

`WorkoutValueItem` contains two `int` fields: `index` and `value`.

**Multi-sport example:**

```dart
final ring = RwfitBle.instance;

final sub = ring.onWorkoutRealtimeData.listen((data) {
  print('${data.duration}s, ${data.steps} steps, HR=${data.heartRate}');
});
await ring.setWorkoutRealtimeEnabled(true);

final state = await ring.getWorkoutState();
final sportType = state.isRunning ? state.sportType : 7; // 7=running
if (!state.isRunning) {
  await ring.controlWorkout(sportType, WorkoutControlType.start);
}
```

When the user taps **Stop**, use the same `sportType` and subscription from above.

```dart
await ring.controlWorkout(sportType, WorkoutControlType.end);
await ring.setWorkoutRealtimeEnabled(false);
await sub.cancel();

final reports = await ring.getWorkoutReports();
debugPrint(reports.length.toString());
```

#### 3.2.5 Raw Sensor Data (Custom Feature)

Use `onFunctionMenu` to check whether the device supports the required data type. See [3.1.6 Device Capability Table](#316-device-capability-table).

`SensorRawSelection` defines the valid sensor combinations:

| Enum | Value | Collection Combination |
|------|-------|------------------------|
| `acc` | 1 | ACC |
| `ppgGreen` | 2 | Green PPG |
| `ppgGreenAndAcc` | 3 | Green PPG + ACC |
| `ppgRed` | 4 | Red PPG |
| `ppgRedAndAcc` | 5 | Red PPG + ACC |
| `ppgGreenAndIr` | 10 | Green PPG + IR |
| `ppgGreenAccAndIr` | 11 | Green PPG + ACC + IR |
| `ppgRedAndIr` | 12 | Red PPG + IR |
| `ppgRedAccAndIr` | 13 | Red PPG + ACC + IR |

> Green and red PPG cannot be collected together, and IR cannot start alone. Selection values differ from returned data-type values; do not construct bit fields in app code. Use the enum directly.

##### 3.2.5.0 Timed PPG Monitoring

`getTimedPPG()` / `setTimedPPG(TimedConfig c)` — timed PPG monitoring; default interval is 30 minutes and the time range is fixed to `00:00–23:59`.

> [!IMPORTANT]
> The device retains only the latest timed PPG raw dataset. A subsequent measurement may overwrite unsynchronized data. Each completed measurement produces an `onSensorRawStopped` event; call `getSensorRawHistory()` promptly and persist the returned data.

##### 3.2.5.1 Start and Stop Raw Sensor Collection

| Method / Stream | Parameters | Returns | Description |
|-----------------|------------|---------|-------------|
| `controlSensorRaw(bool enabled, SensorRawSelection selection)` | `enabled`: enable state; `selection`: valid collection combination | `Future<void>` | Control raw-data collection |
| `onSensorRawData` | — | `Stream<SensorRawPacket>` | Device-originated raw-data packets |
| `onSensorRawStopped` | — | `Stream<SensorRawStoppedEvent>` | Device stopped collection; `reason` is the stop reason, and 0 means no reason was provided |

When leaving the collection page, call `controlSensorRaw(false, selection)` with the same `selection`.

##### 3.2.5.2 Get Historical Raw Data

`getSensorRawHistory()` returns `Future<List<SensorRawPacket>>`. Each historical packet contains a data type, packet sequence, and sample array.

**`SensorRawPacket` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `type` | `SensorRawDataType` | Parsed data type |
| `rawType` | `int` | Raw type for forward compatibility |
| `sequence` | `int?` | Historical packet sequence; usually null for real-time packets |
| `timestampSec` | `int?` | Unix seconds; present only when supplied by the device |
| `ppg` | `List<int>` | Green PPG, int32 |
| `acc` | `List<AccRawSample>` | Three-axis ACC; each item contains int16 `x`, `y`, and `z` |
| `ppgRed` | `List<int>` | Red PPG, int32 |
| `ir` | `List<int>` | IR, int32 |
| `sleep` | `List<SleepRawSample>` | Real-time sleep state; each item contains `timestampSec` and `mode` |

**`SensorRawDataType`:** `timestamp(0)`, `ppg(1)`, `acc(2)`, `ppgRed(3)`, `ir(4)`, `sleep(5)`, `unknown(-1)`.

> The device typically stores up to approximately one minute of raw test data.

##### 3.2.5.3 Real-Time Sleep-State Push

On devices that support this feature, sleep packets are pushed automatically through `onSensorRawData`; do not call `controlSensorRaw()`. When `packet.type == SensorRawDataType.sleep`, read `packet.sleep`.

| `SleepRawSample.mode` | Description |
|-----------------------|-------------|
| 17 | Sleep started |
| 34 | Sleep ended |
| 1 | Deep sleep |
| 2 | Light sleep |
| 3 | Awake |
| 4 | REM |

Keep real-time sleep status values separate from historical `sleepType` values (§3.2.2.4.4).

##### 3.2.5.4 PPG Sample Rate

Check `menu.isSupportPpgSampleRate`. Use a firmware-supported rate from 0 to 1000 Hz. Setting the sample rate does not start collection. For the scheduled monitoring interval, see §3.2.5.0.

- `Future<void> setPpgSampleRate(int sampleRate)`
- `Future<int> getPpgSampleRate()`

```dart
if (menu.isSupportPpgSampleRate) {
  await ring.setPpgSampleRate(100);
  debugPrint((await ring.getPpgSampleRate()).toString());
}
```

#### 3.2.6 AI Recording

> Use these APIs only on rings with a microphone and `menu.isSupportRecording == true`.

##### 3.2.6.1 Start or Stop Recording

Call `recordControl(true)` to start recording on the ring or `recordControl(false)` to stop. The returned `Future<int>` gives the new state (`0x01` for recording, `0x00` for idle).

```dart
final status = await ring.recordControl(true);
debugPrint(status == 0x01 ? 'Recording' : 'Idle');
```

##### 3.2.6.2 Check Recording Status

After connecting, call `getRecordStatus()` to check the current state and available storage. Subscribe to `onRecordStatus` to receive changes made on the ring. If a query fails, check the state again before starting or stopping a recording.

| API | Return type |
| --- | --- |
| `getRecordStatus()` | `Future<RecordStatus>` |
| `onRecordStatus` | `Stream<RecordStatus>` |

**`RecordStatus` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `status` | `int` | 0x01 recording; 0x00 idle |
| `recording` | `bool` | Whether currently recording |
| `startTime` | `int` | Unix timestamp in seconds when recording started. Valid only while recording. |
| `duration` | `int` | Elapsed time in seconds. Valid only while recording. |
| `totalCapacity` | `int` | Total recording-storage capacity, **bytes** |
| `remainingCapacity` | `int` | Remaining recording-storage capacity, **bytes** |

```dart
final status = await ring.getRecordStatus();
if (status.recording) {
  debugPrint('recording, ${status.duration}s elapsed, '
      '${status.remainingCapacity}/${status.totalCapacity} B left');
}
```

##### 3.2.6.3 Get the Recording File List

Call `getRecordFileList()` to retrieve all recordings on the ring as a `List<RecordFileItem>`.

**`RecordFileItem` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `fileId` | `int` | File ID for downloading (§3.2.6.4) or deleting (§3.2.6.6) a recording |
| `fileSize` | `int` | File size on the device, **bytes** |
| `duration` | `int` | Recording duration, **seconds** |
| `timestamp` | `int` | Recording time, Unix timestamp in **seconds** |

```dart
final files = await ring.getRecordFileList();
for (final f in files) {
  debugPrint('fileId=${f.fileId} ${f.duration}s ${f.fileSize}B');
}
```

##### 3.2.6.4 Download a Recording File

> Download one recording at a time by file ID. On success, use the returned absolute path to open the local Ogg Opus (`.opus`) file. Restart failed downloads from the beginning.

Method: `Future<String> transferRecordFile(int fileId)` — `fileId` comes from
`getRecordFileList()`.
Progress and failures: `Stream<RecordFileTransfer> get onRecordTransfer`.

**`RecordFileTransfer` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `fileType` | `int` | 0x01: recording |
| `duration` | `int` | Recording duration, seconds |
| `timestamp` | `int` | Recording time, Unix timestamp in seconds |
| `fileId` | `int` | File ID |
| `format` | `int` | 0x02: OPUS |
| `fileSize` | `int` | File size on the ring in bytes. The downloaded Ogg file may have a different size. |
| `received` | `int` | Number of bytes received from the ring |
| `progress` | `double` | Transfer progress 0–1 |
| `complete` | `bool` | Whether the transfer finished |
| `completedAt` | `int` | Completion timestamp, seconds |
| `filePath` | `String?` | Local Ogg Opus file path when `complete == true` |
| `errorCode` | `int?` | Error code on failure; null otherwise |

```dart
final sub = ring.onRecordTransfer.listen((e) {
  debugPrint('download ${e.fileId}: ${(e.progress * 100).toStringAsFixed(0)}%');
  if (e.errorCode != null) debugPrint('download failed: ${e.errorCode}');
});
try {
  final path = await ring.transferRecordFile(fileId);
  debugPrint(path);
} finally {
  await sub.cancel();
}
```

##### 3.2.6.5 Get the Local Recording List

Call `getLocalRecordFileList()` to list recordings saved on the phone, sorted by last modification time, newest first.

**`LocalRecordFile` fields:**

| Field | Type | Description |
|-------|------|-------------|
| `name` | `String` | File name, format `{fileId}_{duration}_{downloadAt}.opus` |
| `path` | `String` | Absolute file path |
| `fileSize` | `int` | Local file size, bytes (the converted Ogg file) |
| `lastModified` | `int` | Last-modified time, **milliseconds** |
| `fileId` | `int?` | File ID parsed from the name; null when parsing fails |
| `duration` | `int?` | Duration in seconds parsed from the name; null when parsing fails |

```dart
final local = await ring.getLocalRecordFileList();
for (final file in local) {
  debugPrint(file.name);
}
```

##### 3.2.6.6 Delete a Recording File

Pass a `fileId` from `getRecordFileList()` to `deleteRecordFile(fileId)` to delete one recording from the ring. A return value of `0x00` indicates success.

Deletion is irreversible. Ask the user to confirm, especially for files that have not been downloaded.

```dart
// Call only after the user confirms in the UI
final result = await ring.deleteRecordFile(fileId); // 0x00 = success
debugPrint(result.toString());
```

##### 3.2.6.7 Format the Recording Storage

**Formatting permanently deletes all recordings on the ring.** Ask for confirmation before calling `formatRecordStorage()`. A return value of `0x00` indicates success.

```dart
// Call only after the user confirms in the UI
final result = await ring.formatRecordStorage();
debugPrint(result.toString());
```

##### 3.2.6.8 Recording Playback and Format Conversion

Downloaded `.opus` files use the Ogg Opus format. Play them with a player that supports this format.

`Future<String> convertOggToWav(String path)` remains available for existing integrations. `path` is a local recording file path:

| Platform | Behavior |
|----------|----------|
| Android | Returns the input path unchanged; no conversion is performed |
| iOS | Conversion is unsupported. A non-empty path results in `RwfitException` with `code == -2`. Use an Ogg Opus compatible player directly |


---

## 4. Appendix

### 4.1 Error Handling

Catch `RwfitException` and read `code` and `message` when a command fails. For invalid arguments, handle `ArgumentError` or its subclass `RangeError`.

```dart
try {
  await ring.getPower();
} on RwfitException catch (e) {
  print('Error code: ${e.code}, message: ${e.message}');
}
```

After a measurement starts, check `isSuccess` and `errorCode` in the completion event. See §3.2.2.0 and §3.2.2.1.

### 4.2 Key Constraints

| Constraint | Description |
|------------|-------------|
| **Ready signal** | After connecting, **wait for `onFunctionMenu`** before sending commands; `connected` is earlier than ready |
| **Measurement exclusivity** | Before switching, wait for completion or stop the active session with `stopRealtimeMeasure(...)` for a single measurement or `controlCompositeMeasurement(0)` for a composite measurement |
| **Alarm full replacement** | Even one change requires `getAlarm → copyWith → setAlarm` with the complete list |
| **Feature availability** | Use the flags from `onFunctionMenu` to disable or hide unsupported controls |
| **Android 12+ permissions** | Request `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT` at runtime |
| **iOS device identifier** | Associate devices by `uuid`, not MAC; call `iosSetBindedStatus(true)` before reconnecting |
| **Stream subscription cleanup** | Cancel all stream subscriptions when the page is disposed to avoid duplicate events |
| **Platform-specific methods** | Check the current platform before calling a platform-specific method |

### 4.3 Reconnection and Device Persistence

Recommended flow (see `example/lib/device_store.dart`):

1. When `onFunctionMenu` indicates ready, save `{name, mac, uuid}` locally and call `iosSetBindedStatus(true)`.
2. On the next launch, load the saved device and call `reconnect(savedDevice)`.
3. To switch devices, call `await ring.unbind()`. On success, clear the saved device, capability table and last sync time before scanning. If the call fails, keep the existing binding.
4. To disconnect temporarily, call `await ring.disconnect()` and keep the saved binding for reconnection.

```dart
import 'dart:io';

final saved = await DeviceStore.load();
if (saved != null) {
  if (Platform.isIOS) {
    await ring.iosSetBindedStatus(true);
  }
  await ring.reconnect(saved);
}
```

### 4.4 Full Usage Example

```dart
import 'dart:async';

import 'package:rwfit_ble/rwfit_ble.dart';

Future<void> connectAndRead() async {
  final ring = RwfitBle.instance;
  await ring.init();

  // Select the first result for brevity. A production app should let the user
  // select a device.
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
  print('Battery: $power%');

  if (menu.raw['isHr'] != true) return;
  // All-day heart rate supports only 30- or 60-minute intervals and always
  // uses the full-day time range.
  final hr = await ring.getTimedHeartRate();
  await ring.setTimedHeartRate(hr.copyWith(isOpen: true, duration: 30));

  final realtimeSub = ring.onRealtimeData.listen((d) {
    if (d.type == HealthType.hr) print('Heart rate: ${d.value}');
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

## Flutter Plugin Revision History

**v0.1.0_20261212** (2026.12.14)

- Updated the Android and iOS SDKs to `261212`
- Added custom vibration, count recognition, text display and composite measurements. See [3.1.6 Device Capability Table](#316-device-capability-table) for the new flags
- Added device attributes to scan results and device information. Sleep records now distinguish nighttime sleep from naps
- Corrected calorie values in Android live workout data and workout reports

**v0.0.10_20261012** (2026.10.12)

- Updated native SDKs to Android `RW_SDK_V2_20261012` and iOS `RW_SDK_V2_261012`
- Added `getMacAddress()` to obtain the device MAC address on Android and iOS
- Added `showCustomNumber()` and the `isSupportCustomNumberDisplay` capability, with a test entry on the Demo device page

**v0.0.9_20260922** (2026.09.22)

- Fixed `getWorkoutReports()` returning error 201 when the device has no stored workout reports; an empty list is now returned, matching iOS behavior
- Added recording controls, status updates, file management, downloads and storage formatting
- Added sedentary reminder get/set (3.2.1.29)
- Added hydration reminder get/set (3.2.1.30)
- Upgraded native SDKs to the 260922 release (Android `RW_SDK_V2_20260922`, iOS `RW_SDK_V2_260922`); minimum iOS requirement raised to iOS 15

**v0.0.8_20260920** (2026.09.20)

- Fixed calls hanging when enabling or disabling real-time workout data
- Updated the Android SDK to `RW_SDK_V2.0.0_20260920`, with Android 7.0 (API 24) as the minimum supported version
- Adapted workout report speed handling to the updated Android SDK

**v0.0.7_20260902** (2026.09.02)

- Added support for building and running the app in iOS Simulator

**v0.0.5_20260815** (2026.08.15)

- Added real-time prayer-count reporting
- Added single real-time body-temperature measurement and normalized Android/iOS values to degrees Celsius

**v0.0.4_20260806** (2026.08.06)

- Fixed `pubspec.yaml` comment parsing failures affecting GitHub dependencies in some environments
- Added Chinese/English switching to the demo and refreshed the bilingual integration guides
- Updated native SDK version guidance and public release contents

**v0.0.3_20260731** (2026.07.31)

- Aligned Android/iOS capability keys, events, and error semantics
- Added timed monitoring, health alerts, device controls, and raw sensor data features
- Added real-time measurement completion events and refined health sync and connection-state handling
- Added capability-based gating and related feature pages to the demo
- Documented timed PPG single-dataset retention and prompt synchronization requirements

**v0.0.2_20260729** (2026.07.29)

- Added multi-sport state queries, workout controls, real-time workout data, and history reports
- Added workout type selection and real-time workout example pages
- Standardized real-time health timestamps as Unix seconds with `timestampSec`, while retaining the compatible `timestampMs` getter

---

## Contact and Technical Support

developer@dhouse88.com
