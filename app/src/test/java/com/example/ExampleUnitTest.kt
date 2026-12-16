package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun normalizeCurrentMa_autoConvertsMicroampsAboveThreshold() {
        val result = OtgCurrentCalculator.normalizeCurrentMa(
            rawCurrent = -1_450_000,
            forceUaToMa = false,
            invertSign = false
        )
        assertEquals(-1450.0, result.currentMa, 0.01)
    }

    @Test
    fun normalizeCurrentMa_respectsManualForceUaAndInvertSign() {
        val result = OtgCurrentCalculator.normalizeCurrentMa(
            rawCurrent = -5000,
            forceUaToMa = true,
            invertSign = true
        )
        assertEquals(5.0, result.currentMa, 0.01)
    }

    @Test
    fun calculateOtgCurrentMa_clampsNegativeToZero() {
        assertEquals(0.0, OtgCurrentCalculator.calculateOtgCurrentMa(200.0, 350.0), 0.01)
        assertEquals(850.0, OtgCurrentCalculator.calculateOtgCurrentMa(-1150.0, 300.0), 0.01)
    }

    @Test
    fun calculateOtgPowerWatts_usesFiveVoltOutput() {
        assertEquals(5.0, OtgCurrentCalculator.calculateOtgPowerWatts(1000.0), 0.001)
        assertEquals(0.0, OtgCurrentCalculator.calculateOtgPowerWatts(0.0), 0.001)
    }

    @Test
    fun shouldTriggerSafetyAlarm_triggersOnlyWhenLowBatteryAndOtgActive() {
        assertTrue(
            OtgCurrentCalculator.shouldTriggerSafetyAlarm(
                batteryLevelPercent = 20,
                minThresholdPercent = 20,
                otgCurrentMa = 450.0,
                isCalibrated = true,
                isOtgDetected = false
            )
        )
        assertFalse(
            OtgCurrentCalculator.shouldTriggerSafetyAlarm(
                batteryLevelPercent = 21,
                minThresholdPercent = 20,
                otgCurrentMa = 450.0,
                isCalibrated = true,
                isOtgDetected = true
            )
        )
        assertFalse(
            OtgCurrentCalculator.shouldTriggerSafetyAlarm(
                batteryLevelPercent = 15,
                minThresholdPercent = 20,
                otgCurrentMa = 0.0,
                isCalibrated = true,
                isOtgDetected = true
            )
        )
    }

    @Test
    fun segmentedBars_mapRangesCorrectly() {
        assertEquals(5, OtgCurrentCalculator.calculateBatteryBars(92))
        assertEquals(1, OtgCurrentCalculator.calculateBatteryBars(15))
        assertEquals(0, OtgCurrentCalculator.calculateLoadBars(5.0))
        assertEquals(3, OtgCurrentCalculator.calculateLoadBars(750.0))
        assertEquals(5, OtgCurrentCalculator.calculateLoadBars(1800.0))
    }

    @Test
    fun diagnoseChargingPort_identifiesPortStates() {
        assertEquals(
            OtgCurrentCalculator.PortDiagnostic.READY,
            OtgCurrentCalculator.diagnoseChargingPort(0.0, isOtgDetected = false, isCalibrated = false)
        )
        assertEquals(
            OtgCurrentCalculator.PortDiagnostic.NO_LOAD,
            OtgCurrentCalculator.diagnoseChargingPort(5.0, isOtgDetected = true, isCalibrated = true)
        )
        assertEquals(
            OtgCurrentCalculator.PortDiagnostic.NORMAL,
            OtgCurrentCalculator.diagnoseChargingPort(850.0, isOtgDetected = true, isCalibrated = true)
        )
        assertEquals(
            OtgCurrentCalculator.PortDiagnostic.HIGH_LOAD,
            OtgCurrentCalculator.diagnoseChargingPort(1750.0, isOtgDetected = true, isCalibrated = true)
        )
        assertEquals(
            OtgCurrentCalculator.PortDiagnostic.INTERMITTENT_DROP,
            OtgCurrentCalculator.diagnoseChargingPort(
                otgCurrentMa = 0.0,
                isOtgDetected = true,
                isCalibrated = true,
                hadSuddenDrop = true
            )
        )
    }

    @Test
    fun movingAverageFilter_smoothsReadingsAndResetsCleanly() {
        val filter = OtgCurrentCalculator.MovingAverageFilter(windowSize = 4)
        assertEquals(100.0, filter.addAndSmooth(100.0), 0.01)
        assertEquals(150.0, filter.addAndSmooth(200.0), 0.01)
        assertEquals(200.0, filter.addAndSmooth(300.0), 0.01)
        assertEquals(250.0, filter.addAndSmooth(400.0), 0.01)
        // 5th sample drops 100.0 -> avg(200, 300, 400, 500) = 350.0
        assertEquals(350.0, filter.addAndSmooth(500.0), 0.01)
        filter.clear()
        assertEquals(50.0, filter.addAndSmooth(50.0), 0.01)
    }

    @Test
    fun capacityIntegration_computesMahAndWhForOneHour() {
        val mah = OtgCurrentCalculator.calculateDeliveredMahIncrement(1000.0, 3_600_000L)
        val wh = OtgCurrentCalculator.calculateDeliveredWhIncrement(5.0, 3_600_000L)
        assertEquals(1000.0, mah, 0.001)
        assertEquals(5.0, wh, 0.001)
    }

    @Test
    fun evaluateSafetyAlert_detectsOverheatAndLowBattery() {
        val tempAlert = OtgCurrentCalculator.evaluateSafetyAlert(
            batteryLevelPercent = 75,
            minThresholdPercent = 20,
            temperatureCelsius = 44.0,
            maxTempThresholdCelsius = 43.0,
            otgCurrentMa = 600.0,
            isCalibrated = true,
            isOtgDetected = true
        )
        assertFalse(tempAlert.isLowBattery)
        assertTrue(tempAlert.isHighTemp)
        assertTrue(tempAlert.isAlarmActive)
    }
}
