package com.example

import kotlin.math.abs

/**
 * Pure calculation utilities for battery current normalization, moving-average smoothing,
 * OTG output estimation, capacity integration, and battery/temperature safety checks.
 */
object OtgCurrentCalculator {

    private const val AUTO_UA_THRESHOLD = 10_000
    private const val OTG_STANDARD_VOLTAGE = 5.0
    private const val MIN_ACTIVE_OTG_CURRENT_MA = 5.0

    data class NormalizedCurrent(
        val currentMa: Double,
        val unitLabel: String
    )

    enum class PortDiagnostic {
        READY,
        NO_LOAD,
        TRICKLE,
        NORMAL,
        HIGH_LOAD,
        INTERMITTENT_DROP
    }

    data class SafetyAlertState(
        val isLowBattery: Boolean,
        val isHighTemp: Boolean
    ) {
        val isAlarmActive: Boolean get() = isLowBattery || isHighTemp
    }

    class MovingAverageFilter(private val windowSize: Int = 4) {
        private val buffer = ArrayDeque<Double>(windowSize)

        fun addAndSmooth(value: Double): Double {
            if (buffer.size >= windowSize) {
                buffer.removeFirst()
            }
            buffer.addLast(value)
            return buffer.average()
        }

        fun clear() {
            buffer.clear()
        }
    }

    fun normalizeCurrentMa(
        rawCurrent: Int,
        forceUaToMa: Boolean,
        invertSign: Boolean
    ): NormalizedCurrent {
        if (rawCurrent == Int.MIN_VALUE) {
            return NormalizedCurrent(currentMa = 0.0, unitLabel = "N/A")
        }

        val isAutoUa = abs(rawCurrent) > AUTO_UA_THRESHOLD
        val usesUaScale = forceUaToMa || isAutoUa
        val scaledMa = if (usesUaScale) {
            rawCurrent / 1000.0
        } else {
            rawCurrent.toDouble()
        }

        val signedMa = if (invertSign) -scaledMa else scaledMa
        val unitLabel = when {
            forceUaToMa -> "uA manual -> mA"
            isAutoUa -> "uA auto -> mA"
            else -> "mA"
        }
        return NormalizedCurrent(currentMa = signedMa, unitLabel = unitLabel)
    }

    fun calculateOtgCurrentMa(
        currentNowMa: Double,
        baselineCurrentMa: Double
    ): Double {
        val diff = abs(currentNowMa) - abs(baselineCurrentMa)
        return if (diff < 0.0) 0.0 else diff
    }

    fun calculateOtgPowerWatts(otgCurrentMa: Double): Double {
        if (otgCurrentMa <= 0.0) return 0.0
        return (otgCurrentMa / 1000.0) * OTG_STANDARD_VOLTAGE
    }

    fun calculateDeliveredMahIncrement(otgCurrentMa: Double, elapsedMillis: Long): Double {
        if (otgCurrentMa <= 0.0 || elapsedMillis <= 0L) return 0.0
        return otgCurrentMa * (elapsedMillis / 3_600_000.0)
    }

    fun calculateDeliveredWhIncrement(otgPowerWatts: Double, elapsedMillis: Long): Double {
        if (otgPowerWatts <= 0.0 || elapsedMillis <= 0L) return 0.0
        return otgPowerWatts * (elapsedMillis / 3_600_000.0)
    }

    fun evaluateSafetyAlert(
        batteryLevelPercent: Int,
        minThresholdPercent: Int,
        temperatureCelsius: Double,
        maxTempThresholdCelsius: Double,
        otgCurrentMa: Double,
        isCalibrated: Boolean,
        isOtgDetected: Boolean
    ): SafetyAlertState {
        val isOtgOutputActive = otgCurrentMa >= MIN_ACTIVE_OTG_CURRENT_MA &&
            (isCalibrated || isOtgDetected)

        val lowBattery = batteryLevelPercent in 0..minThresholdPercent && isOtgOutputActive
        val highTemp = temperatureCelsius >= maxTempThresholdCelsius &&
            (isOtgOutputActive || temperatureCelsius >= maxTempThresholdCelsius + 2.0)

        return SafetyAlertState(
            isLowBattery = lowBattery,
            isHighTemp = highTemp
        )
    }

    fun shouldTriggerSafetyAlarm(
        batteryLevelPercent: Int,
        minThresholdPercent: Int,
        otgCurrentMa: Double,
        isCalibrated: Boolean,
        isOtgDetected: Boolean
    ): Boolean {
        return evaluateSafetyAlert(
            batteryLevelPercent = batteryLevelPercent,
            minThresholdPercent = minThresholdPercent,
            temperatureCelsius = 25.0,
            maxTempThresholdCelsius = 43.0,
            otgCurrentMa = otgCurrentMa,
            isCalibrated = isCalibrated,
            isOtgDetected = isOtgDetected
        ).isLowBattery
    }

    fun calculateBatteryBars(percent: Int): Int {
        return when {
            percent >= 85 -> 5
            percent >= 65 -> 4
            percent >= 45 -> 3
            percent >= 25 -> 2
            percent >= 10 -> 1
            else -> 0
        }
    }

    fun calculateLoadBars(otgCurrentMa: Double): Int {
        return when {
            otgCurrentMa >= 1500.0 -> 5
            otgCurrentMa >= 1000.0 -> 4
            otgCurrentMa >= 600.0 -> 3
            otgCurrentMa >= 250.0 -> 2
            otgCurrentMa >= 15.0 -> 1
            else -> 0
        }
    }

    fun diagnoseChargingPort(
        otgCurrentMa: Double,
        isOtgDetected: Boolean,
        isCalibrated: Boolean,
        hadSuddenDrop: Boolean = false
    ): PortDiagnostic {
        if (hadSuddenDrop && otgCurrentMa < 15.0) {
            return PortDiagnostic.INTERMITTENT_DROP
        }
        if (!isOtgDetected && !isCalibrated) return PortDiagnostic.READY
        return when {
            otgCurrentMa < 15.0 -> PortDiagnostic.NO_LOAD
            otgCurrentMa < 400.0 -> PortDiagnostic.TRICKLE
            otgCurrentMa <= 1500.0 -> PortDiagnostic.NORMAL
            else -> PortDiagnostic.HIGH_LOAD
        }
    }
}
