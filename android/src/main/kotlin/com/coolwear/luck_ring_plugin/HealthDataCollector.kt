package com.coolwear.luck_ring_plugin

import ce.com.cenewbluesdk.entity.K6_sleepData
import java.util.ArrayList
import java.util.Calendar
import java.util.HashMap

internal class HealthDataCollector {

    private val heartRateList = ArrayList<HashMap<String, Any?>>()
    private val bloodOxygenList = ArrayList<HashMap<String, Any?>>()
    private val bloodPressureList = ArrayList<HashMap<String, Any?>>()
    private val sleepList = ArrayList<HashMap<String, Any?>>()
    private val sportList = ArrayList<HashMap<String, Any?>>()
    private var batteryLevel: Int? = null
    private var deviceInfo: HashMap<String, String?>? = null

    @Synchronized
    fun clear() {
        heartRateList.clear()
        bloodOxygenList.clear()
        bloodPressureList.clear()
        sleepList.clear()
        sportList.clear()
        batteryLevel = null
        deviceInfo = null
    }

    @Synchronized
    fun addHeartRate(value: Int, time: Long?) {
        try {
            val map = HashMap<String, Any?>()
            map["value"] = value
            map["timestamp"] = time?.let { formatTimestamp(it) }
            heartRateList.add(map)
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun addBloodOxygen(value: Int, time: Long?) {
        try {
            val map = HashMap<String, Any?>()
            map["value"] = value
            map["timestamp"] = time?.let { formatTimestamp(it) }
            bloodOxygenList.add(map)
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun addBloodPressure(systolic: Int, diastolic: Int, time: Long?) {
        try {
            val map = HashMap<String, Any?>()
            map["systolic"] = systolic
            map["diastolic"] = diastolic
            map["timestamp"] = time?.let { formatTimestamp(it) }
            bloodPressureList.add(map)
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun addSleep(data: K6_sleepData?) {
        if (data == null) return
        try {
            val map = HashMap<String, Any?>()
            map["startTime"] = if (data.startTime > 0) formatTimestamp(data.startTime) else null
            map["stage"] = 0
            map["durationMinutes"] = data.sleepTime
            sleepList.add(map)
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun addSport(
        startSecs: Long?,
        steps: Int,
        distance: Int,
        calories: Int,
        durationSeconds: Int
    ) {
        try {
            val map = HashMap<String, Any?>()
            map["startTime"] = startSecs?.let { formatTimestamp(it) }
            map["steps"] = steps
            map["distance"] = distance
            map["calories"] = calories
            map["durationSeconds"] = durationSeconds
            sportList.add(map)
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun setBattery(level: Int) {
        batteryLevel = level
    }

    @Synchronized
    fun setDeviceInfo(mac: String?, version: String?, id: String?) {
        deviceInfo = HashMap<String, String?>().apply {
            put("macAddress", mac)
            put("version", version)
            put("deviceId", id)
        }
    }

    @Synchronized
    fun toMap(): Map<String, Any?> {
        val result = HashMap<String, Any?>()
        result["heartRate"] = ArrayList(heartRateList)
        result["bloodOxygen"] = ArrayList(bloodOxygenList)
        result["bloodPressure"] = ArrayList(bloodPressureList)
        result["sleep"] = ArrayList(sleepList)
        result["sport"] = ArrayList(sportList)
        batteryLevel?.let { result["batteryLevel"] = it }
        deviceInfo?.let { result["deviceInfo"] = it }
        return result
    }

    private fun formatTimestamp(secs: Long): String {
        return try {
            val cal = Calendar.getInstance()
            // If timestamp already looks like milliseconds (greater than year 2000 in ms)
            if (secs > 946684800000L) {
                cal.timeInMillis = secs
            } else {
                cal.timeInMillis = secs * 1000L
            }
            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.format(cal.time)
        } catch (_: Throwable) {
            ""
        }
    }
}
