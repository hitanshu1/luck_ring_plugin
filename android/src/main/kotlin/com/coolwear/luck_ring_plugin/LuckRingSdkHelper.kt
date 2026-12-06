package com.coolwear.luck_ring_plugin

import android.content.Context
import io.flutter.plugin.common.MethodChannel
import java.util.ArrayList
import java.util.HashMap
import ce.com.cenewbluesdk.proxy.sdkhelper.BluetoothHelper
import ce.com.cenewbluesdk.entity.k6.K6_Action
import ce.com.cenewbluesdk.CEBC
import ce.com.cenewbluesdk.entity.k6.K6_HeartStruct
import ce.com.cenewbluesdk.entity.k6.K6_DATA_TYPE_REAL_O2
import ce.com.cenewbluesdk.entity.k6.K6_DATA_TYPE_REAL_BP
import ce.com.cenewbluesdk.entity.k6.K6_DevInfoStruct
import ce.com.cenewbluesdk.entity.k6.K6_DATA_TYPE_BATTERY_INFO
import ce.com.cenewbluesdk.entity.k6.K6_Sport
import ce.com.cenewbluesdk.entity.K6_sleepData
import ce.com.cenewbluesdk.proxy.interfaces.K6BleDataResult
import ce.com.cenewbluesdk.entity.MyBleDevice
import ce.com.cenewbluesdk.proxy.interfaces.OnScanDevListener
import ce.com.cenewbluesdk.proxy.interfaces.OnBlueScanCompleteListener
import android.bluetooth.le.ScanResult

object LuckRingSdkHelper {

    private var context: Context? = null
    private var scanCallback: ((List<Map<String, Any?>>) -> Unit)? = null
    private val deviceList = ArrayList<Map<String, Any?>>()
    private val deviceMap = mutableMapOf<String, MyBleDevice>()

    private val healthData = HealthDataCollector()
    private var getHealthDataResult: MethodChannel.Result? = null
    private var healthDataTimeoutRunnable: Runnable? = null

    private val scanListener = object : OnScanDevListener {
        override fun onFindDev(scanRecord: ScanResult?) {
            // Single device - onFindDevList provides aggregated list
        }

        override fun onFindDevList(
            scanRecord: ScanResult?,
            devList: MutableList<MyBleDevice>?,
            myBleDevice: MyBleDevice?
        ) {
            val list = devList?.mapNotNull { dev ->
                dev?.let {
                    val map = toDeviceMap(it)
                    val addr = map["address"] as? String ?: ""
                    if (addr.isNotEmpty()) deviceMap[addr] = it
                    map
                }
            } ?: emptyList()
            synchronized(deviceList) {
                this@LuckRingSdkHelper.deviceList.clear()
                this@LuckRingSdkHelper.deviceList.addAll(list)
            }
            scanCallback?.invoke(ArrayList(this@LuckRingSdkHelper.deviceList))
        }
    }

    private fun toDeviceMap(dev: MyBleDevice): Map<String, Any?> {
        val btAddress = dev.getmBluetoothDevice()?.address
        val macId = dev.macId
        // Prefer macId: SDK extracts real MAC from scan record; btAddress may be masked on Android 12+
        val address = when {
            !macId.isNullOrBlank() && isValidMac(macId) -> macId
            !btAddress.isNullOrBlank() && isValidMac(btAddress) -> btAddress
            !macId.isNullOrBlank() -> macId
            else -> btAddress ?: ""
        }
        // rssi comes straight off MyBleDevice, so it needs no join against the
        // scan record (whose address is masked on Android 12+). 0 means the SDK
        // had no reading yet; report null rather than a bogus 0 dBm.
        val rssi = dev.rssi.takeIf { it != 0 }
        return mapOf(
            "name" to (dev.name ?: "Unknown"),
            "address" to address,
            "deviceId" to (macId ?: btAddress ?: ""),
            "rssi" to rssi
        )
    }

