package com.rwfit.rwfit_ble;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;

import androidx.annotation.NonNull;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.example.blesdk.DHBleSdk;
import com.example.blesdk.bean.function.*;
import com.example.blesdk.bean.sync.*;
import com.example.blesdk.ble.ScanBleService;
import com.example.blesdk.ble.bean.BleDevice;
import com.example.blesdk.blering.DevicePushType;
import com.example.blesdk.blering.HealthDataType;
import com.example.blesdk.blering.HealthMonitorType;
import com.example.blesdk.blering.OnDevicePushListener;
import com.example.blesdk.blering.PushData;
import com.example.blesdk.callback.OnFileTransferCallback;
import com.example.blesdk.callback.data.*;
import com.example.blesdk.callback.status.*;
import com.example.blesdk.utils.BlueToothUtils;
import com.example.blesdk.utils.BleActivityMode;
import com.example.blesdk.utils.Constants;
import com.example.blesdk.utils.OpusBinConverter;
import com.example.blesdk.utils.WorkoutControlType;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.embedding.engine.plugins.activity.ActivityAware;
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.MethodChannel.MethodCallHandler;
import io.flutter.plugin.common.MethodChannel.Result;

/**
 * RWFIT 智能戒指 BLE 插件（Android）。
 * 从 uni 版 RWFitBleModule 移植：方法体几乎原样搬运，仅替换"入参来源"与"结果回传"两层外壳，
 * 并把 FastJSON 对象经 {@link #toCodecSafe} 转成 Map/List 后再回传（StandardMessageCodec 不认 FastJSON）。
 */
