package com.winlator.cmod.shared.ui.controllertest

import android.view.InputDevice
import com.winlator.cmod.app.PluviaApp
import com.winlator.cmod.runtime.input.controls.ExternalController
import com.winlator.cmod.runtime.input.controls.JoyCon
import com.winlator.cmod.runtime.input.controls.SteamControllerBackend
import com.winlator.cmod.runtime.input.controls.joycon.RumbleManager
import com.winlator.cmod.runtime.input.controls.joycon.ShizukuManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ControllerTestSnapshot
    @JvmOverloads
    constructor(
        val buttons: Int,
        val dpadUp: Boolean,
        val dpadRight: Boolean,
        val dpadDown: Boolean,
        val dpadLeft: Boolean,
        val thumbLX: Float,
        val thumbLY: Float,
        val thumbRX: Float,
        val thumbRY: Float,
        val triggerL: Float,
        val triggerR: Float,
        val guide: Boolean,
        val deviceId: Int,
        val deviceName: String,
        val deviceDescriptor: String,
        val vendorId: Int = -1,
        val productId: Int = -1,
        val padArt: Int,
        val batteryPct: Int,
        val hasVibrator: Boolean,
        val vibratorCount: Int = 0,
        val quickAccess: Boolean = false,
        val steamButtons: Int = 0,
        val touchpadCount: Int = 0,
        val leftTouch: Boolean = false,
        val rightTouch: Boolean = false,
        val leftTouchX: Float = 0f,
        val leftTouchY: Float = 0f,
        val rightTouchX: Float = 0f,
        val rightTouchY: Float = 0f,
        val hasGyro: Boolean = false,
        val gyroMoving: Boolean = false,
        val isJoyCon: Boolean = false,
        val gyroSourceDeviceId: Int = Int.MIN_VALUE,
    )

object ControllerTestBus {
    private val _snapshot = MutableStateFlow<ControllerTestSnapshot?>(null)
    val snapshot: StateFlow<ControllerTestSnapshot?> = _snapshot

    private val _vibrationRedirectEnabled = MutableStateFlow(true)
    val vibrationRedirectEnabled: StateFlow<Boolean> = _vibrationRedirectEnabled

    private val _shizukuStatus = MutableStateFlow(ShizukuManager.Status.NOT_RUNNING)
    val shizukuStatus: StateFlow<ShizukuManager.Status> = _shizukuStatus

    @Volatile
    private var active: Boolean = false

    @Volatile
    private var dialogOpen: Boolean = false

    @Volatile
    private var targetDeviceId: Int = Int.MIN_VALUE

    @JvmField
    @Volatile
    var onIdentify: Runnable? = null

    @JvmField
    @Volatile
    var onRumble: ((Int) -> Unit)? = null

    @JvmStatic
    fun setTargetDevice(deviceId: Int) {
        targetDeviceId = deviceId
    }

    @JvmStatic
    fun isActive(): Boolean = active

    @JvmStatic
    fun currentDeviceId(): Int = _snapshot.value?.deviceId ?: Int.MIN_VALUE

    @JvmStatic
    fun setActive(value: Boolean) {
        active = value
    }

    @JvmStatic
    fun setDialogOpen(value: Boolean) {
        dialogOpen = value
        if (!value) {
            active = false
            targetDeviceId = Int.MIN_VALUE
            _snapshot.value = null
        }
    }

    @JvmStatic
    fun setVibrationRedirectEnabled(value: Boolean) {
        _vibrationRedirectEnabled.value = value
    }

    @JvmStatic
    fun refreshShizukuStatus() {
        _shizukuStatus.value = ShizukuManager.status(PluviaApp.instance)
    }

    @JvmStatic
    fun requestShizukuPermission() {
        when (ShizukuManager.status(PluviaApp.instance)) {
            ShizukuManager.Status.NOT_GRANTED -> ShizukuManager.requestPermission(ShizukuManager.REQUEST_CODE)
            ShizukuManager.Status.NOT_RUNNING -> ShizukuManager.openManager(PluviaApp.instance)
            ShizukuManager.Status.NOT_INSTALLED -> openShizukuDownload()
            ShizukuManager.Status.GRANTED -> Unit
        }
        refreshShizukuStatus()
    }

