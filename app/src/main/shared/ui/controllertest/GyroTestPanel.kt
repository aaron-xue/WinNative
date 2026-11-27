package com.winlator.cmod.shared.ui.controllertest

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.InputDevice
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.shared.theme.WinNativeAccent
import com.winlator.cmod.shared.theme.WinNativeOutline
import com.winlator.cmod.shared.theme.WinNativeTextPrimary
import com.winlator.cmod.shared.theme.WinNativeTextSecondary
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

private const val GYRO_RANGE = 573f
private const val ACCEL_RANGE = 20f
private const val RAD_TO_DEG = 57.2957795f

private data class GyroState(
    val hasGyro: Boolean = false,
    val gyro: FloatArray = FloatArray(3),
    val hasAccel: Boolean = false,
    val accel: FloatArray = FloatArray(3),
    val rollDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val yawDeg: Float = 0f,
)

private fun resolveGamepadSensorManager(deviceId: Int): SensorManager? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val ids = try { InputDevice.getDeviceIds() } catch (e: Exception) { return null }
    var fallbackDevice: InputDevice? = null
    for (id in ids) {
        val dev = try { InputDevice.getDevice(id) } catch (e: Exception) { null } ?: continue
        val isGamepad = (dev.sources and (InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_GAMEPAD)) != 0
        if (!isGamepad) continue
        if (deviceId != Int.MIN_VALUE && id == deviceId) {
            return try { dev.sensorManager } catch (e: Exception) { null }
        }
        if (fallbackDevice == null) fallbackDevice = dev
    }
    return try { fallbackDevice?.sensorManager } catch (e: Exception) { null }
}

private fun pickSensor(
    deviceManager: SensorManager?,
    fallbackManager: SensorManager,
    type: Int,
): Pair<Sensor?, SensorManager> {
    val deviceSensor = deviceManager?.getDefaultSensor(type)
    return if (deviceSensor != null) {
        deviceSensor to deviceManager!!
    } else {
        fallbackManager.getDefaultSensor(type) to fallbackManager
    }
}

@Composable
fun GyroTestPanel(
    snapshot: ControllerTestSnapshot?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state = remember { mutableStateOf(GyroState()) }
    val deviceId = snapshot?.deviceId ?: Int.MIN_VALUE
    val padArt = remember(snapshot?.padArt) {
        PadArt.entries.getOrElse(snapshot?.padArt ?: -1) { PadArt.GENERIC }
    }

    DisposableEffect(context, deviceId) {
        val fallbackManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val deviceManager = resolveGamepadSensorManager(deviceId)

        val (gyroSensor, gyroManager) = pickSensor(deviceManager, fallbackManager, Sensor.TYPE_GYROSCOPE)
        val (accelSensor, accelManager) = pickSensor(deviceManager, fallbackManager, Sensor.TYPE_ACCELEROMETER)

        state.value = state.value.copy(
            hasGyro = gyroSensor != null,
            hasAccel = accelSensor != null,
        )

        var rollRad = 0f
        var pitchRad = 0f
        var yawRad = 0f
        var lastGyroTs = 0L

        fun publishAttitude() {
            state.value =
                state.value.copy(
                    rollDeg = rollRad * RAD_TO_DEG,
                    pitchDeg = pitchRad * RAD_TO_DEG,
                    yawDeg = yawRad * RAD_TO_DEG,
                )
        }

        val listener =
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    when (event.sensor.type) {
                        Sensor.TYPE_GYROSCOPE -> {
                            val g = event.values
                            state.value = state.value.copy(gyro = g.copyOf())
                            val ts = event.timestamp
                            if (lastGyroTs != 0L) {
                                val dt = ((ts - lastGyroTs) / 1e9f).coerceIn(0f, 0.1f)
                                rollRad += g[0] * dt
                                pitchRad += g[1] * dt
                                yawRad += g[2] * dt
                            }
                            lastGyroTs = ts
                            publishAttitude()
                        }

                        Sensor.TYPE_ACCELEROMETER -> {
                            val a = event.values
                            state.value = state.value.copy(accel = a.copyOf())
                            val ax = a[0]
                            val ay = a[1]
                            val az = a[2]
                            val norm = sqrt(ay * ay + az * az)
                            if (norm > 0.01f) {
                                val rollAcc = atan2(ay, az)
                                val pitchAcc = atan2(-ax, norm)
                                rollRad = rollRad * 0.95f + rollAcc * 0.05f
                                pitchRad = pitchRad * 0.95f + pitchAcc * 0.05f
                            }
                            publishAttitude()
                        }
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }

        gyroSensor?.let { gyroManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        accelSensor?.let { accelManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }

        onDispose {
            gyroManager.unregisterListener(listener)
            accelManager.unregisterListener(listener)
        }
    }

    val current = state.value
    if (!current.hasGyro && !current.hasAccel) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.controller_test_gyro_sensor_missing),
                fontSize = 12.sp,
                color = WinNativeTextSecondary,
            )
        }
        return
    }

    Row(
        modifier.verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            Modifier
                .weight(1f)
                .testMenuCard()
                .padding(12.dp),
        ) {
            Text(
                stringResource(R.string.controller_test_gyro_attitude),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = WinNativeTextPrimary,
            )
            Spacer(Modifier.height(10.dp))
            AttitudePreview(
                padArt = padArt,
                rollDeg = current.rollDeg,
                pitchDeg = current.pitchDeg,
                modifier = Modifier.fillMaxWidth().height(150.dp),
            )
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth()) {
                AttitudeValueRow(stringResource(R.string.controller_test_gyro_heading), current.yawDeg)
                AttitudeValueRow(stringResource(R.string.controller_test_gyro_pitch), current.pitchDeg)
                AttitudeValueRow(stringResource(R.string.controller_test_gyro_roll), current.rollDeg)
            }
        }

        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .testMenuCard()
                    .padding(12.dp),
            ) {
                Text(
                    stringResource(R.string.controller_test_gyro_gyroscope),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = WinNativeTextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                AxisReadout("X", current.gyro[0] * RAD_TO_DEG, GYRO_RANGE, "°/s", current.hasGyro)
                AxisReadout("Y", current.gyro[1] * RAD_TO_DEG, GYRO_RANGE, "°/s", current.hasGyro)
                AxisReadout("Z", current.gyro[2] * RAD_TO_DEG, GYRO_RANGE, "°/s", current.hasGyro)
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .testMenuCard()
                    .padding(12.dp),
            ) {
                Text(
                    stringResource(R.string.controller_test_gyro_accelerometer),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = WinNativeTextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                AxisReadout("X", current.accel[0], ACCEL_RANGE, "m/s²", current.hasAccel)
                AxisReadout("Y", current.accel[1], ACCEL_RANGE, "m/s²", current.hasAccel)
                AxisReadout("Z", current.accel[2], ACCEL_RANGE, "m/s²", current.hasAccel)
            }
        }
    }
}

