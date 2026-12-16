package com.example

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private lateinit var batteryManager: BatteryManager
    private lateinit var usbManager: UsbManager
    private lateinit var prefs: SharedPreferences
    private val mainHandler = Handler(Looper.getMainLooper())
    private val movingAverageFilter = OtgCurrentCalculator.MovingAverageFilter(windowSize = 4)

    // Views
    private lateinit var mainContainer: LinearLayout
    private lateinit var cardSafetyWarning: LinearLayout
    private lateinit var tvWarningMessage: TextView
    private lateinit var lcdLoadBars: SegmentedLcdBatteryView
    private lateinit var lcdBatteryBars: SegmentedLcdBatteryView
    private lateinit var tvLcdModeBadge: TextView
    private lateinit var tvLcdSenderPercent: TextView
    private lateinit var tvLcdVoltage: TextView
    private lateinit var tvLcdAmps: TextView
    private lateinit var tvLcdSubRow: TextView
    private lateinit var tvLcdSessionStats: TextView
    private lateinit var otgWaveformView: OtgWaveformView
    private lateinit var viewUsbTongue: View
    private lateinit var tvPortDiagnostic: TextView
    private lateinit var layoutOtgStatus: LinearLayout
    private lateinit var ivOtgIcon: ImageView
    private lateinit var tvOtgStatus: TextView
    private lateinit var tvOtgDeviceDetail: TextView
    private lateinit var tvOtgCurrent: TextView
    private lateinit var tvOtgPower: TextView

    private lateinit var tvTotalCurrent: TextView
    private lateinit var tvRawCurrentInfo: TextView
    private lateinit var tvBaselineCurrent: TextView
    private lateinit var tvVoltage: TextView
    private lateinit var tvTemperature: TextView
    private lateinit var tvBatteryLevel: TextView

    private lateinit var btnCalibrate: Button
    private lateinit var tvCalibrationStatus: TextView
    private lateinit var btnHold: Button
    private lateinit var btnReset: Button
    private lateinit var switchInvertSign: Switch
    private lateinit var switchForceUa: Switch
    private lateinit var switchSmoothing: Switch
    private lateinit var switchKeepScreenOn: Switch
    private lateinit var tvMinBatteryThreshold: TextView
    private lateinit var seekBarMinBattery: SeekBar
    private lateinit var tvMaxTempThreshold: TextView
    private lateinit var seekBarMaxTemp: SeekBar

    // Sensor & Calibration State
    private var rawCurrentValue: Int = 0
    private var sensorSourceLabel: String = "CURRENT_NOW"
    private var instantCurrentMa: Double = 0.0
    private var currentNowMa: Double = 0.0
    private var baselineCurrentMa: Double = 0.0
    private var isCalibrated: Boolean = false
    private var isCalibrating: Boolean = false
    private val calibrationSamples = mutableListOf<Double>()

    private var voltageVolts: Double = 0.0
    private var temperatureCelsius: Double = 0.0
    private var batteryLevelPercent: Int = 100

    // Preferences & Controls
    private var minBatteryThreshold: Int = DEFAULT_MIN_BATTERY_THRESHOLD
    private var maxTempThreshold: Int = DEFAULT_MAX_TEMP_THRESHOLD
    private var invertSign: Boolean = false
    private var forceUaToMa: Boolean = false
    private var useSmoothing: Boolean = true
    private var keepScreenOn: Boolean = true
    private var isHoldActive: Boolean = false

    // Session & Diagnostic State
    private var isOtgDetected: Boolean = false
    private var otgDeviceCount: Int = 0
    private var peakOtgCurrentMa: Double = 0.0
    private var deliveredMah: Double = 0.0
    private var deliveredWh: Double = 0.0
    private var previousOtgCurrentMa: Double = 0.0
    private var dropWarningUntilElapsedMs: Long = 0L
    private var lastIntegrationElapsedMs: Long = 0L

    private var receiversRegistered: Boolean = false
    private var toneGenerator: ToneGenerator? = null
    private var lastAlarmBeepElapsedMs: Long = 0L

    private val batteryChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                parseBatteryIntent(intent)
                updateUi()
            }
        }
    }

    private val usbEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action
            if (action == UsbManager.ACTION_USB_DEVICE_ATTACHED ||
                action == UsbManager.ACTION_USB_DEVICE_DETACHED
            ) {
                refreshUsbStatus()
                updateUi()
            }
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isHoldActive) {
                readCurrentNow()
                refreshUsbStatus()
                processCalibrationTick()
                updateSessionMetrics()
            }
            updateUi()
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        batteryManager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        loadPersistedPreferences()
        bindViews()
        restoreSessionState(savedInstanceState)
        applyWindowInsetsAndResponsiveWidth()
        applyKeepScreenOnFlag()
        setupListeners()
        updateUi()
    }

    override fun onStart() {
        super.onStart()
        registerSystemReceivers()
        lastIntegrationElapsedMs = SystemClock.elapsedRealtime()
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.post(pollRunnable)
    }

    override fun onStop() {
        super.onStop()
        mainHandler.removeCallbacks(pollRunnable)
        unregisterSystemReceivers()
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseToneGenerator()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putDouble(STATE_PEAK_MA, peakOtgCurrentMa)
        outState.putDouble(STATE_DELIVERED_MAH, deliveredMah)
        outState.putDouble(STATE_DELIVERED_WH, deliveredWh)
        outState.putBoolean(STATE_HOLD_ACTIVE, isHoldActive)
        outState.putDoubleArray(STATE_WAVEFORM, otgWaveformView.getSamples().toDoubleArray())
    }

    private fun loadPersistedPreferences() {
        baselineCurrentMa = java.lang.Double.longBitsToDouble(
            prefs.getLong(KEY_BASELINE_BITS, java.lang.Double.doubleToRawLongBits(0.0))
        )
        isCalibrated = prefs.getBoolean(KEY_IS_CALIBRATED, false)
        invertSign = prefs.getBoolean(KEY_INVERT_SIGN, false)
        forceUaToMa = prefs.getBoolean(KEY_FORCE_UA, false)
        useSmoothing = prefs.getBoolean(KEY_SMOOTHING, true)
        keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true)
        minBatteryThreshold = prefs.getInt(KEY_MIN_BATTERY, DEFAULT_MIN_BATTERY_THRESHOLD)
            .coerceIn(MIN_ALLOWED_THRESHOLD, MAX_BATTERY_THRESHOLD)
        maxTempThreshold = prefs.getInt(KEY_MAX_TEMP, DEFAULT_MAX_TEMP_THRESHOLD)
            .coerceIn(MIN_TEMP_THRESHOLD, MAX_TEMP_THRESHOLD)
    }

    private fun savePreferences() {
        prefs.edit()
            .putLong(KEY_BASELINE_BITS, java.lang.Double.doubleToRawLongBits(baselineCurrentMa))
            .putBoolean(KEY_IS_CALIBRATED, isCalibrated)
            .putBoolean(KEY_INVERT_SIGN, invertSign)
            .putBoolean(KEY_FORCE_UA, forceUaToMa)
            .putBoolean(KEY_SMOOTHING, useSmoothing)
            .putBoolean(KEY_KEEP_SCREEN_ON, keepScreenOn)
            .putInt(KEY_MIN_BATTERY, minBatteryThreshold)
            .putInt(KEY_MAX_TEMP, maxTempThreshold)
            .apply()
    }

    private fun restoreSessionState(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        peakOtgCurrentMa = savedInstanceState.getDouble(STATE_PEAK_MA, 0.0)
        deliveredMah = savedInstanceState.getDouble(STATE_DELIVERED_MAH, 0.0)
        deliveredWh = savedInstanceState.getDouble(STATE_DELIVERED_WH, 0.0)
        isHoldActive = savedInstanceState.getBoolean(STATE_HOLD_ACTIVE, false)
        val savedSamples = savedInstanceState.getDoubleArray(STATE_WAVEFORM)
        if (savedSamples != null) {
            otgWaveformView.setSamples(savedSamples.toList())
        }
        updateHoldButtonUi()
    }

    private fun bindViews() {
        mainContainer = findViewById(R.id.mainContainer)
        cardSafetyWarning = findViewById(R.id.cardSafetyWarning)
        tvWarningMessage = findViewById(R.id.tvWarningMessage)
        lcdLoadBars = findViewById(R.id.lcdLoadBars)
        lcdBatteryBars = findViewById(R.id.lcdBatteryBars)
        tvLcdModeBadge = findViewById(R.id.tvLcdModeBadge)
        tvLcdSenderPercent = findViewById(R.id.tvLcdSenderPercent)
        tvLcdVoltage = findViewById(R.id.tvLcdVoltage)
        tvLcdAmps = findViewById(R.id.tvLcdAmps)
        tvLcdSubRow = findViewById(R.id.tvLcdSubRow)
        tvLcdSessionStats = findViewById(R.id.tvLcdSessionStats)
        otgWaveformView = findViewById(R.id.otgWaveformView)
        viewUsbTongue = findViewById(R.id.viewUsbTongue)
        tvPortDiagnostic = findViewById(R.id.tvPortDiagnostic)
        layoutOtgStatus = findViewById(R.id.layoutOtgStatus)
        ivOtgIcon = findViewById(R.id.ivOtgIcon)
        tvOtgStatus = findViewById(R.id.tvOtgStatus)
        tvOtgDeviceDetail = findViewById(R.id.tvOtgDeviceDetail)
        tvOtgCurrent = findViewById(R.id.tvOtgCurrent)
        tvOtgPower = findViewById(R.id.tvOtgPower)

        tvTotalCurrent = findViewById(R.id.tvTotalCurrent)
        tvRawCurrentInfo = findViewById(R.id.tvRawCurrentInfo)
        tvBaselineCurrent = findViewById(R.id.tvBaselineCurrent)
        tvVoltage = findViewById(R.id.tvVoltage)
        tvTemperature = findViewById(R.id.tvTemperature)
        tvBatteryLevel = findViewById(R.id.tvBatteryLevel)

        btnCalibrate = findViewById(R.id.btnCalibrate)
        tvCalibrationStatus = findViewById(R.id.tvCalibrationStatus)
        btnHold = findViewById(R.id.btnHold)
        btnReset = findViewById(R.id.btnReset)
        switchInvertSign = findViewById(R.id.switchInvertSign)
        switchForceUa = findViewById(R.id.switchForceUa)
        switchSmoothing = findViewById(R.id.switchSmoothing)
        switchKeepScreenOn = findViewById(R.id.switchKeepScreenOn)
        tvMinBatteryThreshold = findViewById(R.id.tvMinBatteryThreshold)
        seekBarMinBattery = findViewById(R.id.seekBarMinBattery)
        tvMaxTempThreshold = findViewById(R.id.tvMaxTempThreshold)
        seekBarMaxTemp = findViewById(R.id.seekBarMaxTemp)

        switchInvertSign.isChecked = invertSign
        switchForceUa.isChecked = forceUaToMa
        switchSmoothing.isChecked = useSmoothing
        switchKeepScreenOn.isChecked = keepScreenOn

        seekBarMinBattery.progress = minBatteryThreshold
        tvMinBatteryThreshold.text = getString(R.string.format_percent, minBatteryThreshold)

        seekBarMaxTemp.progress = maxTempThreshold - MIN_TEMP_THRESHOLD
        tvMaxTempThreshold.text = getString(R.string.format_temp_threshold, maxTempThreshold)
        updateHoldButtonUi()
    }

    private fun applyWindowInsetsAndResponsiveWidth() {
        val scrollView = findViewById<ScrollView>(R.id.rootScrollView)
        val initialLeft = mainContainer.paddingLeft
        val initialTop = mainContainer.paddingTop
        val initialRight = mainContainer.paddingRight
        val initialBottom = mainContainer.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            mainContainer.setPadding(
                initialLeft + systemBars.left,
                initialTop + systemBars.top,
                initialRight + systemBars.right,
                initialBottom + systemBars.bottom
            )
            insets
        }

        // Constrain max readable width on tablets / landscape screens
        scrollView.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val availableWidth = view.width
            val maxWidthPx = (MAX_CONTENT_WIDTH_DP * resources.displayMetrics.density).roundToInt()
            val targetWidth = if (availableWidth > maxWidthPx) maxWidthPx else LinearLayout.LayoutParams.MATCH_PARENT
            val params = mainContainer.layoutParams
            if (params.width != targetWidth) {
                params.width = targetWidth
                mainContainer.layoutParams = params
            }
        }
    }

    private fun applyKeepScreenOnFlag() {
        if (keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun setupListeners() {
        btnCalibrate.setOnClickListener {
            startBaselineCalibration()
        }

        btnHold.setOnClickListener {
            isHoldActive = !isHoldActive
            if (!isHoldActive) {
                lastIntegrationElapsedMs = SystemClock.elapsedRealtime()
            }
            updateHoldButtonUi()
            updateUi()
        }

        btnReset.setOnClickListener {
            resetMonitoringState()
        }

        switchInvertSign.setOnCheckedChangeListener { _, isChecked ->
            invertSign = isChecked
            movingAverageFilter.clear()
            recomputeNormalizedCurrent()
            savePreferences()
            updateUi()
        }

        switchForceUa.setOnCheckedChangeListener { _, isChecked ->
            forceUaToMa = isChecked
            movingAverageFilter.clear()
            recomputeNormalizedCurrent()
            savePreferences()
            updateUi()
        }

        switchSmoothing.setOnCheckedChangeListener { _, isChecked ->
            useSmoothing = isChecked
            movingAverageFilter.clear()
            recomputeNormalizedCurrent()
            savePreferences()
            updateUi()
        }

        switchKeepScreenOn.setOnCheckedChangeListener { _, isChecked ->
            keepScreenOn = isChecked
            applyKeepScreenOnFlag()
            savePreferences()
        }

        seekBarMinBattery.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceAtLeast(MIN_ALLOWED_THRESHOLD)
                if (fromUser && progress < MIN_ALLOWED_THRESHOLD) {
                    seekBar?.progress = clamped
                }
                minBatteryThreshold = clamped
                tvMinBatteryThreshold.text = getString(R.string.format_percent, minBatteryThreshold)
                updateUi()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                savePreferences()
            }
        })

        seekBarMaxTemp.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                maxTempThreshold = (MIN_TEMP_THRESHOLD + progress)
                    .coerceIn(MIN_TEMP_THRESHOLD, MAX_TEMP_THRESHOLD)
                tvMaxTempThreshold.text = getString(R.string.format_temp_threshold, maxTempThreshold)
                updateUi()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                savePreferences()
            }
        })
    }

    private fun updateHoldButtonUi() {
        if (isHoldActive) {
            btnHold.text = getString(R.string.btn_hold_active)
            btnHold.setBackgroundResource(R.drawable.bg_button_primary)
            btnHold.setTextColor(ContextCompat.getColor(this, R.color.black))
        } else {
            btnHold.text = getString(R.string.btn_hold)
            btnHold.setBackgroundResource(R.drawable.bg_button_secondary)
            btnHold.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun registerSystemReceivers() {
        if (receiversRegistered) return

        val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val stickyBatteryIntent = registerReceiverCompat(batteryChangedReceiver, batteryFilter)
        if (stickyBatteryIntent != null) {
            parseBatteryIntent(stickyBatteryIntent)
        }

        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        registerReceiverCompat(usbEventReceiver, usbFilter)
        receiversRegistered = true
    }

    private fun unregisterSystemReceivers() {
        if (!receiversRegistered) return
        try {
            unregisterReceiver(batteryChangedReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was already unregistered
        }
        try {
            unregisterReceiver(usbEventReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was already unregistered
        }
        receiversRegistered = false
    }

    private fun registerReceiverCompat(
        receiver: BroadcastReceiver,
        filter: IntentFilter
    ): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
    }

    private fun parseBatteryIntent(intent: Intent) {
        val voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        if (voltageMv > 0) {
            voltageVolts = voltageMv / 1000.0
        }

        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (tempTenths != Int.MIN_VALUE) {
            temperatureCelsius = tempTenths / 10.0
        }

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level >= 0 && scale > 0) {
            batteryLevelPercent = ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
        }
    }

    private fun readCurrentNow() {
        val currentNowRaw = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (currentNowRaw != Int.MIN_VALUE) {
            rawCurrentValue = currentNowRaw
            sensorSourceLabel = "CURRENT_NOW"
        } else {
            val avgRaw = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
            rawCurrentValue = avgRaw
            sensorSourceLabel = if (avgRaw != Int.MIN_VALUE) "CURRENT_AVG" else "N/A"
        }
        recomputeNormalizedCurrent()
    }

    private fun recomputeNormalizedCurrent() {
        val normalized = OtgCurrentCalculator.normalizeCurrentMa(
            rawCurrent = rawCurrentValue,
            forceUaToMa = forceUaToMa,
            invertSign = invertSign
        )
        instantCurrentMa = normalized.currentMa
        currentNowMa = if (useSmoothing) {
            movingAverageFilter.addAndSmooth(instantCurrentMa)
        } else {
            instantCurrentMa
        }
    }

    private fun updateSessionMetrics() {
        val now = SystemClock.elapsedRealtime()
        val elapsedMs = (now - lastIntegrationElapsedMs).coerceIn(0L, 5000L)
        lastIntegrationElapsedMs = now

        val otgCurrentMa = OtgCurrentCalculator.calculateOtgCurrentMa(
            currentNowMa = currentNowMa,
            baselineCurrentMa = baselineCurrentMa
        )
        val otgPowerWatts = OtgCurrentCalculator.calculateOtgPowerWatts(otgCurrentMa)

        if (otgCurrentMa > peakOtgCurrentMa) {
            peakOtgCurrentMa = otgCurrentMa
        }

        deliveredMah += OtgCurrentCalculator.calculateDeliveredMahIncrement(otgCurrentMa, elapsedMs)
        deliveredWh += OtgCurrentCalculator.calculateDeliveredWhIncrement(otgPowerWatts, elapsedMs)

        // Detect abrupt connection drop (helpful when wiggling a loose charging port)
        if (previousOtgCurrentMa >= 100.0 && otgCurrentMa < 15.0) {
            dropWarningUntilElapsedMs = now + DROP_WARNING_DURATION_MS
        }
        previousOtgCurrentMa = otgCurrentMa

        otgWaveformView.addSample(otgCurrentMa)
    }

    private fun refreshUsbStatus() {
        val devices = try {
            usbManager.deviceList
        } catch (_: Exception) {
            emptyMap()
        }
        otgDeviceCount = devices.size
        isOtgDetected = otgDeviceCount > 0
    }

    private fun startBaselineCalibration() {
        if (isCalibrating) return
        if (isHoldActive) {
            isHoldActive = false
            updateHoldButtonUi()
        }
        isCalibrating = true
        calibrationSamples.clear()
        btnCalibrate.isEnabled = false
        btnCalibrate.alpha = 0.65f

        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.post(pollRunnable)
    }

    private fun processCalibrationTick() {
        if (!isCalibrating) return

        // Use instant unsmoothed magnitude during 3s calibration for accurate baseline
        calibrationSamples.add(abs(instantCurrentMa))
        val collected = calibrationSamples.size
        if (collected >= CALIBRATION_SAMPLE_COUNT) {
            baselineCurrentMa = calibrationSamples.average()
            isCalibrated = true
            isCalibrating = false
            btnCalibrate.isEnabled = true
            btnCalibrate.alpha = 1.0f
            savePreferences()
        }
    }

    private fun resetMonitoringState() {
        isCalibrating = false
        isCalibrated = false
        isHoldActive = false
        calibrationSamples.clear()
        movingAverageFilter.clear()
        baselineCurrentMa = 0.0
        peakOtgCurrentMa = 0.0
        deliveredMah = 0.0
        deliveredWh = 0.0
        previousOtgCurrentMa = 0.0
        dropWarningUntilElapsedMs = 0L
        lastAlarmBeepElapsedMs = 0L
        otgWaveformView.clearSamples()

        btnCalibrate.isEnabled = true
        btnCalibrate.alpha = 1.0f
        updateHoldButtonUi()

        invertSign = false
        forceUaToMa = false
        useSmoothing = true
        keepScreenOn = true
        switchInvertSign.isChecked = false
        switchForceUa.isChecked = false
        switchSmoothing.isChecked = true
        switchKeepScreenOn.isChecked = true
        applyKeepScreenOnFlag()

        minBatteryThreshold = DEFAULT_MIN_BATTERY_THRESHOLD
        seekBarMinBattery.progress = DEFAULT_MIN_BATTERY_THRESHOLD
        tvMinBatteryThreshold.text = getString(R.string.format_percent, DEFAULT_MIN_BATTERY_THRESHOLD)

        maxTempThreshold = DEFAULT_MAX_TEMP_THRESHOLD
        seekBarMaxTemp.progress = DEFAULT_MAX_TEMP_THRESHOLD - MIN_TEMP_THRESHOLD
        tvMaxTempThreshold.text = getString(R.string.format_temp_threshold, DEFAULT_MAX_TEMP_THRESHOLD)

        recomputeNormalizedCurrent()
        savePreferences()
        updateUi()
    }

    private fun updateUi() {
        val otgCurrentMa = OtgCurrentCalculator.calculateOtgCurrentMa(
            currentNowMa = currentNowMa,
            baselineCurrentMa = baselineCurrentMa
        )
        val otgPowerWatts = OtgCurrentCalculator.calculateOtgPowerWatts(otgCurrentMa)

        val otgCurrentRounded = otgCurrentMa.roundToInt()
        val otgAmps = otgCurrentMa / 1000.0
        val isOutputActive = otgCurrentMa >= 15.0 || isOtgDetected

        // Sunshine-style backlit blue LCD readout
        lcdLoadBars.activeBars = OtgCurrentCalculator.calculateLoadBars(otgCurrentMa)
        lcdBatteryBars.activeBars = OtgCurrentCalculator.calculateBatteryBars(batteryLevelPercent)
        tvLcdSenderPercent.text = getString(R.string.format_percent, batteryLevelPercent)
        tvLcdModeBadge.text = when {
            isHoldActive -> getString(R.string.lcd_status_hold)
            isOutputActive -> getString(R.string.lcd_status_active)
            else -> getString(R.string.lcd_status_standby)
        }

        val otgRailVoltage = if (isOutputActive) 5.0 else 0.0
        tvLcdVoltage.text = String.format(Locale.US, "%.1fV", otgRailVoltage)
        tvLcdVoltage.setTextColor(
            ContextCompat.getColor(
                this,
                if (isOutputActive) R.color.lcd_digit_bright else R.color.lcd_digit_dim
            )
        )
        tvLcdAmps.text = String.format(Locale.US, "%.2fA", otgAmps)
        tvLcdAmps.setTextColor(
            ContextCompat.getColor(
                this,
                if (otgCurrentMa >= 15.0) R.color.lcd_digit_bright else R.color.lcd_digit_dim
            )
        )

        tvOtgCurrent.text = String.format(Locale.US, "%d mA", otgCurrentRounded)
        tvOtgPower.text = String.format(Locale.US, "%.2f W", otgPowerWatts)
        tvLcdSubRow.text = String.format(
            Locale.US,
            "V-BAT: %.2fV  |  SUHU: %.1f°C  |  DAYA: %.2fW",
            voltageVolts,
            temperatureCelsius,
            otgPowerWatts
        )
        tvLcdSessionStats.text = String.format(
            Locale.US,
            "PEAK: %d mA  |  TERKIRIM: %.1f mAh (%.2f Wh)",
            peakOtgCurrentMa.roundToInt(),
            deliveredMah,
            deliveredWh
        )

        viewUsbTongue.setBackgroundResource(
            if (isOutputActive) R.drawable.bg_usb_tongue_active else R.drawable.bg_usb_tongue_idle
        )

        val hadSuddenDrop = SystemClock.elapsedRealtime() < dropWarningUntilElapsedMs
        when (
            OtgCurrentCalculator.diagnoseChargingPort(
                otgCurrentMa = otgCurrentMa,
                isOtgDetected = isOtgDetected,
                isCalibrated = isCalibrated,
                hadSuddenDrop = hadSuddenDrop
            )
        ) {
            OtgCurrentCalculator.PortDiagnostic.READY -> {
                tvPortDiagnostic.text = getString(R.string.diag_ready)
                tvPortDiagnostic.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
            OtgCurrentCalculator.PortDiagnostic.NO_LOAD -> {
                tvPortDiagnostic.text = getString(R.string.diag_no_load)
                tvPortDiagnostic.setTextColor(ContextCompat.getColor(this, R.color.warning_amber))
            }
            OtgCurrentCalculator.PortDiagnostic.TRICKLE -> {
                tvPortDiagnostic.text = getString(R.string.diag_trickle, otgCurrentRounded)
                tvPortDiagnostic.setTextColor(ContextCompat.getColor(this, R.color.lcd_digit_cyan))
            }
            OtgCurrentCalculator.PortDiagnostic.NORMAL -> {
                tvPortDiagnostic.text = getString(R.string.diag_normal, otgCurrentRounded)
                tvPortDiagnostic.setTextColor(ContextCompat.getColor(this, R.color.neon_green))
            }
            OtgCurrentCalculator.PortDiagnostic.HIGH_LOAD -> {
                tvPortDiagnostic.text = getString(R.string.diag_high, otgCurrentRounded)
                tvPortDiagnostic.setTextColor(ContextCompat.getColor(this, R.color.warning_amber))
            }
            OtgCurrentCalculator.PortDiagnostic.INTERMITTENT_DROP -> {
                tvPortDiagnostic.text = getString(R.string.diag_drop)
                tvPortDiagnostic.setTextColor(ContextCompat.getColor(this, R.color.faceplate_red))
            }
        }

        if (isOtgDetected) {
            layoutOtgStatus.setBackgroundResource(R.drawable.bg_status_otg_connected)
            tvOtgStatus.text = getString(R.string.otg_status_detected)
            tvOtgStatus.setTextColor(ContextCompat.getColor(this, R.color.neon_green))
            ivOtgIcon.setColorFilter(ContextCompat.getColor(this, R.color.neon_green))
            tvOtgDeviceDetail.text = getString(R.string.otg_devices_count_format, otgDeviceCount)
        } else {
            layoutOtgStatus.setBackgroundResource(R.drawable.bg_status_otg_disconnected)
            tvOtgStatus.text = getString(R.string.otg_status_none)
            tvOtgStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            ivOtgIcon.setColorFilter(ContextCompat.getColor(this, R.color.text_secondary))
            tvOtgDeviceDetail.text = getString(R.string.otg_devices_none_hint)
        }

        // Detail card
        val normalizedInfo = OtgCurrentCalculator.normalizeCurrentMa(
            rawCurrent = rawCurrentValue,
            forceUaToMa = forceUaToMa,
            invertSign = invertSign
        )
        val totalCurrentRounded = currentNowMa.roundToInt()
        tvTotalCurrent.text = String.format(Locale.US, "%+d mA", totalCurrentRounded)
        tvRawCurrentInfo.text = if (rawCurrentValue == Int.MIN_VALUE) {
            getString(R.string.raw_sensor_unavailable)
        } else {
            getString(R.string.raw_sensor_format, rawCurrentValue, normalizedInfo.unitLabel, sensorSourceLabel)
        }

        val baselineRounded = baselineCurrentMa.roundToInt()
        tvBaselineCurrent.text = if (isCalibrated) {
            getString(R.string.baseline_calibrated_format, baselineRounded)
        } else {
            getString(R.string.baseline_uncalibrated_format, baselineRounded)
        }

        tvVoltage.text = String.format(Locale.US, "%.2f V", voltageVolts)
        tvTemperature.text = String.format(Locale.US, "%.1f °C", temperatureCelsius)
        tvBatteryLevel.text = getString(R.string.format_percent, batteryLevelPercent)

        // Calibration controls text
        when {
            isCalibrating -> {
                val step = calibrationSamples.size.coerceAtLeast(1)
                btnCalibrate.text = getString(R.string.btn_calibrating_format, step)
                tvCalibrationStatus.text = getString(R.string.calibration_hint_progress, step)
                tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.warning_amber))
            }
            isCalibrated -> {
                btnCalibrate.text = getString(R.string.btn_calibrate_baseline)
                tvCalibrationStatus.text = getString(R.string.calibration_hint_done, baselineRounded)
                tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.neon_green))
            }
            else -> {
                btnCalibrate.text = getString(R.string.btn_calibrate_baseline)
                tvCalibrationStatus.text = getString(R.string.calibration_hint_idle)
                tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
        }

        // Low-battery & high-temperature safety warning + ToneGenerator alarm
        val alertState = OtgCurrentCalculator.evaluateSafetyAlert(
            batteryLevelPercent = batteryLevelPercent,
            minThresholdPercent = minBatteryThreshold,
            temperatureCelsius = temperatureCelsius,
            maxTempThresholdCelsius = maxTempThreshold.toDouble(),
            otgCurrentMa = otgCurrentMa,
            isCalibrated = isCalibrated,
            isOtgDetected = isOtgDetected
        )

        if (alertState.isAlarmActive) {
            cardSafetyWarning.visibility = View.VISIBLE
            tvWarningMessage.text = when {
                alertState.isLowBattery && alertState.isHighTemp -> getString(
                    R.string.warning_both_message_format,
                    batteryLevelPercent,
                    temperatureCelsius
                )
                alertState.isHighTemp -> getString(
                    R.string.warning_temp_message_format,
                    temperatureCelsius,
                    maxTempThreshold
                )
                else -> getString(
                    R.string.warning_message_format,
                    batteryLevelPercent,
                    minBatteryThreshold,
                    otgCurrentRounded
                )
            }
            playSafetyAlarmToneIfReady()
        } else {
            cardSafetyWarning.visibility = View.GONE
        }
    }

    private fun playSafetyAlarmToneIfReady() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAlarmBeepElapsedMs < ALARM_BEEP_INTERVAL_MS) return
        lastAlarmBeepElapsedMs = now

        try {
            if (toneGenerator == null) {
                toneGenerator = ToneGenerator(AudioManager.STREAM_ALARM, ALARM_VOLUME)
            }
            toneGenerator?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, ALARM_BEEP_DURATION_MS)
        } catch (_: RuntimeException) {
            // Audio device unavailable on current hardware/emulator
        }
    }

    private fun releaseToneGenerator() {
        try {
            toneGenerator?.stopTone()
            toneGenerator?.release()
        } catch (_: RuntimeException) {
            // Ignore cleanup failure
        } finally {
            toneGenerator = null
        }
    }

    companion object {
        private const val PREFS_NAME = "otg_monitor_prefs"
        private const val KEY_BASELINE_BITS = "baseline_bits"
        private const val KEY_IS_CALIBRATED = "is_calibrated"
        private const val KEY_INVERT_SIGN = "invert_sign"
        private const val KEY_FORCE_UA = "force_ua"
        private const val KEY_SMOOTHING = "use_smoothing"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_MIN_BATTERY = "min_battery"
        private const val KEY_MAX_TEMP = "max_temp"

        private const val STATE_PEAK_MA = "state_peak_ma"
        private const val STATE_DELIVERED_MAH = "state_delivered_mah"
        private const val STATE_DELIVERED_WH = "state_delivered_wh"
        private const val STATE_HOLD_ACTIVE = "state_hold_active"
        private const val STATE_WAVEFORM = "state_waveform"

        private const val POLL_INTERVAL_MS = 1000L
        private const val CALIBRATION_SAMPLE_COUNT = 3
        private const val DEFAULT_MIN_BATTERY_THRESHOLD = 20
        private const val MIN_ALLOWED_THRESHOLD = 1
        private const val MAX_BATTERY_THRESHOLD = 80
        private const val DEFAULT_MAX_TEMP_THRESHOLD = 43
        private const val MIN_TEMP_THRESHOLD = 35
        private const val MAX_TEMP_THRESHOLD = 55
        private const val MAX_CONTENT_WIDTH_DP = 640
        private const val DROP_WARNING_DURATION_MS = 6000L
        private const val ALARM_BEEP_INTERVAL_MS = 2000L
        private const val ALARM_BEEP_DURATION_MS = 350
        private const val ALARM_VOLUME = 90
    }
}