    private fun openShizukuDownload() {
        try {
            val intent =
                android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://shizuku.rikka.app/"),
                )
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            PluviaApp.instance.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun vibratorMotorCount(device: InputDevice?): Int {
        if (device == null) return 0
        // The hid-nintendo driver drives the Joy-Con rumble through the vibrator manager's default
        // vibrator, and its per-side vibrator ids can be empty on some kernels. A recognised
        // Joy-Con is therefore always one motor, regardless of the id list.
        if (JoyCon.isJoyCon(device)) return 1
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            val manager = device.vibratorManager
            if (manager != null) {
                val ids = manager.vibratorIds
                if (ids != null && ids.isNotEmpty()) {
                    return ids.size
                }
            }
        }
        return if (device.vibrator?.hasVibrator() == true) 1 else 0
    }

    /**
     * Pulses a single physical device's rumble motor for the vibration test.
     *
     * Joy-Con devices are driven through the Shizuku-launched helper process that writes the native
     * 0x10 rumble output report directly, because the hid-nintendo VibratorManager path is not
     * available on all devices. When Shizuku is unavailable the helper falls back to the vibrator
     * manager path. Other pads pulse each vibrator id, and a negative motorIndex pulses every motor.
     */
    @JvmStatic
    fun vibrateDevice(device: InputDevice?, motorIndex: Int) {
        if (device == null) return
        if (JoyCon.isJoyCon(device)) {
            rumbleJoyCon(device)
            return
        }
        val durationMs = 600L
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            val manager = device.vibratorManager
            if (manager != null) {
                val ids = manager.vibratorIds
                if (ids != null && ids.isNotEmpty()) {
                    val targets =
                        if (motorIndex < 0) ids.indices.toList()
                        else if (motorIndex < ids.size) listOf(motorIndex)
                        else return
                    val combined = android.os.CombinedVibration.startParallel()
                    var any = false
                    for (i in targets) {
                        val vibrator = manager.getVibrator(ids[i])
                        if (vibrator.hasVibrator()) {
                            combined.addVibrator(
                                ids[i],
                                android.os.VibrationEffect.createOneShot(durationMs, android.os.VibrationEffect.DEFAULT_AMPLITUDE),
                            )
                            any = true
                        }
                    }
                    if (any) manager.vibrate(combined.combine())
                    return
                }
            }
        }
        val vibrator = device.vibrator
        if (vibrator != null && vibrator.hasVibrator()) {
            vibrator.vibrate(
                android.os.VibrationEffect.createOneShot(durationMs, android.os.VibrationEffect.DEFAULT_AMPLITUDE),
            )
        }
    }

    /**
     * Drives a single Joy-Con's rumble. The Shizuku helper process is the only reliable path on
     * devices where the kernel does not expose the hid-nintendo actuator through VibratorManager.
     */
    private fun rumbleJoyCon(device: InputDevice) {
        val side = JoyCon.side(device)
        if (side == JoyCon.SIDE_NONE) return

        if (ShizukuManager.status(PluviaApp.instance) == ShizukuManager.Status.GRANTED) {
            Thread(
                {
                    try {
                        if (RumbleManager.ensureStarted(PluviaApp.instance)) {
                            val left = side == JoyCon.SIDE_LEFT
                            RumbleManager.rumble(left = left, right = !left, amp = 100, fine = 100, durationMs = 600L)
                        }
                    } catch (_: Throwable) {
                    }
                },
                "joycon-rumble",
            ).apply { isDaemon = true; start() }
            return
        }

        // Shizuku 未授权：请求授权，并回退到标准振动路径（在暴露 FF 的设备上仍可工作）。
        ShizukuManager.requestPermission(ShizukuManager.REQUEST_CODE)
        fallbackJoyConVibrator(device)
    }

    private fun fallbackJoyConVibrator(device: InputDevice) {
        val durationMs = 600L
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            val manager = device.vibratorManager
            if (manager != null) {
                // The hid-nintendo rumble is driven via the manager's default vibrator; its
                // per-side vibrator ids may be empty on some kernels, so do not gate the pulse on
                // them. Use a concrete amplitude because the FF-backed Joy-Con vibrator does not
                // respond to DEFAULT_AMPLITUDE, matching DroidDeck's oneShot().
                val vibrator = manager.defaultVibrator
                val amplitude =
                    if (vibrator.hasAmplitudeControl()) 255 else android.os.VibrationEffect.DEFAULT_AMPLITUDE
                manager.vibrate(
                    android.os.CombinedVibration.createParallel(
                        android.os.VibrationEffect.createOneShot(durationMs, amplitude),
                    ),
                )
                return
            }
        }
        val vibrator = device.vibrator
        if (vibrator != null && vibrator.hasVibrator()) {
            vibrator.vibrate(
                android.os.VibrationEffect.createOneShot(durationMs, android.os.VibrationEffect.DEFAULT_AMPLITUDE),
            )
        }
    }

    @JvmStatic
    fun disconnect(deviceId: Int) {
        if (_snapshot.value?.deviceId == deviceId) _snapshot.value = null
    }

    @JvmStatic
    fun publishSteamGyro(pad: ExternalController, x: Float, y: Float, z: Float) {
        val current = _snapshot.value ?: return
        if (!dialogOpen || current.deviceId != pad.deviceId) return
        val moving = kotlin.math.abs(x) > 0.2f || kotlin.math.abs(y) > 0.2f || kotlin.math.abs(z) > 0.2f
        if (current.gyroMoving != moving) _snapshot.value = current.copy(gyroMoving = moving)
    }

    private fun batteryPercent(device: InputDevice?): Int {
        if (device == null || android.os.Build.VERSION.SDK_INT < 29) return -1
        val state = device.batteryState ?: return -1
        if (!state.isPresent) return -1
        val capacity = state.capacity
        if (capacity.isNaN() || capacity < 0f) return -1
        return (capacity * 100f).toInt().coerceIn(0, 100)
    }

    @JvmStatic
    fun publish(
        controller: ExternalController,
        device: InputDevice?,
        guideDown: Boolean,
        hasVibrator: Boolean? = null,
        vibratorCount: Int = -1,
        isJoyCon: Boolean? = null,
        gyroSourceDeviceId: Int = Int.MIN_VALUE,
    ) {
        if (!dialogOpen) return
        if (targetDeviceId != Int.MIN_VALUE && controller.deviceId != targetDeviceId) return
        val state = controller.state
        val motorCount = if (vibratorCount >= 0) vibratorCount else vibratorMotorCount(device)
        _snapshot.value =
            ControllerTestSnapshot(
                buttons = state.buttons.toInt() and 0xFFFF,
                dpadUp = state.dpad[0],
                dpadRight = state.dpad[1],
                dpadDown = state.dpad[2],
                dpadLeft = state.dpad[3],
                thumbLX = state.thumbLX,
                thumbLY = state.thumbLY,
                thumbRX = state.thumbRX,
                thumbRY = state.thumbRY,
                triggerL = state.triggerL,
                triggerR = state.triggerR,
                guide = guideDown,
                deviceId = controller.deviceId,
                deviceName = device?.name ?: controller.name ?: "",
                deviceDescriptor = device?.descriptor ?: controller.id ?: "",
                vendorId = device?.vendorId ?: -1,
                productId = device?.productId ?: -1,
                padArt = classifyPadArt(device).ordinal,
                batteryPct = batteryPercent(device),
                hasVibrator = hasVibrator ?: (motorCount > 0),
                vibratorCount = motorCount,
                isJoyCon = isJoyCon ?: JoyCon.isJoyCon(device),
                gyroSourceDeviceId = gyroSourceDeviceId,
            )
    }

    @JvmStatic
    fun publishSteamPad(
        pad: ExternalController,
        guideDown: Boolean,
        quickAccessDown: Boolean,
    ) {
        if (!dialogOpen) return
        if (targetDeviceId != Int.MIN_VALUE && pad.deviceId != targetDeviceId) return
        val state = pad.state
        _snapshot.value =
            ControllerTestSnapshot(
                buttons = state.buttons.toInt() and 0xFFFF,
                dpadUp = state.dpad[0],
                dpadRight = state.dpad[1],
                dpadDown = state.dpad[2],
                dpadLeft = state.dpad[3],
                thumbLX = state.thumbLX,
                thumbLY = state.thumbLY,
                thumbRX = state.thumbRX,
                thumbRY = state.thumbRY,
                triggerL = state.triggerL,
                triggerR = state.triggerR,
                guide = guideDown,
                deviceId = pad.deviceId,
                deviceName = pad.name ?: "Steam Controller",
                deviceDescriptor = pad.id ?: "",
                vendorId = SteamControllerBackend.VALVE_VENDOR_ID,
                productId = pad.steamProductId,
                padArt = PadArt.STEAM.ordinal,
                batteryPct = -1,
                hasVibrator = pad.steamHasRumble,
                vibratorCount = if (pad.steamHasRumble) 2 else 0,
                quickAccess = quickAccessDown,
                steamButtons = pad.steamButtons,
                touchpadCount = pad.steamTouchpadCount,
                leftTouch = pad.steamLeftTouch,
                rightTouch = pad.steamRightTouch,
                leftTouchX = pad.steamLeftX,
                leftTouchY = pad.steamLeftY,
                rightTouchX = pad.steamRightX,
                rightTouchY = pad.steamRightY,
                hasGyro = pad.steamHasGyro,
                gyroMoving = _snapshot.value?.takeIf { it.deviceId == pad.deviceId }?.gyroMoving ?: false,
            )
    }
}