@Composable
private fun RowScope.AttitudeValueRow(
    label: String,
    value: Float,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.weight(1f),
    ) {
        Text(label, fontSize = 10.sp, color = WinNativeTextSecondary)
        Spacer(Modifier.height(2.dp))
        Text(
            String.format(Locale.US, "%+.1f°", value),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = WinNativeTextPrimary,
        )
    }
}

@Composable
private fun AxisReadout(
    label: String,
    value: Float,
    range: Float,
    unit: String,
    enabled: Boolean,
) {
    val track = WinNativeOutline.copy(alpha = 0.35f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Text(
            label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = WinNativeTextPrimary,
            modifier = Modifier.width(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Canvas(Modifier.weight(1f).height(10.dp)) {
            val center = size.width / 2f
            val h = size.height
            drawRoundRect(
                color = track,
                topLeft = Offset.Zero,
                size = Size(size.width, h),
                cornerRadius = CornerRadius(h / 2f, h / 2f),
            )
            drawLine(
                color = WinNativeTextSecondary.copy(alpha = 0.7f),
                start = Offset(center, 0f),
                end = Offset(center, h),
                strokeWidth = 1.dp.toPx(),
            )
            if (enabled) {
                val frac = (value / range).coerceIn(-1f, 1f)
                val barWidth = (size.width / 2f) * frac
                val magnitude = abs(barWidth)
                if (magnitude > 0.5f) {
                    val left = if (barWidth > 0f) center else center - magnitude
                    drawRoundRect(
                        color = WinNativeAccent,
                        topLeft = Offset(left, h * 0.18f),
                        size = Size(magnitude, h * 0.64f),
                        cornerRadius = CornerRadius(h * 0.32f, h * 0.32f),
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            if (enabled) String.format(Locale.US, "%+.2f %s", value, unit) else "—",
            fontSize = 11.sp,
            color = if (enabled) WinNativeTextPrimary else WinNativeTextSecondary,
            textAlign = TextAlign.End,
            modifier = Modifier.width(92.dp),
        )
    }
}

@Composable
private fun AttitudePreview(
    padArt: PadArt,
    rollDeg: Float,
    pitchDeg: Float,
    modifier: Modifier = Modifier,
) {
    val ref = PAD_REFS[padArt] ?: PAD_REFS[PadArt.GENERIC]!!
    Box(modifier, contentAlignment = Alignment.Center) {
        Image(
            painter = painterResource(ref.drawableRes),
            contentDescription = null,
            modifier =
                Modifier
                    .height(140.dp)
                    .aspectRatio(ref.vbW / ref.vbH)
                    .graphicsLayer {
                        rotationZ = rollDeg
                        rotationX = -pitchDeg
                        cameraDistance = 12f * density
                    },
            contentScale = ContentScale.Fit,
        )
    }
}