    private fun isValidMac(addr: String): Boolean {
        if (addr.length != 17) return false
        if (addr == "02:00:00:00:00:00") return false
        return addr.matches(Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$"))
    }

    fun initialized(ctx: Context) {
        val appCtx = ctx.applicationContext
        context = appCtx
        try {
            ce.com.cenewbluesdk.proxy.BleFactory.getInstance(appCtx)
        } catch (t: Throwable) {
            android.util.Log.e("LuckRing", "BleFactory init error", t)
        }
        try {
            ce.com.cenewbluesdk.BleContentProvider.CEBlueSharedPreference.getInstance(appCtx)
        } catch (t: Throwable) {
            android.util.Log.e("LuckRing", "CEBlueSharedPreference init error", t)
        }
        try {
            BluetoothHelper.getInstance().init(appCtx)
        } catch (t: Throwable) {
            android.util.Log.e("LuckRing", "BluetoothHelper init error", t)
        }
        try {
            BluetoothHelper.getInstance().initProxy(appCtx)
        } catch (t: Throwable) {
            android.util.Log.e("LuckRing", "BluetoothHelper initProxy error", t)
        }
    }

    fun startScan(timeoutMs: Int, onDevices: (List<Map<String, Any?>>) -> Unit) {
        context ?: return
        deviceList.clear()
        deviceMap.clear()
        scanCallback = onDevices
        try {
            BluetoothHelper.getInstance().scanningDeviceInit(context!!, scanListener)
            BluetoothHelper.getInstance().setScanTimeOut(timeoutMs)
            BluetoothHelper.getInstance().setBlueScanComplete(object : OnBlueScanCompleteListener {
                override fun onBlueScanComplete() {
                    scanCallback?.invoke(ArrayList(deviceList))
                    scanCallback = null
                }
            })
            BluetoothHelper.getInstance().startScan()
        } catch (e: Exception) {
            android.util.Log.e("LuckRing", "startScan failed", e)
            scanCallback?.invoke(emptyList())
            scanCallback = null
        }
    }

    fun stopScan() {
        try {
            BluetoothHelper.getInstance().stopScan()
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "stopScan failed", e)
        }
        scanCallback = null
    }

    fun connect(address: String, result: MethodChannel.Result) {
        val rcv = try { BluetoothHelper.getInstance().getRcvDataManager() } catch (e: Exception) { null }
        if (rcv == null) {
            result.error("NOT_INITIALIZED", "BluetoothHelper not initialized", null)
            return
        }
        val connKey = K6_Action.RCVD.RCVD_BLUE_CONNECT_STATE_CHANGE
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var resolved = false

        val listener = object : K6BleDataResult<Int> {
            override fun bleDataResult(status: Int?): Boolean {
                if (resolved) return false
                when (status) {
                    K6_Action.RCVD.BLUE_CONNECTED -> {
                        resolved = true
                        try {
                            BluetoothHelper.getInstance().devicePairFinish(1)
                            BluetoothHelper.getInstance().setEnableGsDataTrans(true)
                        } catch (e: Exception) {
                            android.util.Log.e("LuckRing", "Error enabling data trans", e)
                        }
                        handler.post {
                            try { result.success(true) } catch (_: Exception) {}
                        }
                    }
                    K6_Action.RCVD.BLUE_DISCONNECT -> {
                        resolved = true
                        handler.post {
                            try { result.success(false) } catch (_: Exception) {}
                        }
                    }
                }
                return false
            }
        }
        try {
            rcv.addBleDataResultListener(connKey, listener)
        } catch (e: Exception) {
            android.util.Log.e("LuckRing", "addBleDataResultListener error", e)
        }

        try {
            val btDevice = deviceMap[address]?.getmBluetoothDevice()
            val useBtDevice = btDevice != null && !isValidMac(address)
            if (useBtDevice && !connectViaBluetoothDevice(btDevice)) {
                BluetoothHelper.getInstance().connectDev(address, "")
            } else if (!useBtDevice) {
                BluetoothHelper.getInstance().connectDev(address, "")
            }
        } catch (e: Exception) {
            android.util.Log.e("LuckRing", "connectDev failed", e)
        }

        handler.postDelayed({
            if (!resolved) {
                resolved = true
                try { result.success(false) } catch (_: Exception) {}
            }
        }, 15000)
    }

