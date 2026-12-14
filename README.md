# RWFit Flutter Plugin

A cross-platform Flutter BLE plugin for RWFit smart rings. It bridges the RWFit
native SDK and supports Android and iOS.

## Features

- Device scanning, connection, reconnection, and unbinding
- Health data synchronization, including night sleep and naps
- Single and composite real-time measurements
- Capability-aware device settings
- Workout tracking and real-time workout data
- Raw PPG data collection and history retrieval
- Firmware upgrades using a local firmware path

## Example

The example app demonstrates the plugin's primary workflows and supports both
English and Chinese. Use the language switch in the upper-right corner to change
the display language.

<p align="center">
  <img src=".github/assets/demo-home.PNG" alt="RWFit Flutter example home page on iOS" width="360">
  <img src=".github/assets/demo-device.PNG" alt="RWFit Flutter example device page on iOS" width="360">
</p>

## Installation

Plugin `0.1.0` bundles the 261212 SDKs for Android and iOS. Add the
following dependency to your app's `pubspec.yaml`.

```yaml
dependencies:
  rwfit_ble:
    git:
      url: https://github.com/RWFitSDK/RW_flutter_plugin.git
      ref: v0.1.0
```

Then fetch the dependency:

```shell
flutter pub get
```

## Documentation

- [Integration Guide (English)](doc/integration_guide_en.md)
- [集成文档（中文）](doc/integration_guide_zh.md)

## Native SDK Version

This checkout includes Android SDK `RW_SDK_V2_20261212` and iOS SDK
`RW_SDK_V2_261212`. The iOS SDK is bundled as an XCFramework with device
and simulator slices. Simulator builds are supported, but BLE scanning and
device communication still require a physical iOS device.

## License

MIT License