public class RwfitBlePlugin implements FlutterPlugin, MethodCallHandler,
        EventChannel.StreamHandler, ActivityAware {

    private static final String TAG = "RwfitBlePlugin";
    private static final String PLUGIN_VERSION = "0.1.0";
    // BLE_KEY_IDENTITY（混淆 AAR 不对外暴露 BleKey）。
    private static final int UNBIND_COMMAND_ID = 0x0301;

    private MethodChannel methodChannel;
    private EventChannel eventChannel;
    private EventChannel.EventSink eventSink;
    private Activity activity;
    private Context applicationContext;
    private final Handler main = new Handler(Looper.getMainLooper());

    // 录音：下载文件落盘用单线程执行器；fileId → 点击下载时刻(秒)，落盘文件名第三段用
    private ExecutorService recordFileExecutor;
    // 主线程 put、IO 线程 remove，用 ConcurrentHashMap 保证并发安全
    private final Map<Long, Long> recordDownloadStartAt = new ConcurrentHashMap<>();

    // 实时测量会话状态：SDK 回调线程与主线程都会读写，用 volatile 保证可见性。
    // starting（开始指令已下发、ACK 未回）或 active（ACK 已回、测量中）都视为"有会话"，
    // 停止请求一律等会话真正结束（onFinished）才回复；多个停止请求共同等待，结束时一起兑现。
    private volatile boolean measureSessionStarting = false;
    private volatile boolean measureSessionActive = false;
    private final List<Reply> pendingStopReplies = new ArrayList<>();
    private CompositeSession compositeSession;

    // 长期订阅引用（切换/重设时先 dispose 旧的，避免事件叠加）
    private SportDataPushCallback workoutRealtimeCallback;
    private TakePhotoCallback takePhotoEventCallback;
    private MusicPushSettingCallback musicControlEventCallback;
    private CallRemindCallback callControlEventCallback;
    private HrBoActualReminderCallback healthAlertEventCallback;
    // SDK 2.260922 起触摸/HID 等 0x21 主动推送统一走 OnDevicePushListener（TouchEventCallback 已删除）
    private OnDevicePushListener devicePushListener;
    private FactoryTestCallback factoryTestCallback;
    private SensorRawDataCallback sensorRawDataCallback;
    private SensorRawControlCallback sensorRawControlCallback;

    private RWFitCallbackManager cb() {
        RWFitCallbackManager m = RWFitCallbackManager.getInstance();
        m.setSink(eventSink);
        m.setPlugin(this);
        return m;
    }

    // ==================== FlutterPlugin ====================

    @Override
    public void onAttachedToEngine(@NonNull FlutterPluginBinding binding) {
        applicationContext = binding.getApplicationContext();
        // 录音文件落盘/Ogg 封装走专用单线程，避免阻塞 BLE 数据线程
        recordFileExecutor = Executors.newSingleThreadExecutor();
        methodChannel = new MethodChannel(binding.getBinaryMessenger(), "rwfit_ble/methods");
        methodChannel.setMethodCallHandler(this);
        eventChannel = new EventChannel(binding.getBinaryMessenger(), "rwfit_ble/events");
        eventChannel.setStreamHandler(this);
    }

    @Override
    public void onDetachedFromEngine(@NonNull FlutterPluginBinding binding) {
        if (recordFileExecutor != null) {
            recordFileExecutor.shutdownNow();
            recordFileExecutor = null;
        }
        applicationContext = null;
        disposePersistentCallbacks();
        methodChannel.setMethodCallHandler(null);
        eventChannel.setStreamHandler(null);
    }

    // ==================== EventChannel.StreamHandler ====================

    @Override
    public void onListen(Object args, EventChannel.EventSink sink) {
        eventSink = sink;
        RWFitCallbackManager.getInstance().setSink(sink);
    }

    @Override
    public void onCancel(Object args) {
        eventSink = null;
        RWFitCallbackManager.getInstance().setSink(null);
    }

    // ==================== ActivityAware ====================

    @Override
    public void onAttachedToActivity(@NonNull ActivityPluginBinding binding) {
        activity = binding.getActivity();
    }

    @Override
    public void onReattachedToActivityForConfigChanges(@NonNull ActivityPluginBinding binding) {
        activity = binding.getActivity();
    }

    @Override
    public void onDetachedFromActivityForConfigChanges() {
        activity = null;
    }

    @Override
    public void onDetachedFromActivity() {
        activity = null;
    }

    // ==================== 方法分发 ====================

    @Override
    public void onMethodCall(@NonNull MethodCall call, @NonNull Result raw) {
        // 所有 result 回调必须在主线程；SDK 回调多在子线程，统一包一层
        final Reply result = new Reply(raw, main);
        try {
            switch (call.method) {
                case "initSDK": initSDK(result); break;
                case "getSDKVersion": {
                    Map<String, Object> r = success();
                    r.put("version", DHBleSdk.INSTANCE.getSDKVersion());
                    result.success(r);
                    break;
                }
                case "getPluginVersion": {
                    Map<String, Object> r = success();
                    r.put("pluginVersion", PLUGIN_VERSION + "_" + DHBleSdk.INSTANCE.getSDKVersion());
                    result.success(r);
                    break;
                }
                case "isBleConnected": {
                    Map<String, Object> r = success();
                    r.put("connected", DHBleSdk.INSTANCE.isBleConnected());
                    result.success(r);
                    break;
                }
                case "startScan": {
                    // Flutter 扫描只返回 SDK 支持的设备；false 表示普通界面扫描，
                    // 不能把对外参数误传成原生的 isAutoConnect。
                    ScanBleService.getService().startScan(false, null);
                    result.success(success());
                    break;
                }
                case "stopScan":
                    ScanBleService.getService().stopScan();
                    result.success(success());
                    break;
                case "connectDevice":
                case "reconnectDevice": {
                    if (connectDevice(call, result)) {
                        result.success(success());
                    }
                    break;
                }
                case "disconnect":
                    endCompositeOnDisconnect();
                    cb().clearConnectedMac();
                    DHBleSdk.INSTANCE.disconnect();
                    result.success(success());
                    break;
                case "iOSSetBindedStatus": // Android 无副作用
                    result.success(success());
                    break;
                case "setCountControl":
                    DHBleSdk.INSTANCE.setCountControl(b(call, "armed"), commandCallback(result, call.method));
                    break;
                case "getCountControl":
                    DHBleSdk.INSTANCE.getCountControl(new CountControlCallback() {
                        @Override public void onSuccess() {}
                        @Override public void onFail(int code) { result.error(code, "getCountControl failed"); }
                        @Override public void onResult(Boolean value) {
                            replyValue(result, "armed", value);
                        }
                    });
                    break;
                case "setPpgSampleRate":
                    DHBleSdk.INSTANCE.setPpgSampleRate(i(call, "sampleRate"), commandCallback(result, call.method));
                    break;
                case "getPpgSampleRate":
                    DHBleSdk.INSTANCE.getPpgSampleRate(new PpgSampleRateCallback() {
                        @Override public void onSuccess() {}
                        @Override public void onFail(int code) { result.error(code, "getPpgSampleRate failed"); }
                        @Override public void onResult(Integer value) {
                            replyValue(result, "sampleRate", value);
                        }
                    });
                    break;
                case "setCustomerModel":
                    DHBleSdk.INSTANCE.setCustomerModel(s(call, "model"), commandCallback(result, call.method));
                    break;
                case "getCustomerModel":
                    DHBleSdk.INSTANCE.getCustomerModel(new CustomerModelCallback() {
                        @Override public void onSuccess() {}
                        @Override public void onFail(int code) { result.error(code, "getCustomerModel failed"); }
                        @Override public void onResult(String value) {
                            replyValue(result, "model", value);
                        }
                    });
                    break;
                case "setDeviceSize":
                    DHBleSdk.INSTANCE.setDeviceSize(i(call, "size"), commandCallback(result, call.method));
                    break;
                case "getDeviceSize":
                    DHBleSdk.INSTANCE.getDeviceSize(new DeviceSizeCallback() {
                        @Override public void onSuccess() {}
                        @Override public void onFail(int code) { result.error(code, "getDeviceSize failed"); }
                        @Override public void onResult(Integer value) {
                            replyValue(result, "size", value);
                        }
                    });
                    break;
                case "setDeviceBodyColor":
                    DHBleSdk.INSTANCE.setDeviceBodyColor(i(call, "color"), commandCallback(result, call.method));
                    break;
                case "getDeviceBodyColor":
                    DHBleSdk.INSTANCE.getDeviceBodyColor(new DeviceBodyColorCallback() {
                        @Override public void onSuccess() {}
                        @Override public void onFail(int code) { result.error(code, "getDeviceBodyColor failed"); }
                        @Override public void onResult(Integer value) {
                            replyValue(result, "color", value);
                        }
                    });
                    break;
                case "setVibrationSwitch":
                    DHBleSdk.INSTANCE.setVibrationSwitch(b(call, "enabled"), commandCallback(result, call.method));
                    break;
                case "getVibrationSwitch":
                    DHBleSdk.INSTANCE.getVibrationSwitch(new VibrationSwitchCallback() {
                        @Override public void onSuccess() {}
                        @Override public void onFail(int code) { result.error(code, "getVibrationSwitch failed"); }
                        @Override public void onResult(Boolean value) {
                            replyValue(result, "enabled", value);
                        }
                    });
                    break;
                case "setVibrationDuration":
                    DHBleSdk.INSTANCE.setVibrationDuration(i(call, "durationMs"), commandCallback(result, call.method));
                    break;
                case "getVibrationDuration":
                    DHBleSdk.INSTANCE.getVibrationDuration(new VibrationDurationCallback() {
                        @Override public void onSuccess() {}
                        @Override public void onFail(int code) { result.error(code, "getVibrationDuration failed"); }
                        @Override public void onResult(Integer value) {
                            replyValue(result, "durationMs", value);
                        }
                    });
                    break;
                case "showCustomText":
                    DHBleSdk.INSTANCE.showCustomText(s(call, "text"), i(call, "durationSeconds"),
                            commandCallback(result, call.method));
                    break;
                case "showCustomNumber": {
                    DHBleSdk.INSTANCE.showCustomNumber(i(call, "number"), new CustomStatusCallback() {
                        @Override public void onSuccess() { result.success(success()); }
                        @Override public void onFail(int errorCode) {
                            result.error(errorCode, "showCustomNumber failed");
                        }
                    });
                    break;
                }
                // Android 直接返回连接回调中的 MAC，无需下发 BLE 查询指令。
                case "ringGetMacAddress": {
                    String mac = RWFitCallbackManager.getInstance().getConnectedMac();
                    if (mac.isEmpty()) {
                        result.error(-2, "device MAC unavailable");
                        break;
                    }
                    Map<String, Object> r = success();
                    r.put("mac", mac);
                    result.success(r);
                    break;
                }
                case "getPower": getPower(result); break;
                case "getFirmwareVersion": getFirmwareVersion(result); break;
                case "controlHealthData": controlHealthData(call, result); break;
                case "controlCompositeMeasurement": controlCompositeMeasurement(i(call, "type"), result); break;
                case "controlFindDevice": controlFindDevice(result); break;
                case "controlTakePhoto": controlTakePhoto(call, result); break;
                case "controlPhone": controlPhone(call, result); break;
                case "setPowerOff": {
                    Integer type = call.argument("type");
                    DHBleSdk.INSTANCE.setPowerOffJL(type != null ? type : 1);
                    result.success(success());
                    break;
                }
                case "syncAllHealthData":
                    DHBleSdk.INSTANCE.syncAllHealthData(cb());
                    result.success(success());
                    break;
                case "removeHealthDataCallback":
                    DHBleSdk.INSTANCE.removeHealthDataCallBack(cb());
                    result.success(success());
                    break;
                case "ringOta": ringOta(call, result); break;
                case "unbind": unbind(result); break;
                // iOS 专用，Android no-op
                case "setNotificationSwitch":
                    result.success(success());
                    break;
                case "getNotificationSwitch": {
                    Map<String, Object> r = success();
                    r.put("switches", new HashMap<>());
                    result.success(r);
                    break;
                }
                // ---- 设备信息 ----
                case "setUserInfo": setUserInfo(call, result); break;
                case "setTimeFormat": setTimeFormat(call, result); break;
                case "getFunctionList": getFunctionList(result); break;
                case "setRingBtName": setRingBtName(call, result); break;
                case "getMuslimCountEnabled": getMuslimCountEnabled(result); break;
                case "setMuslimCountEnabled": setMuslimCountEnabled(call, result); break;
                case "getHeartRateAlert": getHeartRateAlert(result); break;
                case "setHeartRateAlert": setHeartRateAlert(call, result); break;
                case "getBloodOxygenAlert": getBloodOxygenAlert(result); break;
                case "setBloodOxygenAlert": setBloodOxygenAlert(call, result); break;
                // ---- 多运动 ----
                case "getWorkoutState": getWorkoutState(result); break;
                case "controlWorkout": controlWorkout(call, result); break;
                case "setWorkoutRealtimeEnabled": setWorkoutRealtimeEnabled(call, result); break;
                case "getWorkoutReports": getWorkoutReports(result); break;
                // ---- 全天检测 ----
                case "getTimedHeartRate": getTimed(result, "hr"); break;
                case "setTimedHeartRate": setTimed(call, result, "hr"); break;
                case "getTimedBloodOxygen": getTimed(result, "bo"); break;
                case "setTimedBloodOxygen": setTimed(call, result, "bo"); break;
                case "getTimedHRV": getTimed(result, "hrv"); break;
                case "setTimedHRV": setTimed(call, result, "hrv"); break;
                case "getTimedStress": getTimed(result, "stress"); break;
                case "setTimedStress": setTimed(call, result, "stress"); break;
                case "getTimedBloodSugar": getTimed(result, "sugar"); break;
                case "setTimedBloodSugar": setTimed(call, result, "sugar"); break;
                case "getTimedBloodPressure": getTimed(result, "bp"); break;
                case "setTimedBloodPressure": setTimed(call, result, "bp"); break;
                case "getTimedBodyTemperature": getTimed(result, "temp"); break;
                case "setTimedBodyTemperature": setTimed(call, result, "temp"); break;
                case "getTimedPPG": getTimed(result, "ppg"); break;
                case "setTimedPPG": setTimed(call, result, "ppg"); break;
                // ---- 闹钟 ----
                case "getAlarm": getAlarm(result); break;
                case "setAlarm": setAlarm(call, result); break;
                case "deleteAllAlarm": deleteAllAlarm(result); break;
                // ---- 屏幕 ----
                case "getRaiseBrightScreen": getRaiseBrightScreen(result); break;
                case "setRaiseBrightScreen": setRaiseBrightScreen(call, result); break;
                case "getBrightScreenTime": getBrightScreenTime(result); break;
                case "setBrightScreenTime": setBrightScreenTime(call, result); break;
                case "getBrightScreenSleepTime": getBrightScreenSleepTime(result); break;
                case "setBrightScreenSleepTime": setBrightScreenSleepTime(call, result); break;
                case "getRingLedLevel": getRingLedLevel(result); break;
                case "setRingLedLevel": setRingLedLevel(call, result); break;
                // ---- 视频 HID / HID 配对 ----
                case "getVideoHid": getVideoHid(result); break;
                case "setVideoHid": setVideoHid(call, result); break;
                case "createOrRemoveBond": {
                    Integer type = call.argument("type");
                    String mac = call.argument("mac");
                    boolean ok = BlueToothUtils.INSTANCE.createOrRemoveBond(type != null ? type : 0, mac);
                    Map<String, Object> r = success();
                    r.put("result", ok);
                    result.success(r);
                    break;
                }
                // ---- 佩戴方向 ----
                case "getRingWearDir": getRingWearDir(result); break;
                case "setRingWearHand": setRingWearHand(call, result); break;
                // ---- 振动 ----
                case "controlVibration": {
                    DHBleSdk.INSTANCE.controlVibration(
                            i(call, "mode"), i(call, "strength"), i(call, "groupCount"),
                            i(call, "frequency"), i(call, "pause"), new CustomStatusCallback() {
                                @Override public void onSuccess() { result.success(success()); }
                                @Override public void onFail(int errorCode) {
                                    result.error(errorCode, "controlVibration failed");
                                }
                            });
                    break;
                }
                case "getVibrationCount": getVibrationCount(result); break;
                case "setVibrationCount": setVibrationCount(call, result); break;
                case "getAlarmVibrationDuration": getAlarmVibrationDuration(result); break;
                case "setAlarmVibrationDuration": setAlarmVibrationDuration(call, result); break;
                case "getVibrationInterval": getVibrationInterval(result); break;
                case "setVibrationInterval": setVibrationInterval(call, result); break;
                case "startHeartRateCalibration": startHeartRateCalibration(result); break;
                case "getFallDetect": getFallDetect(result); break;
                case "setFallDetect": setFallDetect(call, result); break;
                case "getCountReminderInterval": getCountReminderInterval(result); break;
                case "setCountReminderInterval": setCountReminderInterval(call, result); break;
                case "getSedentaryRemind": getSedentaryRemind(result); break;
                case "setSedentaryRemind": setSedentaryRemind(call, result); break;
                case "getDrinkRemind": getDrinkRemind(result); break;
                case "setDrinkRemind": setDrinkRemind(call, result); break;
                // ---- 传感器原始数据 ----
                case "controlSensorRaw": controlSensorRaw(call, result); break;
                case "getSensorRawHistory": getSensorRawHistory(result); break;
                // ---- 消息推送（Android 专用）----
                case "pushMessage": pushMessage(call, result); break;
                // ---- 录音 ----
                case "recordControl": recordControl(call, result); break;
                case "getRecordStatus": getRecordStatus(result); break;
                case "getRecordFileList": getRecordFileList(result); break;
                case "getLocalRecordFileList": getLocalRecordFileList(result); break;
                case "transferRecordFile": transferRecordFile(call, result); break;
                case "deleteRecordFile": deleteRecordFile(call, result); break;
                case "formatRecordStorage": formatRecordStorage(result); break;
                // Android MediaPlayer 原生支持 Ogg Opus，无需转换
                case "convertOggToWav": {
                    Map<String, Object> r = success();
                    r.put("path", s(call, "path"));
                    result.success(r);
                    break;
                }
                default:
                    result.notImplemented();
            }
        } catch (Exception e) {
            Log.e(TAG, "onMethodCall " + call.method + " error", e);
            result.error(-1, e.getMessage());
        }
    }

    // ==================== 方法实现（移植自 RWFitBleModule.java）====================

    private void initSDK(Reply result) {
        if (activity == null) {
            result.error(-1, "no activity context");
            return;
        }
        DHBleSdk.INSTANCE.initSDK(activity);
        if (!DHBleSdk.INSTANCE.isBleConnected()) cb().clearConnectedMac();
        DHBleSdk.INSTANCE.setConnectBleCallback(cb());
        ScanBleService.getService().initBle(activity);
        ScanBleService.getService().registerScanBleCallback(cb());
        registerPersistentCallbacks();
        result.success(success());
    }

    private boolean connectDevice(MethodCall call, Reply result) {
        String mac = s(call, "mac");
        if (mac.trim().isEmpty()) {
            result.error(-1, "mac is required on Android");
            return false;
        }
        BleDevice device = new BleDevice();
        device.setBleName(s(call, "name"));
        device.setBleMac(mac);
        Integer rssi = call.argument("rssi");
        device.setBleRssi(rssi != null ? rssi : 0);
        cb().beginConnection();
        DHBleSdk.INSTANCE.setConnectBleCallback(cb());
        if (!mac.equalsIgnoreCase(cb().getConnectedMac())) cb().clearConnectedMac();
        DHBleSdk.INSTANCE.connectDeviceWithModel(device);
        return true;
    }

    private void getPower(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new PowerCallback() {
            @Override public void onSuccess() {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getPower failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onResult(PowerBean data) {
                if (data != null) {
                    Map<String, Object> r = success();
                    r.put("power", data.getPower());
                    result.success(r);
                    DHBleSdk.INSTANCE.dispose(this);
                }
            }
        });
        DHBleSdk.INSTANCE.getPowerJL();
    }

    private static CustomStatusCallback commandCallback(Reply result, String method) {
        return new CustomStatusCallback() {
            @Override public void onSuccess() { result.success(success()); }
            @Override public void onFail(int code) { result.error(code, method + " failed"); }
        };
    }

    private static void replyValue(Reply result, String key, Object value) {
        if (value == null) {
            result.error(-1, "missing " + key);
            return;
        }
        Map<String, Object> response = success();
        response.put(key, value);
        result.success(response);
    }

    private void getFirmwareVersion(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new FirmwareCallback() {
            @Override public void onSuccess() {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getFirmwareVersion failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onResult(FirmVersionBean data) {
                if (data != null) {
                    Map<String, Object> r = success();
                    r.put("deviceClazz", data.getDeviceClazz() != null ? data.getDeviceClazz() : "");
                    r.put("customerModel", data.getCustomerModel() != null ? data.getCustomerModel() : "");
                    r.put("deviceForm", data.getDeviceForm());
                    r.put("deviceBodyColor", data.getDeviceBodyColor());
                    r.put("deviceSize", data.getDeviceSize());
                    r.put("deviceNo", data.getDeviceNo() != null ? data.getDeviceNo() : "");
                    r.put("uiVersion", data.getUiVersion() != null ? data.getUiVersion() : "");
                    result.success(r);
                    DHBleSdk.INSTANCE.dispose(this);
                }
            }
        });
        DHBleSdk.INSTANCE.getFirmwareVersionJL();
    }

    // ==================== 多运动 ====================

    private void getWorkoutState(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new SportGetControlCallback() {
            @Override public void onSuccess() {}

            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getWorkoutState failed");
                DHBleSdk.INSTANCE.dispose(this);
            }

            @Override public void onResult(NewSportBean data) {
                if (data == null) {
                    result.error(-1, "getWorkoutState returned empty data");
                } else {
                    Map<String, Object> response = success();
                    response.put("sportType",
                            data.getSportType() != null ? data.getSportType().getValue() : 0);
                    response.put("controlType",
                            data.getStatus() != null ? data.getStatus().getValue() : -1);
                    result.success(response);
                }
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.controlGetSportJLData();
    }

    private void controlWorkout(MethodCall call, final Reply result) {
        int rawSportType = i(call, "sportType");
        if (rawSportType < 7 || rawSportType > 161) {
            result.error(-1, "sportType must be between 7 and 161");
            return;
        }
        BleActivityMode sportType = BleActivityMode.Companion.fromValue(rawSportType);
        WorkoutControlType controlType =
                WorkoutControlType.Companion.fromValue(i(call, "controlType"));
        if (sportType == null || controlType == null) {
            result.error(-1, "invalid sportType or controlType");
            return;
        }

        DHBleSdk.INSTANCE.subscribeData(new SportControlCallback() {
            @Override public void onResult(NewSportBean data) {
                // 等设备返回实际控制结果后再完成 Future，避免紧接着查询到旧状态。
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }

            @Override public void onFail(int errorCode) {
                result.error(errorCode, "controlWorkout failed");
                DHBleSdk.INSTANCE.dispose(this);
            }

            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.controlSportJL(sportType, controlType);
    }

    private void setWorkoutRealtimeEnabled(MethodCall call, Reply result) {
        boolean enabled = b(call, "enabled");
        if (workoutRealtimeCallback != null) {
            DHBleSdk.INSTANCE.dispose(workoutRealtimeCallback);
            workoutRealtimeCallback = null;
        }

        if (enabled) {
            workoutRealtimeCallback = new SportDataPushCallback() {
                @Override public void onSuccess() {}
                @Override public void onFail(int errorCode) {}

                @Override public void onResult(SportDataPushBean data) {
                    if (data == null) return;
                    JSONObject event = new JSONObject();
                    event.put("duration", asInt(data.gettActivityTime()));
                    event.put("steps", asInt(data.gettActivitySteps()));
                    event.put("distance", asInt(data.gettActivityDistance()));
                    // 261212 的实时数据和运动报告均已由 SDK 换算为 cal。
                    event.put("calorie", asInt(data.gettActivityCalorie()));
                    event.put("heartRate", asInt(data.gettActivityHr()));
                    // Android SportDataPushCallback 对应 iOS 的 BLE_KEY_APP_WORKOUT_DATA。
                    event.put("dataType", 0x0223);
                    fireEvent("rwfit:workoutRealtimeData", event);
                }
            };
            DHBleSdk.INSTANCE.subscribeData(workoutRealtimeCallback);
        }

        // SDK 2.260922 修复了设备应答帧不可靠的问题，新增携带 CustomStatusCallback 的重载：
        // 等 ACK 再回复，失败以错误上抛（iOS 侧 setRingEnterWorkOut 的 block 同样等 ACK）。
        // 实时数据经 SportDataPushCallback.onResult 推送，与本调用的应答无关。
        DHBleSdk.INSTANCE.setExerciseMore(enabled ? 1 : 0, new CustomStatusCallback() {
            @Override public void onSuccess() {
                result.success(success());
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "setWorkoutRealtimeEnabled failed");
            }
        });
    }

    private void getWorkoutReports(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new Sport3ResultCallback() {
            @Override public void onSuccess() {}

            @Override public void onFail(int errorCode) {
                // 201：设备返回空/超短帧（无已存运动报告；GET_GET_DEL 读取即删除，
                // 同步成功后再读也为空）。iOS 对同一空帧按成功+空列表返回
                // （RingBleDataManager.m BLE_KEY_WORKOUT3），两端对齐：无数据不算错误。
                if (errorCode == 201) {
                    Map<String, Object> response = success();
                    response.put("data", toCodecSafe(new JSONArray()));
                    result.success(response);
                } else {
                    result.error(errorCode, "getWorkoutReports failed");
                }
                DHBleSdk.INSTANCE.dispose(this);
            }

            @Override public void onResult(List<SportResultBean> data) {
                JSONArray reports = new JSONArray();
                if (data != null) {
                    for (SportResultBean item : data) {
                        if (item != null) reports.add(workoutReportPayload(item));
                    }
                }
                Map<String, Object> response = success();
                response.put("data", toCodecSafe(reports));
                result.success(response);
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.getSport3ResultJL();
    }

    private JSONObject workoutReportPayload(SportResultBean item) {
        long startTime = item.getStartTime();
        long endTime = item.getEndTime();
        if (endTime <= 0 && startTime > 0) endTime = startTime + item.getExerciseTime();

        JSONObject report = new JSONObject();
        report.put("startTime", startTime);
        report.put("endTime", endTime);
        report.put("date", workoutDate(startTime));
        report.put("sportType", item.getWorkModel());
        report.put("duration", item.getExerciseTime());
        report.put("step", item.getStep());
        report.put("distance", item.getDistance());
        report.put("calorie", item.getCalorie());
        report.put("height", item.getHeight());
        report.put("pressure", item.getBarometricPressure());
        report.put("cadence", item.getCadence());
        // 新 AAR（2.260909 起）getSpeed 直接返回 float；旧版需反转字节还原，已废弃。
        report.put("speed", (double) item.getSpeed());
        report.put("pace", item.getPace());
        report.put("averageHeartRate", item.getAverageHr());
        report.put("maxHeartRate", item.getMaxHr());
        report.put("minHeartRate", item.getMinHr());
        report.put("maxCadence", item.getMaxCadence());
        report.put("minCadence", item.getMinCadence());
        report.put("maxPace", item.getMaxPace());
        report.put("minPace", item.getMinPace());
        report.put("heartRateCount", item.getHrCount());
        report.put("viewType", item.getViewType());
        report.put("heartRateItems", workoutValueItems(item.getNewSportHrs()));
        report.put("pacePerKmItems", workoutValueItems(item.getPacePerKmList()));
        return report;
    }

    private String workoutDate(long timestampSeconds) {
        if (timestampSeconds <= 0) return "";
        return new SimpleDateFormat("yyyyMMdd", Locale.US)
                .format(new Date(timestampSeconds * 1000L));
    }

    private JSONArray workoutValueItems(String raw) {
        JSONArray result = new JSONArray();
        if (raw == null || raw.trim().isEmpty()) return result;
        try {
            Object parsed = JSON.parse(raw);
            if (parsed instanceof JSONArray) {
                int fallbackIndex = 0;
                for (Object value : (JSONArray) parsed) {
                    JSONObject item = new JSONObject();
                    if (value instanceof Map) {
                        Map<?, ?> map = (Map<?, ?>) value;
                        item.put("index", asInt(map.get("index")));
                        item.put("value", asInt(map.get("value")));
                    } else {
                        item.put("index", fallbackIndex);
                        item.put("value", asInt(value));
                    }
                    result.add(item);
                    fallbackIndex++;
                }
                return result;
            }
        } catch (Exception ignored) {
            // 兼容旧固件用逗号分隔纯数值的格式。
        }

        String normalized = raw.trim().replace("[", "").replace("]", "");
        if (normalized.isEmpty()) return result;
        String[] values = normalized.split(",");
        for (int index = 0; index < values.length; index++) {
            try {
                JSONObject item = new JSONObject();
                item.put("index", index);
                item.put("value", Integer.parseInt(values[index].trim()));
                result.add(item);
            } catch (NumberFormatException ignored) {
                Log.w(TAG, "ignore invalid workout item: " + values[index]);
            }
        }
        return result;
    }

    // 停止后 SDK 会调用原会话的 onFinished。所有会话状态统一在主线程处理。
    private void controlCompositeMeasurement(int type, Reply reply) {
        if (measureSessionStarting || measureSessionActive) {
            reply.error(-1, "single measurement in progress");
            return;
        }
        if (type == 1) {
            if (compositeSession != null) {
                reply.error(-1, "composite measurement in progress");
                return;
            }
            compositeSession = new CompositeSession(reply);
        } else if (compositeSession == null) {
            reply.success(success());
            return;
        } else if (compositeSession.stop != null) {
            reply.error(-1, "composite measurement already stopping");
            return;
        } else {
            compositeSession.stop = reply;
        }
        try {
            DHBleSdk.INSTANCE.controlCompositeMeasurement(type, compositeSession);
        } catch (RuntimeException error) {
            if (type == 1) compositeSession = null;
            else compositeSession.stop = null;
            throw error;
        }
    }

    void endCompositeOnDisconnect() {
        main.post(() -> {
            if (compositeSession != null) compositeSession.finish(false, -1);
        });
    }

    private final class CompositeSession implements CompositeMeasurementCallback {
        private Reply start;
        private Reply stop;

        CompositeSession(Reply start) { this.start = start; }

        @Override public void onStarted() {
            main.post(() -> {
                if (compositeSession != this || start == null) return;
                start.success(success());
                start = null;
            });
        }

        @Override public void onData(List<HealthRealtimeValue> results) {
            JSONArray items = new JSONArray();
            for (HealthRealtimeValue value : results) {
                if (value != null) items.add(realtimePayload(value));
            }
            main.post(() -> {
                if (compositeSession == this) {
                    fireEvent("rwfit:compositeMeasurementData", "results", items);
                }
            });
        }

        @Override public void onFinished(HealthMeasurementResult result) {
            main.post(() -> finish(result != null && result.isSuccess(),
                    result == null ? -1 : result.getErrorCode()));
        }

        void finish(boolean ok, int code) {
            if (compositeSession != this) return;
            compositeSession = null;
            if (start != null) {
                start.error(code == 0 ? -1 : code, "composite measurement did not start");
            } else {
                JSONObject event = new JSONObject();
                event.put("isSuccess", ok);
                event.put("errorCode", code);
                fireEvent("rwfit:compositeMeasurementComplete", event);
            }
            if (stop != null) {
                if (ok) stop.success(success());
                else stop.error(code == 0 ? -1 : code, "composite measurement stop failed");
            }
        }
    }

    // 单项检测走 SDK 的 controlOpen 接口。
    // 实时值由会话 onData 投递（HealthRealtimeValue 已含血糖/体温 /10 归一化，血压 value=收缩/extra=舒张）；
    // 赞念计数实时不走本通道，经 OnDevicePushListener 的 MUSLIM_COUNT 推送投递。
    // 停止请求等会话真正结束（onFinished）才回复，避免 await stop 后过早开始下一项测量；
    // 完成事件携带 isSuccess/errorCode（超时=6），Dart 侧可区分正常结束与失败。
    private void controlHealthData(MethodCall call, final Reply result) {
        if (compositeSession != null) {
            result.error(-1, "composite measurement in progress");
            return;
        }
        String keyName = call.argument("key");
        Integer stateArg = call.argument("state");
        int state = stateArg != null ? stateArg : 0;

        Integer dataType = healthDataTypeCode(keyName);
        if (dataType == null) {
            result.error(-1, "unknown key: " + keyName);
            return;
        }

        if (state == 0) {
            stopRealtimeMeasure(dataType, result);
            return;
        }

        // 新的开始取代未结束的旧会话：等待中的停止请求等不到结束，先按失败回掉避免悬挂
        failAllPendingStops(-1, "superseded by new measurement");
        measureSessionStarting = true;

        DHBleSdk.INSTANCE.controlOpen(1, dataType, new HealthMeasurementCallback() {
            boolean started = false;
            @Override public void onStarted() {
                started = true;
                measureSessionActive = true;
                result.success(success());
            }
            @Override public void onData(HealthRealtimeValue data) {
                fireRealtimeValue(data);
            }
            @Override public void onFinished(HealthMeasurementResult r) {
                measureSessionStarting = false;
                measureSessionActive = false;
                if (!started) {
                    // 开始失败（ACK 失败/超时）：与旧路径一致只报错误，不发完成事件；
                    // 等待中的停止请求按成功兑现（已无会话，停止目的视为达成）
                    result.error(r != null ? r.getErrorCode() : -1, "controlHealthData failed");
                    resolvePendingStops(true, 0);
                    return;
                }
                boolean ok = r != null && r.isSuccess();
                int errorCode = r != null ? r.getErrorCode() : -1;
                JSONObject event = new JSONObject();
                event.put("isSuccess", ok);
                event.put("errorCode", errorCode);
                fireEvent("rwfit:realtimeMeasureComplete", event);
                // 兑现等待中的停止请求：停止引发的干净结束按成功，超时/失败按错误
                resolvePendingStops(ok, errorCode);
            }
        });
    }

    /**
     * 停止实时测量。会话启动中（ACK 未回）或进行中时，停止请求挂起等会话真正结束
     * （onFinished）才回复——完成事件也由此发出，停止失败（超时等）以错误回传；
     * 重复停止共同等待，结束时一起兑现。
     * 无本插件跟踪的会话（未开始过/引擎重启后状态丢失）按旧语义立即回成功，停止指令照发
     * 以清理设备侧可能的残留——此时等结束帧只会等来超时。
     */
    private void stopRealtimeMeasure(int dataType, final Reply result) {
        if (measureSessionStarting || measureSessionActive) {
            synchronized (pendingStopReplies) {
                pendingStopReplies.add(result);
            }
            DHBleSdk.INSTANCE.controlOpen(0, dataType, noopMeasureCallback());
            return;
        }
        DHBleSdk.INSTANCE.controlOpen(0, dataType, noopMeasureCallback());
        result.success(success());
    }

    /** 会话结束：按结果兑现所有等待中的停止请求。 */
    private void resolvePendingStops(boolean ok, int errorCode) {
        final List<Reply> toReply;
        synchronized (pendingStopReplies) {
            toReply = new ArrayList<>(pendingStopReplies);
            pendingStopReplies.clear();
        }
        for (Reply r : toReply) {
            if (ok) r.success(success());
            else r.error(errorCode, "controlHealthData stop failed");
        }
    }

    private void failAllPendingStops(int code, String msg) {
        final List<Reply> toReply;
        synchronized (pendingStopReplies) {
            toReply = new ArrayList<>(pendingStopReplies);
            pendingStopReplies.clear();
        }
        for (Reply r : toReply) {
            r.error(code, msg);
        }
    }

    private static HealthMeasurementCallback noopMeasureCallback() {
        return new HealthMeasurementCallback() {
            @Override public void onStarted() {}
            @Override public void onData(HealthRealtimeValue data) {}
            @Override public void onFinished(HealthMeasurementResult r) {}
        };
    }

    /** 会话实时值 → rwfit:healthData（payload 形状与旧 HealthDataSyncBean 路径一致）。 */
    private void fireRealtimeValue(HealthRealtimeValue data) {
        if (data != null) fireEvent("rwfit:healthData", realtimePayload(data));
    }

    private static JSONObject realtimePayload(HealthRealtimeValue data) {
        int full = data.getDataType();
        JSONObject event = new JSONObject();
        event.put("dataType", dartHealthType(full));
        event.put("dataValue", data.getValue());
        if (full == HealthDataType.BLOOD_PRESSURE.getCode()) {
            event.put("diastolic", data.getExtraValue());
        }
        event.put("time", data.getTimestamp());
        return event;
    }

    /** SDK HealthDataType 全值码（0x0503 等）→ Dart HealthType 小编号。 */
    private static int dartHealthType(int fullCode) {
        if (fullCode == HealthDataType.HEART_RATE.getCode()) return 1;
        if (fullCode == HealthDataType.BLOOD_OXYGEN.getCode()) return 3;
        if (fullCode == HealthDataType.BLOOD_PRESSURE.getCode()) return 4;
        if (fullCode == HealthDataType.STRESS.getCode()) return 8;
        if (fullCode == HealthDataType.BLOOD_SUGAR.getCode()) return 9;
        if (fullCode == HealthDataType.TEMPERATURE.getCode()) return 11;
        if (fullCode == HealthDataType.HRV.getCode()) return 13;
        return fullCode;
    }

    /** Dart 层 RealtimeMetric 的字符串 key → SDK HealthDataType code。 */
    private static Integer healthDataTypeCode(String keyName) {
        switch (keyName != null ? keyName : "") {
            case "JL_HR_DATA_TRANSFER_KEY": return HealthDataType.HEART_RATE.getCode();
            case "JL_BO_DATA_TRANSFER_KEY": return HealthDataType.BLOOD_OXYGEN.getCode();
            case "JL_HRV_DATA_TRANSFER_KEY": return HealthDataType.HRV.getCode();
            case "JL_PRESSURE_DATA_TRANSFER_KEY": return HealthDataType.STRESS.getCode();
            case "JL_BLOODSUGAR_DATA_TRANSFER_KEY": return HealthDataType.BLOOD_SUGAR.getCode();
            case "JL_BP_DATA_TRANSFER_KEY": return HealthDataType.BLOOD_PRESSURE.getCode();
            case "JL_TEMP_DATA_TRANSFER_KEY": return HealthDataType.TEMPERATURE.getCode();
            default: return null;
        }
    }

    private void controlFindDevice(final Reply result) {
        DHBleSdk.INSTANCE.controlFindDeviceJL();
        result.success(success());
    }

    private void controlTakePhoto(MethodCall call, Reply result) {
        Integer stateArg = call.argument("state");
        int state = stateArg != null ? stateArg : 0;
        if (takePhotoEventCallback == null) {
            takePhotoEventCallback = new TakePhotoCallback() {
                @Override public void onSuccess() {}
                @Override public void onFail(int errorCode) {}
                @Override public void onResult(Integer data) {
                    // 设备上报 2 表示请求 App 拍照；0/1 分别是退出/进入拍照模式。
                    if (data == null || data != 2) return;
                    JSONObject eventData = new JSONObject();
                    eventData.put("keyType", 0);
                    eventData.put("touchType", 0);
                    eventData.put("action", "cameraTakePicture");
                    fireEvent("rwfit:touchEvent", eventData);
                }
            };
            DHBleSdk.INSTANCE.subscribeData(takePhotoEventCallback);
        }
        DHBleSdk.INSTANCE.subscribeData(new TakePhotoCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "controlTakePhoto failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.controlTakePhotoJL(state);
    }

    private void controlPhone(MethodCall call, final Reply result) {
        registerPersistentCallbacks();
        DHBleSdk.INSTANCE.subscribeData(new CallRemindCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "controlPhone failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.controlPhoneJL(i(call, "action"));
    }

    private void getMuslimCountEnabled(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new MuslimCountSwitchCallback() {
            @Override public void onResult(Integer data) {
                Map<String, Object> response = success();
                response.put("enabled", data != null && data == 1);
                result.success(response);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getMuslimCountEnabled failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.deviceRememberSwitchGet();
    }

    private void setMuslimCountEnabled(MethodCall call, final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new MuslimCountSwitchCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "setMuslimCountEnabled failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.deviceRememberSwitch(b(call, "enabled") ? 1 : 0);
    }

    private void getHeartRateAlert(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new HrReminderCallback() {
            @Override public void onResult(HrReminderBean data) {
                if (data == null) return;
                Map<String, Object> response = success();
                response.put("isOpen", data.isOpen());
                response.put("highThreshold", data.getRemindValue());
                if (data.getUnderValue() != 0xff) {
                    response.put("lowThreshold", data.getUnderValue());
                }
                result.success(response);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getHeartRateAlert failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.deviceGetHrAlertCmd();
    }

    private void setHeartRateAlert(MethodCall call, final Reply result) {
        Integer lowThreshold = call.argument("lowThreshold");
        DHBleSdk.INSTANCE.subscribeData(new HrReminderCallback() {
            @Override public void onResult(HrReminderBean data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "setHeartRateAlert failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.deviceSetHrAlertCmd(
                b(call, "isOpen") ? 1 : 0,
                i(call, "highThreshold"),
                lowThreshold != null ? lowThreshold : 0xff);
    }

    private void getBloodOxygenAlert(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new BoReminderCallback() {
            @Override public void onResult(BoReminderBean data) {
                if (data == null) return;
                Map<String, Object> response = success();
                response.put("isOpen", data.isOpen());
                response.put("lowThreshold", data.getRemindValue());
                result.success(response);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getBloodOxygenAlert failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.deviceGetBoAlertCmd();
    }

    private void setBloodOxygenAlert(MethodCall call, final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new BoReminderCallback() {
            @Override public void onResult(BoReminderBean data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "setBloodOxygenAlert failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.deviceSetBoAlertCmd(
                b(call, "isOpen") ? 1 : 0,
                i(call, "lowThreshold"));
    }

    private void ringOta(MethodCall call, final Reply result) {
        String otaPath = call.argument("path");
        DHBleSdk.INSTANCE.ringOtaWithFileData(otaPath, new OnFileTransferCallback() {
            @Override public void onProgress(float pro) {
                // 归一化到 0–1。当前 Android SDK 回调尺度为 0–1；大于 1
                // 的分支仅作防御性兼容，当前 SDK 版本未验证会返回 0–100。
                float normalized = pro > 1.0f ? pro / 100.0f : pro;
                fireEvent("rwfit:otaProgress", "progress", normalized);
            }
            @Override public void onFinish() {
                fireEvent("rwfit:otaFinish", null, 0);
            }
            @Override public void onFail(int code) {
                fireEvent("rwfit:otaFinish", "code", code);
            }
        });
        // Future 只表示升级任务已成功提交；终态统一通过 onOtaFinish。
        result.success(success());
    }

    // ==================== 录音（自 yuanfit 桥接移植，SDK 接口一致）====================

    private void recordControl(MethodCall call, final Reply result) {
        final boolean start = b(call, "start");
        DHBleSdk.INSTANCE.recordControl(start, new RecordControlCallback() {
            @Override public void onResult(Integer data) {
                Map<String, Object> r = success();
                r.put("result", data != null ? data : 0);
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, (start ? "start" : "stop") + " recording failed");
            }
            @Override public void onSuccess() {}
        });
    }

    private void getRecordStatus(final Reply result) {
        DHBleSdk.INSTANCE.getRecordStatus(new RecordStatusCallback() {
            @Override public void onResult(RecordStatusBean data) {
                if (data == null) {
                    result.error(-2, "get record status returned no data");
                    return;
                }
                Map<String, Object> r = success();
                r.put("status", data.getStatus());
                r.put("recording", data.isRecording());
                r.put("startTime", data.getStartTime());
                r.put("duration", data.getDuration());
                r.put("totalCapacity", data.getTotalCapacity());
                r.put("remainingCapacity", data.getRemainingCapacity());
                result.success(r);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "get record status failed");
            }
            @Override public void onSuccess() {}
        });
    }

    private void getRecordFileList(final Reply result) {
        DHBleSdk.INSTANCE.getRecordFileList(new RecordFileListCallback() {
            @Override public void onResult(List<RecordFileItemBean> data) {
                List<Map<String, Object>> items = new ArrayList<>();
                if (data != null) {
                    for (RecordFileItemBean bean : data) {
                        if (bean == null) continue;
                        Map<String, Object> item = new HashMap<>();
                        item.put("fileId", bean.getFileId());
                        item.put("fileSize", bean.getFileSize());
                        item.put("duration", bean.getDuration());
                        item.put("timestamp", bean.getTimestamp());
                        items.add(item);
                    }
                }
                Map<String, Object> r = success();
                r.put("data", items);
                result.success(r);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "get record file list failed");
            }
            @Override public void onSuccess() {}
        });
    }

    private void transferRecordFile(MethodCall call, final Reply result) {
        final long fileId = l(call, "fileId");
        // 记录“点击下载”的手机时刻,saveRecordFile 落盘时用作文件名第三段
        recordDownloadStartAt.put(fileId, System.currentTimeMillis() / 1000L);
        DHBleSdk.INSTANCE.transferRecordFile(fileId, new RecordFileTransferCallback() {
            @Override public void onResult(RecordFileTransferBean data) {
                if (data == null) {
                    finishRecordTransferWithError(fileId, -2, "record file data unavailable", result);
                    return;
                }
                if (!data.isComplete()) {
                    fireRecordTransferEvent(data);
                    return;
                }

                // 完整原始帧已由 SDK 聚合；在专用 IO 线程转换和落盘，
                // 避免 Ogg 封装/文件写入阻塞 BLE 数据线程。
                final byte[] rawData = data.getFileData();
                final ExecutorService executor = recordFileExecutor;
                if (rawData == null || executor == null || executor.isShutdown()) {
                    finishRecordTransferWithError(fileId, -2, "record file data unavailable", result);
                    return;
                }
                executor.execute(() -> {
                    try {
                        String filePath = saveRecordFile(data, rawData);
                        data.setFilePath(filePath);
                        fireRecordTransferEvent(data);
                        Map<String, Object> r = success();
                        r.put("filePath", filePath);
                        result.success(r);
                    } catch (Exception e) {
                        Log.e(TAG, "save record file failed", e);
                        finishRecordTransferWithError(fileId, -2,
                                "save record file failed: " + e.getMessage(), result);
                    }
                });
            }
            @Override public void onFail(int errorCode) {
                finishRecordTransferWithError(fileId, errorCode,
                        "transfer record file failed", result);
            }
            @Override public void onSuccess() {}
        });
    }

    private void getLocalRecordFileList(final Reply result) {
        // 目录 IO 移出主线程（与 iOS 的串行队列设计对齐）；executor 已随引擎销毁时内联执行
        Runnable task = () -> {
            try {
                File directory = localRecordingDirectory();
                File[] files = directory.listFiles(File::isFile);
                if (files == null) files = new File[0];
                Arrays.sort(files,
                        (left, right) -> Long.compare(right.lastModified(), left.lastModified()));

                List<Map<String, Object>> items = new ArrayList<>();
                for (File file : files) {
                    Map<String, Object> item = new HashMap<>();
                    item.put("name", file.getName());
                    item.put("path", file.getAbsolutePath());
                    item.put("fileSize", file.length());
                    item.put("lastModified", file.lastModified());
                    // 文件名格式:{fileId}_{duration}_{downloadAt}.opus
                    // duration 是 SDK 内部按帧数算的权威录制时长(秒),与 ogg 文件实际时长一致;
                    // downloadAt 是点击下载时的手机时刻(设备时间不可信,不用 SDK 的)。
                    String[] parts = file.getName().split("_");
                    try { item.put("fileId", Long.parseLong(parts[0])); }
                    catch (NumberFormatException | ArrayIndexOutOfBoundsException ignored) {}
                    try { item.put("duration", Long.parseLong(parts[1])); }
                    catch (NumberFormatException | ArrayIndexOutOfBoundsException ignored) {}
                    items.add(item);
                }
                Map<String, Object> response = success();
                response.put("data", items);
                result.success(response);
            } catch (Exception e) {
                result.error(-2, "list local recordings failed: " + e.getMessage());
            }
        };
        ExecutorService executor = recordFileExecutor;
        if (executor != null && !executor.isShutdown()) executor.execute(task);
        else task.run();
    }

    private Map<String, Object> recordTransferMap(RecordFileTransferBean data) {
        Map<String, Object> r = new HashMap<>();
        r.put("fileType", data.getFileType());
        r.put("duration", data.getDuration());
        r.put("timestamp", data.getTimestamp());
        r.put("fileId", data.getFileId());
        r.put("format", data.getFormat());
        r.put("fileSize", data.getFileSize());
        r.put("received", data.getReceived());
        r.put("progress", data.getProgress());
        r.put("complete", data.isComplete());
        r.put("completedAt", data.getCompletedAt());
        if (data.getFilePath() != null) r.put("filePath", data.getFilePath());
        return r;
    }

    private void fireRecordTransferEvent(RecordFileTransferBean data) {
        JSONObject event = new JSONObject();
        event.putAll(recordTransferMap(data));
        fireEvent("rwfit:recordTransfer", event);
    }

    private void finishRecordTransferWithError(long fileId, int errorCode,
                                                String message, Reply result) {
        JSONObject event = new JSONObject();
        event.put("fileId", fileId);
        event.put("code", errorCode);
        fireEvent("rwfit:recordTransfer", event);
        result.error(errorCode, message);
    }

    private String saveRecordFile(RecordFileTransferBean data, byte[] rawData) throws Exception {
        File directory = localRecordingDirectory();
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("cannot create recording directory");
        }

        // 第三段 = 点击下载时的手机时刻(transferRecordFile 入口记录);
        // 设备 RTC 不对时,SDK 的 completedAt 不可信,一律不用。兜底:当前时间。
        Long startAt = recordDownloadStartAt.remove(data.getFileId());
        long downloadAt = startAt != null ? startAt : System.currentTimeMillis() / 1000L;
        String fileName = data.getFileId() + "_" + data.getDuration() + "_"
                + downloadAt + ".opus";
        File file = new File(directory, fileName);
        // 设备原始 OPUS 为 16kHz 单通道 40B 定长帧，OpusBinConverter 封装成 Ogg 容器
        byte[] opusData = OpusBinConverter.convert(rawData);
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(opusData);
        }
        return file.getAbsolutePath();
    }

    private File localRecordingDirectory() {
        Context context = applicationContext != null ? applicationContext : activity;
        if (context == null) throw new IllegalStateException("application context unavailable");
        File parent = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        return new File(parent != null ? parent : context.getFilesDir(), "Recording");
    }

    private void deleteRecordFile(MethodCall call, final Reply result) {
        final long fileId = l(call, "fileId");
        DHBleSdk.INSTANCE.deleteRecordFile(fileId, new RecordFileDeleteCallback() {
            @Override public void onResult(Integer data) {
                Map<String, Object> r = success();
                r.put("result", data != null ? data : 0);
                result.success(r);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "delete record file failed");
            }
            @Override public void onSuccess() {}
        });
    }

    private void formatRecordStorage(final Reply result) {
        DHBleSdk.INSTANCE.formatRecordStorage(new RecordFormatCallback() {
            @Override public void onResult(Integer data) {
                Map<String, Object> r = success();
                r.put("result", data != null ? data : 0);
                result.success(r);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "format record storage failed");
            }
            @Override public void onSuccess() {}
        });
    }

    private void unbind(final Reply result) {
        // 离线解绑不发设备指令；取消可能尚未结束的重连，并让 App 清除本地记录。
        if (!DHBleSdk.INSTANCE.isBleConnected()) {
            finishUnbind(result);
            return;
        }
        DHBleSdk.INSTANCE.subscribeStatus(new CommonStatusCallback() {
            private boolean completed;
            @Override public void onSuccess(int msgId) {
                if (msgId != UNBIND_COMMAND_ID || completed) return;
                completed = true;
                DHBleSdk.INSTANCE.dispose(this);
                finishUnbind(result);
            }
            @Override public void onFail(int msgId, int errorCode) {
                if (msgId != UNBIND_COMMAND_ID || completed) return;
                completed = true;
                DHBleSdk.INSTANCE.dispose(this);
                // 检查连接后、实际发指令前断线，也按离线解绑完成。
                if (errorCode == Constants.ERROR_DEVICE_UN_CONNECT) {
                    finishUnbind(result);
                } else {
                    result.error(errorCode, "unbind failed");
                }
            }
        });
        DHBleSdk.INSTANCE.unbindJL();
    }

    private void finishUnbind(final Reply result) {
        // ACK 只确认设备指令，连接释放仍需主动执行；统一在主线程收尾。
        main.post(() -> {
            cb().clearBinding();
            DHBleSdk.INSTANCE.disconnect();
            JSONObject state = new JSONObject();
            state.put("state", "disconnected");
            cb().fireEvent("rwfit:connectState", state);
            result.success(success());
        });
    }

    // ==================== 设备信息 ====================

    private void setUserInfo(MethodCall call, final Reply result) {
        PersonBean person = new PersonBean();
        person.setGender(i(call, "gender"));
        // Android SDK 接收 cm/kg 浮点值，与 Dart 层传入一致。
        person.setHeight(f(call, "height"));
        person.setWeight(f(call, "weight"));
        person.setAge(i(call, "age"));
        person.setMeasureUnit(0); // 固定公制
        statusReply(result, "setUserInfo failed");
        DHBleSdk.INSTANCE.setUserInfo(person);
    }

    private void setTimeFormat(MethodCall call, final Reply result) {
        statusReply(result, "setTimeFormat failed");
        DHBleSdk.INSTANCE.ringSetTimeformat(i(call, "format"));
    }

    private void setRingBtName(MethodCall call, final Reply result) {
        BtNameBean bean = new BtNameBean();
        bean.setBtName(s(call, "name"));
        DHBleSdk.INSTANCE.setRingBtName(bean);
        statusReply(result, "setRingBtName failed");
    }

    private void getFunctionList(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new SupportCallback() {
            @Override public void onSuccess() {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getFunctionList failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onResult(SupportMenuBean bean) {
                Map<String, Object> r = success();
                r.put("supportMenu", supportMenuMap(bean));
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.getFunctionListV2JL();
    }

    static Map<String, Object> supportMenuMap(SupportMenuBean bean) {
        Map<String, Object> menu = new HashMap<>();
        menu.put("isPushMsgEnableSwitch", bean.isPushMsgEnableSwitch());
        menu.put("pushMsgSwitchValue", bean.getPushMsgSwitchValue());
        menu.put("pushMsgSwitchValue2", bean.getPushMsgSwitchValue2());
        int activityDataInterval = bean.getActivityDataInterval();
        menu.put("activityDataInterval", activityDataInterval > 0 ? activityDataInterval : 60);
        menu.put("isAlarm", bean.isAlarm());
        menu.put("isBrightScreenSleepTime", bean.isBrightScreenSleepTime());
        menu.put("isBrightScreenTime", bean.isBrightScreenTime());
        menu.put("isSupportWorkout", bean.isNewSport());
        menu.put("isRememberSwitch", bean.isRememberSwitch());
        menu.put("isSupportHrReminder", bean.isSupportHrReminder());
        menu.put("isSupportBoReminder", bean.isSupportBoReminder());
        menu.put("isSupportMotoVibrationLevel", bean.isSupportMotoVibrationLevel());
        menu.put("isSupportAlarmVibrationDuration", bean.isSupportAlarmVibrationDuration());
        menu.put("isSupportVibrationInterval", bean.isSupportVibrationInterval());
        menu.put("isSupportVibrationControl", bean.isSupportVibrationControl());
        menu.put("isSupportCountControl", bean.isSupportCountControl());
        menu.put("isSupportPpgSampleRate", bean.isSupportPpgSampleRate());
        menu.put("isSupportCustomerModel", bean.isSupportCustomerModel());
        menu.put("isSupportDeviceSize", bean.isSupportDeviceSize());
        menu.put("isSupportDeviceBodyColor", bean.isSupportDeviceBodyColor());
        menu.put("isSupportVibrationSwitch", bean.isSupportVibrationSwitch());
        menu.put("isSupportVibrationDuration", bean.isSupportVibrationDuration());
        menu.put("isSupportCustomTextDisplay", bean.isSupportCustomTextDisplay());
        menu.put("isSupportCompositeMeasurement", bean.isSupportCompositeMeasurement());
        menu.put("isStep", bean.isStep());
        menu.put("isSleep", bean.isSleep());
        menu.put("isHr", bean.isHr());
        menu.put("isBloodOxy", bean.isBloodOxy());
        menu.put("isBloodPress", bean.isBloodPress());
        menu.put("isBloodSugar", bean.isBloodSugar());
        menu.put("isHrv", bean.isHrv());
        menu.put("isPressure", bean.isPressure());
        menu.put("isMuslimCountData", bean.isMuslimCountData());
        menu.put("isBodyTemp", bean.isDataTypeTemperature());
        menu.put("isSupportMuslimTimeDisplayMode", bean.isSupportMuslimTimeDisplayMode());
        menu.put("isSupportSensorRawPPG", bean.isSupportSensorRawPPG());
        menu.put("isSupportPPGMonitoring", bean.isSupportPPGMonitoring());
        menu.put("isSupportTemperatureMonitoring", bean.isSupportTemperatureMonitoring());
        menu.put("isSupportCountReminder", bean.isSupportCountReminder());
        menu.put("isSupportSensorRawACC", bean.isSupportSensorRawACC());
        menu.put("isSupportSensorRawPPGRed", bean.isSupportSensorRawPPGRed());
        menu.put("isSupportSensorRawIR", bean.isSupportSensorRawIR());
        menu.put("isSupportSensorRawSleep", bean.isSupportSensorRawSleep());
        menu.put("isSupportFallDetect", bean.isSupportFallDetect());
        menu.put("isSupportRecording", bean.isSupportRecording());
        menu.put("isSupportSedentary", bean.isSupportSedentary());
        menu.put("isSupportCustomNumberDisplay", bean.isSupportCustomNumberDisplay());
        menu.put("isDrink", bean.isDrink());
        menu.put("isFindDevice", bean.isFindDevice());
        menu.put("isTakePhoto", bean.isTakePhoto());
        menu.put("isLedLight", bean.isLEDLight());
        menu.put("isWearDirection", bean.isWearDir());
        menu.put("isVideoHid", bean.isVideoHid());
        menu.put("isVideoHidBook", bean.isVideoHidBook());
        menu.put("isVideoHidMusic", bean.isVideoHidMusic());
        menu.put("isRaiseBrightScreen", bean.isRaiseBrightScreen());
        menu.put("isPowerOff", bean.isPowerOff());
        menu.put("isFactoryReset", bean.isRecovery());
        menu.put("isPushMessage", bean.isMsgNotification());
        return menu;
    }

    // ==================== 全天检测（8 项共用 DrinkReminderBean）====================

    private HealthMonitorBean timedBean(MethodCall call) {
        HealthMonitorBean bean = new HealthMonitorBean();
        bean.setOpen(b(call, "isOpen"));
        bean.setRemindDuration(i(call, "duration"));
        // 全天检测协议固定为 00:00–23:59，不透传调用方自定义时段。
        bean.setStartHour(0);
        bean.setStartMin(0);
        bean.setEndHour(23);
        bean.setEndMin(59);
        return bean;
    }

    private void timedReply(Reply result, DrinkReminderBean d) {
        if (d == null) return;
        Map<String, Object> r = success();
        r.put("isOpen", d.isOpen());
        r.put("duration", d.getRemindDuration());
        r.put("startHour", 0);
        r.put("startMin", 0);
        r.put("endHour", 23);
        r.put("endMin", 59);
        result.success(r);
    }

    // 全天检测统一走 SDK 3.2.2.2 setHealthMonitor/getHealthMonitor（单槽回调自动释放，
    // 无需 subscribeData/dispose 配对；指令字节与旧 setTimedXxxJL 系列完全一致——旧方法即本入口的别名）。
    private void getTimed(final Reply result, String type) {
        HealthMonitorType t = healthMonitorType(type);
        if (t == null) {
            result.error(-1, "unknown type: " + type);
            return;
        }
        DHBleSdk.INSTANCE.getHealthMonitor(t, new ReminderSettingCallback() {
            @Override public void onResult(DrinkReminderBean d) { timedReply(result, d); }
            @Override public void onFail(int e) { result.error(e, "getTimed failed"); }
            @Override public void onSuccess() {}
        });
    }

    private void setTimed(MethodCall call, final Reply result, String type) {
        HealthMonitorType t = healthMonitorType(type);
        if (t == null) {
            result.error(-1, "unknown type: " + type);
            return;
        }
        DHBleSdk.INSTANCE.setHealthMonitor(t, timedBean(call), new ReminderSettingCallback() {
            @Override public void onResult(DrinkReminderBean d) {}
            @Override public void onFail(int e) { result.error(e, "setTimed failed"); }
            @Override public void onSuccess() { result.success(success()); }
        });
    }

    /** Dart 层 timed type 字符串 → SDK HealthMonitorType。 */
    private static HealthMonitorType healthMonitorType(String type) {
        switch (type != null ? type : "") {
            case "hr": return HealthMonitorType.HEART_RATE;
            case "bo": return HealthMonitorType.BLOOD_OXYGEN;
            case "hrv": return HealthMonitorType.HRV;
            case "stress": return HealthMonitorType.STRESS;
            case "sugar": return HealthMonitorType.BLOOD_SUGAR;
            case "bp": return HealthMonitorType.BLOOD_PRESSURE;
            case "temp": return HealthMonitorType.BODY_TEMPERATURE;
            case "ppg": return HealthMonitorType.PPG;
            default: return null;
        }
    }

    // ==================== 闹钟 ====================

    private void getAlarm(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new AlarmCallback() {
            @Override public void onResult(List<AlarmRemainderBean> data) {
                JSONArray arr = new JSONArray();
                if (data != null) {
                    for (AlarmRemainderBean bean : data) {
                        if (bean == null) continue;
                        JSONObject item = new JSONObject();
                        item.put("alarmId", bean.getAlarmId());
                        item.put("startHour", bean.getStartHour());
                        item.put("startMin", bean.getStartMin());
                        item.put("isOpen", bean.isOpen());
                        int[] repeatModel = bean.getRepeatModel();
                        JSONArray repeats = new JSONArray();
                        if (repeatModel != null) for (int v : repeatModel) repeats.add(v);
                        item.put("repeats", repeats);
                        arr.add(item);
                    }
                }
                Map<String, Object> r = success();
                r.put("data", toCodecSafe(arr));
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int errorCode) { result.error(errorCode, "getAlarm failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() {
                // 设备中没有闹钟时只返回 3 字节 ACK，原生 SDK 因而只回调
                // onSuccess，不会回调 onResult(emptyList)。统一转换为空列表返回 Flutter。
                Map<String, Object> r = success();
                r.put("data", new ArrayList<>());
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.getAlarmRemindJL();
    }

    private void setAlarm(MethodCall call, final Reply result) {
        List<Map<String, Object>> alarms = call.argument("alarms");
        ArrayList<AlarmRemainderBean> params = new ArrayList<>();
        if (alarms != null) {
            for (Map<String, Object> item : alarms) {
                AlarmRemainderBean bean = new AlarmRemainderBean();
                bean.setAlarmId(asInt(item.get("alarmId")));
                bean.setStartHour(asInt(item.get("startHour")));
                bean.setStartMin(asInt(item.get("startMin")));
                bean.setOpen(Boolean.TRUE.equals(item.get("isOpen")));
                // 当前协议包不包含 alarmTag，对外不暴露无效字段。
                bean.setAlarmTag("");
                int[] repeatModel = new int[7];
                Object rep = item.get("repeats");
                if (rep instanceof List) {
                    List<?> rl = (List<?>) rep;
                    for (int r = 0; r < Math.min(7, rl.size()); r++) repeatModel[r] = asInt(rl.get(r));
                }
                bean.setRepeatModel(repeatModel);
                params.add(bean);
            }
        }
        DHBleSdk.INSTANCE.subscribeData(new AlarmCallback() {
            @Override public void onResult(List<AlarmRemainderBean> data) {}
            @Override public void onFail(int errorCode) { result.error(errorCode, "setAlarm failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setAlarmRemindJL(params);
    }

    private void deleteAllAlarm(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new AlarmCallback() {
            @Override public void onResult(List<AlarmRemainderBean> data) {}
            @Override public void onFail(int errorCode) { result.error(errorCode, "deleteAllAlarm failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.deleteAllAlarmRemindJL();
    }

    // ==================== 屏幕 ====================

    private void getRaiseBrightScreen(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new BrightCallback() {
            @Override public void onResult(BrightScreenBean d) {
                if (d == null) return;
                Map<String, Object> r = success();
                r.put("isOpen", d.isOpen());
                r.put("startHour", d.getStartHour());
                r.put("startMin", d.getStartMin());
                r.put("endHour", d.getEndHour());
                r.put("endMin", d.getEndMin());
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int e) { result.error(e, "getRaiseBrightScreen failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.getRaiseBrightScreenJL();
    }

    private void setRaiseBrightScreen(MethodCall call, final Reply result) {
        BrightScreenBean bean = new BrightScreenBean();
        bean.setOpen(b(call, "isOpen"));
        bean.setStartHour(i(call, "startHour"));
        bean.setStartMin(i(call, "startMin"));
        bean.setEndHour(i(call, "endHour"));
        bean.setEndMin(i(call, "endMin"));
        DHBleSdk.INSTANCE.subscribeData(new BrightCallback() {
            @Override public void onResult(BrightScreenBean d) {}
            @Override public void onFail(int e) { result.error(e, "setRaiseBrightScreen failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setRaiseBrightScreenJL(bean);
    }

    private void getBrightScreenTime(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new BrightTimeCallback() {
            @Override public void onResult(BrightScreenTimeBean d) {
                if (d == null) return;
                Map<String, Object> r = success();
                r.put("timeSecond", d.getTimeSecond());
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int e) {
                result.error(e, "getBrightScreenTime failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.getBrightScreenTimeJL();
    }

    private void setBrightScreenTime(MethodCall call, final Reply result) {
        BrightScreenTimeBean bean = new BrightScreenTimeBean();
        bean.setTimeSecond(i(call, "timeSecond"));
        DHBleSdk.INSTANCE.subscribeData(new BrightTimeCallback() {
            @Override public void onResult(BrightScreenTimeBean d) {}
            @Override public void onFail(int e) { result.error(e, "setBrightScreenTime failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setBrightScreenTimeJL(bean);
    }

    private void getBrightScreenSleepTime(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new BrightTimeCallback() {
            @Override public void onResult(BrightScreenTimeBean d) {
                if (d == null) return;
                Map<String, Object> r = success();
                r.put("isOpen", d.isOpen());
                r.put("startHour", d.getStartHour());
                r.put("startMin", d.getStartMin());
                r.put("endHour", d.getEndHour());
                r.put("endMin", d.getEndMin());
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int e) {
                result.error(e, "getBrightScreenSleepTime failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.getRingBrightScreenSleepTime();
    }

    private void setBrightScreenSleepTime(MethodCall call, final Reply result) {
        BrightScreenTimeBean bean = new BrightScreenTimeBean();
        bean.setOpen(b(call, "isOpen"));
        bean.setStartHour(i(call, "startHour"));
        bean.setStartMin(i(call, "startMin"));
        bean.setEndHour(i(call, "endHour"));
        bean.setEndMin(i(call, "endMin"));
        DHBleSdk.INSTANCE.subscribeData(new BrightTimeCallback() {
            @Override public void onResult(BrightScreenTimeBean d) {}
            @Override public void onFail(int e) { result.error(e, "setBrightScreenSleepTime failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setRingBrightScreenSleepTime(bean);
    }

    private void getRingLedLevel(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new BrightLedLevelCallback() {
            @Override public void onResult(BrightScreenLedBean d) {
                if (d == null) return;
                Map<String, Object> r = success();
                r.put("isOpen", d.isOpen());
                r.put("lcdLevel", d.getLcdLevel());
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int e) {
                result.error(e, "getRingLedLevel failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.getRingLedLevel();
    }

    private void setRingLedLevel(MethodCall call, final Reply result) {
        BrightScreenLedBean bean = new BrightScreenLedBean();
        bean.setOpen(b(call, "isOpen"));
        bean.setLcdLevel(i(call, "lcdLevel"));
        DHBleSdk.INSTANCE.subscribeData(new BrightLedLevelCallback() {
            @Override public void onResult(BrightScreenLedBean d) {}
            @Override public void onFail(int e) { result.error(e, "setRingLedLevel failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setRingLedLevel(bean);
    }

    // ==================== 视频 HID ====================

    private void getVideoHid(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new VideoHidCallback() {
            @Override public void onResult(VideoHidBean d) {
                if (d == null) return;
                Map<String, Object> r = success();
                r.put("hidOpen", d.getHidOpen());
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int e) {
                result.error(e, "getVideoHid failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.getVideoHidJL();
    }

    private void setVideoHid(MethodCall call, final Reply result) {
        VideoHidBean bean = new VideoHidBean();
        bean.setHidOpen(i(call, "hidOpen"));
        DHBleSdk.INSTANCE.subscribeData(new VideoHidCallback() {
            @Override public void onResult(VideoHidBean d) {}
            @Override public void onFail(int e) { result.error(e, "setVideoHid failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setVideoHidJL(bean);
    }

    // ==================== 佩戴方向 ====================

    private void getRingWearDir(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new WearHandCallback() {
            @Override public void onSuccess() {}
            @Override public void onResult(FactoryInBean d) {
                if (d != null) {
                    Map<String, Object> r = success();
                    r.put("isRight", d.isOpen() == 1);
                    result.success(r);
                }
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int e) { result.error(e, "getRingWearDir failed"); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.getRingWearDir();
    }

    private void setRingWearHand(MethodCall call, final Reply result) {
        boolean isRight = b(call, "isRight");
        DHBleSdk.INSTANCE.subscribeData(new WearHandCallback() {
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onResult(FactoryInBean d) {}
            @Override public void onFail(int e) { result.error(e, "setRingWearHand failed"); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setRingWearHand(isRight);
    }

    // ==================== 振动 ====================

    private void getVibrationCount(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new VibrationCountCallback() {
            @Override public void onSuccess() {}
            @Override public void onResult(BrightVibrationBean d) {
                if (d != null) {
                    Map<String, Object> r = success();
                    r.put("count", d.getCount());
                    r.put("level", d.getLevel());
                    result.success(r);
                }
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int e) { result.error(e, "getVibrationCount failed"); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.getVibrationCount();
    }

    private void setVibrationCount(MethodCall call, final Reply result) {
        int level = i(call, "level");
        int count = i(call, "count");
        DHBleSdk.INSTANCE.subscribeData(new VibrationCountCallback() {
            @Override public void onResult(BrightVibrationBean d) {}
            @Override public void onFail(int e) { result.error(e, "setVibrationCount failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setVibrationCount(level, count);
    }

    private void getAlarmVibrationDuration(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new AlarmVibrationDurationCallback() {
            @Override public void onResult(Integer data) {
                Map<String, Object> r = success();
                r.put("duration", data);
                result.success(r);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int e) { result.error(e, "getAlarmVibrationDuration failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.getAlarmVibrationDuration();
    }

    private void setAlarmVibrationDuration(MethodCall call, final Reply result) {
        int duration = i(call, "duration");
        DHBleSdk.INSTANCE.subscribeData(new AlarmVibrationDurationCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int e) { result.error(e, "setAlarmVibrationDuration failed"); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onSuccess() { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
        });
        DHBleSdk.INSTANCE.setAlarmVibrationDuration(duration);
    }

    private void getVibrationInterval(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new VibrationIntervalCallback() {
            @Override public void onResult(Integer data) {
                Map<String, Object> response = success();
                response.put("intervalMs", data != null ? data : 0);
                result.success(response);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getVibrationInterval failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.getVibrationInterval();
    }

    private void setVibrationInterval(MethodCall call, final Reply result) {
        int intervalMs = i(call, "intervalMs");
        DHBleSdk.INSTANCE.subscribeData(new VibrationIntervalCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "setVibrationInterval failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.setVibrationInterval(intervalMs);
    }

    private void startHeartRateCalibration(final Reply result) {
        registerPersistentCallbacks();
        DHBleSdk.INSTANCE.subscribeData(new FactoryTestCallback() {
            @Override public void onResult(long[] data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "startHeartRateCalibration failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.startFactoryTest(0x15);
    }

    // SDK 2.260922 起 get/setFallDetect 直接携带回调（原无参+subscribeData 重载已删除）
    private void getFallDetect(final Reply result) {
        DHBleSdk.INSTANCE.getFallDetect(new FallDetectCallback() {
            @Override public void onResult(Integer data) {
                Map<String, Object> response = success();
                response.put("enabled", data != null && data == 1);
                result.success(response);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getFallDetect failed");
            }
            @Override public void onSuccess() {}
        });
    }

    private void setFallDetect(MethodCall call, final Reply result) {
        DHBleSdk.INSTANCE.setFallDetect(b(call, "enabled"), new FallDetectCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "setFallDetect failed");
            }
            @Override public void onSuccess() {
                result.success(success());
            }
        });
    }

    private void getCountReminderInterval(final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new CountReminderIntervalCallback() {
            @Override public void onResult(Integer data) {
                Map<String, Object> response = success();
                response.put("intervalMinutes", data != null ? data : 0);
                result.success(response);
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getCountReminderInterval failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {}
        });
        DHBleSdk.INSTANCE.getCountReminderInterval();
    }

    private void setCountReminderInterval(MethodCall call, final Reply result) {
        DHBleSdk.INSTANCE.subscribeData(new CountReminderIntervalCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "setCountReminderInterval failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.setCountReminderInterval(i(call, "intervalMinutes"));
    }

    // ---- 久坐 / 喝水提醒（时段真实可配置，区别于全天检测的固定 00:00–23:59）----

    private void getSedentaryRemind(final Reply result) {
        DHBleSdk.INSTANCE.getSedentaryRemind(new ReminderSettingCallback() {
            @Override public void onResult(DrinkReminderBean d) { reminderReply(result, d); }
            @Override public void onFail(int e) { result.error(e, "getSedentaryRemind failed"); }
            @Override public void onSuccess() {}
        });
    }

    private void setSedentaryRemind(MethodCall call, final Reply result) {
        DHBleSdk.INSTANCE.setSedentaryRemind(reminderBean(call), new ReminderSettingCallback() {
            @Override public void onResult(DrinkReminderBean d) {}
            @Override public void onFail(int e) { result.error(e, "setSedentaryRemind failed"); }
            @Override public void onSuccess() { result.success(success()); }
        });
    }

    private void getDrinkRemind(final Reply result) {
        DHBleSdk.INSTANCE.getDrinkRemind(new ReminderSettingCallback() {
            @Override public void onResult(DrinkReminderBean d) { reminderReply(result, d); }
            @Override public void onFail(int e) { result.error(e, "getDrinkRemind failed"); }
            @Override public void onSuccess() {}
        });
    }

    private void setDrinkRemind(MethodCall call, final Reply result) {
        DHBleSdk.INSTANCE.setDrinkRemind(reminderBean(call), new ReminderSettingCallback() {
            @Override public void onResult(DrinkReminderBean d) {}
            @Override public void onFail(int e) { result.error(e, "setDrinkRemind failed"); }
            @Override public void onSuccess() { result.success(success()); }
        });
    }

    /** 久坐/喝水提醒入参：时段真实下发，不强制 00:00–23:59。 */
    private DrinkReminderBean reminderBean(MethodCall call) {
        DrinkReminderBean bean = new DrinkReminderBean();
        bean.setOpen(b(call, "isOpen"));
        bean.setStartHour(i(call, "startHour"));
        bean.setStartMin(i(call, "startMin"));
        bean.setEndHour(i(call, "endHour"));
        bean.setEndMin(i(call, "endMin"));
        bean.setRemindDuration(i(call, "intervalMinutes"));
        return bean;
    }

    private void reminderReply(Reply result, DrinkReminderBean d) {
        if (d == null) {
            result.error(-2, "reminder returned no data");
            return;
        }
        Map<String, Object> r = success();
        r.put("isOpen", d.isOpen());
        r.put("startHour", d.getStartHour());
        r.put("startMin", d.getStartMin());
        r.put("endHour", d.getEndHour());
        r.put("endMin", d.getEndMin());
        r.put("intervalMinutes", d.getRemindDuration());
        result.success(r);
    }

    private void controlSensorRaw(MethodCall call, final Reply result) {
        registerPersistentCallbacks();
        DHBleSdk.INSTANCE.subscribeData(new SensorRawControlCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "controlSensorRaw failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.ringControlSensorRaw(
                b(call, "enabled") ? 1 : 2,
                i(call, "sensorType"));
    }

    private void getSensorRawHistory(final Reply result) {
        final List<Object> packets = new ArrayList<>();
        DHBleSdk.INSTANCE.subscribeData(new SensorHistoryRawCallback() {
            @Override public void onResult(List<SensorHistoryRawBean> data) {
                if (data == null) return;
                for (SensorHistoryRawBean item : data) {
                    if (item != null) packets.add(toCodecSafe(sensorHistoryRawPayload(item)));
                }
            }
            @Override public void onFail(int errorCode) {
                result.error(errorCode, "getSensorRawHistory failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                Map<String, Object> response = success();
                response.put("data", packets);
                result.success(response);
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.ringGetHistorySensorRaw();
    }

    // ==================== 消息推送（Android 专用）====================

    private void pushMessage(MethodCall call, final Reply result) {
        MsgPushBean bean = new MsgPushBean();
        bean.setAppId(s(call, "appId"));
        bean.setTitle(s(call, "title"));
        bean.setContent(s(call, "content"));
        if (call.argument("msgType") != null) bean.setMsgType(i(call, "msgType"));
        if (call.argument("timeMill") != null) bean.setTimeMill(l(call, "timeMill"));
        DHBleSdk.INSTANCE.subscribeData(new MsgPushSettingCallback() {
            @Override public void onResult(Integer data) {}
            @Override public void onFail(int e) {
                result.error(e, "pushMessage failed");
                DHBleSdk.INSTANCE.dispose(this);
            }
            @Override public void onSuccess() {
                result.success(success());
                DHBleSdk.INSTANCE.dispose(this);
            }
        });
        DHBleSdk.INSTANCE.setPushMsgJL(bean);
    }

    /** 用 CommonStatusCallback 统一回执的 set 类。 */
    private void statusReply(final Reply result, final String failMsg) {
        DHBleSdk.INSTANCE.subscribeStatus(new CommonStatusCallback() {
            @Override public void onSuccess(int msgId) { result.success(success()); DHBleSdk.INSTANCE.dispose(this); }
            @Override public void onFail(int msgId, int errorCode) { result.error(errorCode, failMsg); DHBleSdk.INSTANCE.dispose(this); }
        });
    }

    // ==================== 音乐控制（Android 专用，连接就绪后自动启用）====================

    void enableMusicControl() {
        if (musicControlEventCallback != null) {
            DHBleSdk.INSTANCE.dispose(musicControlEventCallback);
            musicControlEventCallback = null;
        }
        musicControlEventCallback = new MusicPushSettingCallback() {
            @Override public void onSuccess() {}
            @Override public void onFail(int errorCode) {}
            @Override public void onResult(Integer data) {
                if (data == null) return;
                String action;
                switch (data) {
                    case 1: action = "musicPlay"; break;
                    case 2: action = "musicPause"; break;
                    // Android SDK 文档的 prev/next 定义相反；按设备实际动作统一。
                    case 3: action = "musicNext"; break;
                    case 4: action = "musicPrev"; break;
                    case 5: action = "musicVolumeUp"; break;
                    case 6: action = "musicVolumeDown"; break;
                    default: return;
                }
                dispatchMusicControl(data);
                JSONObject eventData = new JSONObject();
                eventData.put("keyType", 0);
                eventData.put("touchType", 0);
                eventData.put("action", action);
                fireEvent("rwfit:touchEvent", eventData);
            }
        };
        DHBleSdk.INSTANCE.subscribeData(musicControlEventCallback);
    }

    private void dispatchMusicControl(int code) {
        Context ctx = activity != null ? activity.getApplicationContext() : null;
        if (ctx == null) return;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        switch (code) {
            case 1: sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY); break;
            case 2: sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE); break;
            // 设备端 prev/next 与系统媒体键语义相反，此处交换：3=next, 4=prev
            case 3: sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT); break;
            case 4: sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS); break;
            case 5: am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); break;
            case 6: am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); break;
            default: break;
        }
    }

    private void sendMediaKey(AudioManager am, int keyCode) {
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
    }


    private void registerPersistentCallbacks() {
        if (callControlEventCallback == null) {
            callControlEventCallback = new CallRemindCallback() {
                @Override public void onResult(Integer data) {
                    if (data == null) return;
                    String action;
                    if (data == 1) {
                        action = "answer";
                    } else if (data == 2) {
                        action = "reject";
                    } else {
                        action = "unknown";
                    }
                    JSONObject event = new JSONObject();
                    event.put("action", action);
                    event.put("rawValue", data);
                    fireEvent("rwfit:callControl", event);
                }
                @Override public void onFail(int errorCode) {}
                @Override public void onSuccess() {}
            };
            DHBleSdk.INSTANCE.subscribeData(callControlEventCallback);
        }

        if (healthAlertEventCallback == null) {
            healthAlertEventCallback = new HrBoActualReminderCallback() {
                @Override public void onResult(HrBoActualReminderBean data) {
                    if (data == null) return;
                    JSONObject event = new JSONObject();
                    event.put("type", data.getType());
                    event.put("value", data.getRemindValue());
                    fireEvent("rwfit:healthAlert", event);
                }
                @Override public void onFail(int errorCode) {}
                @Override public void onSuccess() {}
            };
            DHBleSdk.INSTANCE.subscribeData(healthAlertEventCallback);
        }

        if (devicePushListener == null) {
            devicePushListener = new OnDevicePushListener() {
                @Override public void onPush(PushData data) {
                    if (data == null) return;
                    if (data.getType() == DevicePushType.TOUCH_EVENT) {
                        if (!(data.getValue() instanceof TouchEventBean)) return;
                        TouchEventBean bean = (TouchEventBean) data.getValue();
                        JSONObject event = new JSONObject();
                        event.put("keyType", bean.getKeyType());
                        event.put("touchType", bean.getTouchType());
                        event.put("action", touchAction(bean.getKeyType(), bean.getTouchType()));
                        fireEvent("rwfit:touchEvent", event);
                        return;
                    }
                    if (data.getType() == DevicePushType.COUNT_CONTROL) {
                        if (data.getValue() instanceof Boolean) {
                            fireEvent("rwfit:countControl", "armed", data.getValue());
                        }
                        return;
                    }
                    if (data.getType() == DevicePushType.MUSLIM_COUNT) {
                        // 赞念计数实时推送（原 HealthDataSyncBean 路径已移除，统一走 0x21 推送）
                        if (!(data.getValue() instanceof MuslimCountItemBean)) return;
                        MuslimCountItemBean item = (MuslimCountItemBean) data.getValue();
                        JSONObject event = new JSONObject();
                        event.put("dataType", 10);
                        event.put("dataValue", item.getCount());
                        event.put("time", item.getTimeMills());
                        fireEvent("rwfit:healthData", event);
                        return;
                    }
                    if (data.getType() == DevicePushType.RECORD_STATUS) {
                        // 录音状态实时推送（iOS 无对应推送，App 层轮询 getRecordStatus 兜底）
                        if (!(data.getValue() instanceof RecordStatusBean)) return;
                        RecordStatusBean status = (RecordStatusBean) data.getValue();
                        JSONObject event = new JSONObject();
                        event.put("status", status.getStatus());
                        event.put("recording", status.isRecording());
                        event.put("startTime", status.getStartTime());
                        event.put("duration", status.getDuration());
                        event.put("totalCapacity", status.getTotalCapacity());
                        event.put("remainingCapacity", status.getRemainingCapacity());
                        fireEvent("rwfit:recordStatus", event);
                        return;
                    }
                    if (data.getType() == DevicePushType.POWER) {
                        // 电量与充电状态推送（与 getPower 查询同实体；powerStatus 1=充电中）
                        if (!(data.getValue() instanceof PowerBean)) return;
                        PowerBean bean = (PowerBean) data.getValue();
                        JSONObject event = new JSONObject();
                        event.put("power", bean.getPower());
                        event.put("charging", bean.getPowerStatus() == 1);
                        fireEvent("rwfit:batteryChanged", event);
                    }
                }
            };
            DHBleSdk.INSTANCE.addOnDevicePushListener(devicePushListener);
        }

        if (factoryTestCallback == null) {
            factoryTestCallback = new FactoryTestCallback() {
                @Override public void onResult(long[] data) {
                    if (data == null || data.length < 2) return;
                    JSONObject event = new JSONObject();
                    event.put("testMode", data[0]);
                    event.put("result", data[1]);
                    fireEvent("rwfit:heartRateCalibration", event);
                }
                @Override public void onFail(int errorCode) {}
                @Override public void onSuccess() {}
            };
            DHBleSdk.INSTANCE.subscribeData(factoryTestCallback);
        }

        if (sensorRawDataCallback == null) {
            sensorRawDataCallback = new SensorRawDataCallback() {
                @Override public void onResult(SensorRawDataBean data) {
                    if (data != null) {
                        fireEvent("rwfit:sensorRawData", sensorRawPayload(data));
                    }
                }
                @Override public void onFail(int errorCode) {}
                @Override public void onSuccess() {}
            };
            DHBleSdk.INSTANCE.subscribeData(sensorRawDataCallback);
        }

        if (sensorRawControlCallback == null) {
            sensorRawControlCallback = new SensorRawControlCallback() {
                @Override public void onResult(Integer data) {
                    JSONObject event = new JSONObject();
                    event.put("reason", data != null ? data : 0);
                    fireEvent("rwfit:sensorRawStopped", event);
                }
                @Override public void onFail(int errorCode) {}
                @Override public void onSuccess() {}
            };
            DHBleSdk.INSTANCE.subscribeData(sensorRawControlCallback);
        }
    }

    private void disposePersistentCallbacks() {
        compositeSession = null;
        // 引擎拆除：会话状态复位；挂起的停止请求不再回复（Dart 侧已随引擎销毁）
        measureSessionStarting = false;
        measureSessionActive = false;
        synchronized (pendingStopReplies) {
            pendingStopReplies.clear();
        }
        if (workoutRealtimeCallback != null) {
            DHBleSdk.INSTANCE.dispose(workoutRealtimeCallback);
            workoutRealtimeCallback = null;
        }
        if (takePhotoEventCallback != null) {
            DHBleSdk.INSTANCE.dispose(takePhotoEventCallback);
            takePhotoEventCallback = null;
        }
        if (musicControlEventCallback != null) {
            DHBleSdk.INSTANCE.dispose(musicControlEventCallback);
            musicControlEventCallback = null;
        }
        if (callControlEventCallback != null) {
            DHBleSdk.INSTANCE.dispose(callControlEventCallback);
            callControlEventCallback = null;
        }
        if (healthAlertEventCallback != null) {
            DHBleSdk.INSTANCE.dispose(healthAlertEventCallback);
            healthAlertEventCallback = null;
        }
        if (devicePushListener != null) {
            DHBleSdk.INSTANCE.removeOnDevicePushListener(devicePushListener);
            devicePushListener = null;
        }
        if (factoryTestCallback != null) {
            DHBleSdk.INSTANCE.dispose(factoryTestCallback);
            factoryTestCallback = null;
        }
        if (sensorRawDataCallback != null) {
            DHBleSdk.INSTANCE.dispose(sensorRawDataCallback);
            sensorRawDataCallback = null;
        }
        if (sensorRawControlCallback != null) {
            DHBleSdk.INSTANCE.dispose(sensorRawControlCallback);
            sensorRawControlCallback = null;
        }
    }

    private String touchAction(int keyType, int touchType) {
        if (keyType == 2) return "fallDetected";
        if (keyType != 1) return "unknown";
        switch (touchType) {
            case 1: return "singleTap";
            case 2: return "doubleTap";
            case 3: return "tripleTap";
            case 4: return "longPress";
            case 5: return "swing";
            default: return "unknown";
        }
    }

    private JSONObject sensorRawPayload(SensorRawDataBean data) {
        JSONObject payload = new JSONObject();
        payload.put("type", data.getType());
        if (data.getTimestamp() > 0) {
            payload.put("timestampSec", data.getTimestamp());
        }
        putSensorRawLists(
                payload,
                data.getPpgDataList(),
                data.getAccDataList(),
                data.getPpgRedDataList(),
                data.getIrDataList());

        JSONArray sleep = new JSONArray();
        List<long[]> sleepData = data.getSleepDataList();
        if (sleepData != null) {
            for (long[] item : sleepData) {
                if (item == null || item.length < 2) continue;
                JSONObject sample = new JSONObject();
                sample.put("timestampSec", item[0]);
                sample.put("mode", item[1]);
                sleep.add(sample);
            }
        }
        payload.put("sleep", sleep);
        return payload;
    }

    private JSONObject sensorHistoryRawPayload(SensorHistoryRawBean data) {
        JSONObject payload = new JSONObject();
        payload.put("type", data.getType());
        payload.put("sequence", data.getSequence());
        putSensorRawLists(
                payload,
                data.getPpgDataList(),
                data.getAccDataList(),
                data.getPpgRedDataList(),
                data.getIrDataList());
        payload.put("sleep", new JSONArray());
        return payload;
    }

    private void putSensorRawLists(
            JSONObject payload,
            List<Integer> ppg,
            List<SensorRawDataBean.AccRawItem> acc,
            List<Integer> ppgRed,
            List<Integer> ir) {
        payload.put("ppg", ppg != null ? ppg : new ArrayList<>());
        payload.put("ppgRed", ppgRed != null ? ppgRed : new ArrayList<>());
        payload.put("ir", ir != null ? ir : new ArrayList<>());

        JSONArray accPayload = new JSONArray();
        if (acc != null) {
            for (SensorRawDataBean.AccRawItem item : acc) {
                if (item == null) continue;
                JSONObject sample = new JSONObject();
                sample.put("x", item.getX());
                sample.put("y", item.getY());
                sample.put("z", item.getZ());
                accPayload.add(sample);
            }
        }
        payload.put("acc", accPayload);
    }

    // ==================== 事件转发 ====================

    void fireEvent(String eventName, JSONObject rawData) {
        JSONObject data = rawData != null ? rawData : new JSONObject();
        data.put("event", eventName);
        final Object safe = toCodecSafe(data);
        main.post(() -> {
            if (eventSink != null) eventSink.success(safe);
        });
    }

    /** OTA 旧代码 key/value 形式：key==null → 空对象（成功 {}）。 */
    void fireEvent(String eventName, String key, Object value) {
        JSONObject o = new JSONObject();
        if (key != null) o.put(key, value);
        fireEvent(eventName, o);
    }

    // ==================== 工具 ====================

    private static Map<String, Object> success() {
        Map<String, Object> m = new HashMap<>();
        m.put("code", 0);
        m.put("msg", "success");
        return m;
    }

    // 入参安全提取（MethodCall.argument 缺省返回 null）
    private int i(MethodCall c, String k) { Integer v = c.argument(k); return v != null ? v : 0; }
    private long l(MethodCall c, String k) { Object v = c.argument(k); return v instanceof Number ? ((Number) v).longValue() : 0L; }
    private float f(MethodCall c, String k) { Object v = c.argument(k); return v instanceof Number ? ((Number) v).floatValue() : 0f; }
    private boolean b(MethodCall c, String k) { Boolean v = c.argument(k); return v != null && v; }
    private String s(MethodCall c, String k) { Object v = c.argument(k); return v instanceof String ? (String) v : ""; }
    private static int asInt(Object v) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt((String) v); } catch (NumberFormatException ignored) {}
        }
        return 0;
    }

    /** JSONObject/JSONArray → StandardMessageCodec 可序列化的 Map/List（递归）。 */
    static Object toCodecSafe(Object v) {
        if (v instanceof JSONObject) {
            Map<String, Object> m = new HashMap<>();
            for (String k : ((JSONObject) v).keySet()) {
                m.put(k, toCodecSafe(((JSONObject) v).get(k)));
            }
            return m;
        } else if (v instanceof JSONArray) {
            List<Object> l = new ArrayList<>();
            for (Object e : (JSONArray) v) l.add(toCodecSafe(e));
            return l;
        }
        return v;
    }

    /** MethodChannel 结果必须在主线程回、且只回一次。 */
    private static final class Reply {
        private final Result result;
        private final Handler main;
        private boolean done;

        Reply(Result result, Handler main) {
            this.result = result;
            this.main = main;
        }

        void success(final Object data) {
            if (done) return;
            done = true;
            main.post(() -> result.success(data));
        }

        /**
         * 失败也走 success 回一个 {code!=0, msg} Map —— 与 Dart callAsync 的
         * "读 result['code']、非 0 抛 RwfitException" 契约一致（不要用 result.error，
         * 否则 Dart 侧拿到的是 PlatformException 而非 RwfitException）。
         */
        void error(final int code, final String msg) {
            if (done) return;
            done = true;
            final Map<String, Object> m = new HashMap<>();
            m.put("code", code);
            m.put("msg", msg);
            main.post(() -> result.success(m));
        }

        void notImplemented() {
            if (done) return;
            done = true;
            main.post(result::notImplemented);
        }
    }
}