    private fun connectViaBluetoothDevice(device: android.bluetooth.BluetoothDevice): Boolean {
        return try {
            val helper = BluetoothHelper.getInstance()
            val util = helper.javaClass.getMethod("getConnectUtil").invoke(helper)
            val method = util?.javaClass?.methods?.find {
                it.name == "connectDevice" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == android.bluetooth.BluetoothDevice::class.java
            }
            method?.invoke(util, device)
            true
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "connectDevice(BluetoothDevice) failed", e)
            false
        }
    }

    fun disconnect() {
        try {
            BluetoothHelper.getInstance().disConnect()
        } catch (t: Throwable) {
            android.util.Log.w("LuckRing", "disconnect failed", t)
        }
    }

    fun isConnected(): Boolean = try {
        val helper = BluetoothHelper.getInstance()
        val isOk = helper.isConnectOk()
        if (!isOk) {
            false
        } else {
            val ctx = context
            if (ctx != null) {
                val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
                if (bm?.adapter?.isEnabled != true) {
                    false
                } else {
                    val k6Proxy = try { ce.com.cenewbluesdk.proxy.BleFactory.getInstance().k6Proxy } catch (_: Throwable) { null }
                    val connUtil = try { k6Proxy?.connectUtil } catch (_: Throwable) { null }
                    val currState = try { connUtil?.currConnectState ?: -1 } catch (_: Throwable) { -1 }
                    currState == K6_Action.RCVD.BLUE_CONNECTED || isOk
                }
            } else {
                isOk
            }
        }
    } catch (e: Throwable) {
        false
    }

    fun getHealthData(result: MethodChannel.Result) {
        try {
            if (!isConnected()) {
                result.success(mapOf("errorMessage" to "Device not connected"))
                return
            }

            healthData.clear()
            getHealthDataResult = result
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            healthDataTimeoutRunnable?.let { handler.removeCallbacks(it) }

            try {
                registerHealthListeners()
            } catch (t: Throwable) {
                android.util.Log.e("LuckRing", "Error registering health listeners", t)
            }

            try {
                BluetoothHelper.getInstance().synDevData()
            } catch (t: Throwable) {
                android.util.Log.e("LuckRing", "Error calling synDevData", t)
            }

            try {
                val sendData = try { BluetoothHelper.getInstance().getSendBlueData() } catch (_: Throwable) { null }
                try { sendData?.sendHeartRateSwitch(CEBC.OPENSTATUS.OPEN) } catch (t: Throwable) {
                    android.util.Log.w("LuckRing", "sendHeartRateSwitch OPEN error", t)
                }
                try { sendData?.sendBloodOxygenDetection(CEBC.OPENSTATUS.OPEN) } catch (t: Throwable) {
                    android.util.Log.w("LuckRing", "sendBloodOxygenDetection OPEN error", t)
                }
                try { sendData?.sendBloodPressureDetection(CEBC.OPENSTATUS.OPEN) } catch (t: Throwable) {
                    android.util.Log.w("LuckRing", "sendBloodPressureDetection OPEN error", t)
                }
            } catch (t: Throwable) {
                android.util.Log.e("LuckRing", "Error starting health data measurement switches", t)
            }

            healthDataTimeoutRunnable = Runnable {
                try {
                    // Stop detection to save battery
                    val sendData = try { BluetoothHelper.getInstance().getSendBlueData() } catch (_: Throwable) { null }
                    try { sendData?.sendHeartRateSwitch(CEBC.OPENSTATUS.CLOSE) } catch (_: Throwable) {}
                    try { sendData?.sendBloodOxygenDetection(CEBC.OPENSTATUS.CLOSE) } catch (_: Throwable) {}
                    try { sendData?.sendBloodPressureDetection(CEBC.OPENSTATUS.CLOSE) } catch (_: Throwable) {}
                } catch (t: Throwable) {
                    android.util.Log.w("LuckRing", "Error closing health data detection switches", t)
                }
                try {
                    unregisterHealthListeners()
                } catch (t: Throwable) {
                    android.util.Log.w("LuckRing", "Error unregistering health listeners", t)
                }
                val map = healthData.toMap()
                try {
                    getHealthDataResult?.success(map)
                } catch (t: Throwable) {
                    android.util.Log.e("LuckRing", "Error returning health data result", t)
                } finally {
                    getHealthDataResult = null
                }
            }
            handler.postDelayed(healthDataTimeoutRunnable!!, 25000)
        } catch (t: Throwable) {
            android.util.Log.e("LuckRing", "Fatal error in getHealthData", t)
            getHealthDataResult = null
            try {
                result.success(mapOf("errorMessage" to (t.localizedMessage ?: "Failed to get health data")))
            } catch (_: Exception) {}
        }
    }

    private fun registerHealthListeners() {
        val rcv = try { BluetoothHelper.getInstance().getRcvDataManager() } catch (e: Exception) { null }
        if (rcv == null) {
            android.util.Log.w("LuckRing", "getRcvDataManager() returned null, skipping registerHealthListeners")
            return
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_SPORT_HEART_FOR_SHOW,
                K6BleDataResult { list: ArrayList<K6_HeartStruct>? ->
                    try {
                        list?.forEach { hr ->
                            if (hr != null) {
                                val value = hr.heartNums ?: 0
                                healthData.addHeartRate(value, hr.time)
                            }
                        }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_SPORT_HEART_FOR_SHOW", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_SPORT_HEART_FOR_SHOW", e)
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_DAILY_HEART,
                K6BleDataResult { list: ArrayList<K6_HeartStruct>? ->
                    try {
                        list?.forEach { hr ->
                            if (hr != null) {
                                val value = hr.heartNums ?: 0
                                healthData.addHeartRate(value, hr.time)
                            }
                        }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_DAILY_HEART", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_DAILY_HEART", e)
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_SPORT_HEART,
                K6BleDataResult { list: ArrayList<K6_HeartStruct>? ->
                    try {
                        list?.forEach { hr ->
                            if (hr != null) {
                                val value = hr.heartNums ?: 0
                                healthData.addHeartRate(value, hr.time)
                            }
                        }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_SPORT_HEART", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_SPORT_HEART", e)
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_DATA_TYPE_REAL_O2,
                K6BleDataResult { list: ArrayList<K6_DATA_TYPE_REAL_O2>? ->
                    try {
                        list?.forEach { o2 ->
                            if (o2 != null) {
                                val timeLong = try { o2.time?.toLong() } catch (_: Throwable) { null }
                                healthData.addBloodOxygen(o2.value, timeLong)
                            }
                        }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_DATA_TYPE_REAL_O2", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_DATA_TYPE_REAL_O2", e)
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_DATA_TYPE_REAL_BP,
                K6BleDataResult { list: ArrayList<K6_DATA_TYPE_REAL_BP>? ->
                    try {
                        list?.forEach { bp ->
                            if (bp != null) {
                                val timeLong = try { bp.time?.toLong() } catch (_: Throwable) { null }
                                healthData.addBloodPressure(bp.bp_sbp, bp.bp_dbp, timeLong)
                            }
                        }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_DATA_TYPE_REAL_BP", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_DATA_TYPE_REAL_BP", e)
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_K6_SLEEP_DATA,
                K6BleDataResult { data: K6_sleepData? ->
                    try {
                        data?.let { healthData.addSleep(it) }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_K6_SLEEP_DATA", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_K6_SLEEP_DATA", e)
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_SPORT_DATA,
                K6BleDataResult { list: ArrayList<K6_Sport>? ->
                    try {
                        list?.forEach { s ->
                            if (s != null) {
                                val startSecs = try { s.starTime?.toLong() } catch (_: Throwable) { null }
                                val cals = try { Math.round(s.calories / 1000.0).toInt() } catch (_: Throwable) { 0 }
                                healthData.addSport(
                                    startSecs,
                                    s.walkSteps,
                                    s.distance,
                                    cals,
                                    s.duration
                                )
                            }
                        }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_SPORT_DATA", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_SPORT_DATA", e)
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_BATTERY,
                K6BleDataResult { info: K6_DATA_TYPE_BATTERY_INFO? ->
                    try {
                        info?.let { healthData.setBattery(it.battery) }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_BATTERY", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_BATTERY", e)
        }

        try {
            rcv.addBleDataResultListener(K6_Action.RCVD.RCVD_DEVINFO,
                K6BleDataResult { dev: K6_DevInfoStruct? ->
                    try {
                        dev?.let { healthData.setDeviceInfo(null, it.softwareVer, it.code_id?.toString()) }
                    } catch (t: Throwable) {
                        android.util.Log.w("LuckRing", "Error parsing RCVD_DEVINFO", t)
                    }
                    false
                })
        } catch (e: Exception) {
            android.util.Log.w("LuckRing", "Failed to register RCVD_DEVINFO", e)
        }
    }

    private fun unregisterHealthListeners() {
        // SDK may not support remove - listeners will stop being called when we no longer reference them
    }
}
