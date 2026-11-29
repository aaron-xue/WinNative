package com.winlator.cmod.runtime.input.controls.joycon

import java.util.UUID

/**
 * JoyCon HD rumble packet encoding.
 *
 * The 0x10 output report carries two independent 4-byte HD actuator frames (one per Joy-Con side)
 * encoded with a non-linear amplitude lookup table. This mirrors the encoding used by the
 * hid-nintendo kernel driver and by the geek-mode reference implementation.
 */
object JoyconProtocol {

    // 原应用 _ff00ServiceGuid / _ff01NotifyGuid / _ff02WriteGuid 对应的完整 128 位 UUID。
    val SERVICE = UUID.fromString("0000ff00-0000-1000-8000-00805f9b34fb")
    val CHAR_NOTIFY = UUID.fromString("0000ff01-0000-1000-8000-00805f9b34fb")
    val CHAR_WRITE = UUID.fromString("0000ff02-0000-1000-8000-00805f9b34fb")
    val CLIENT_CHARACTERISTIC_CONFIG = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // 输入报告 ID。
    const val REPORT_FULL = 0x30
    const val REPORT_BUTTONS_ONLY = 0x3F

    // 摇杆原始值中心点与满量程（12 位）。
    const val STICK_CENTER = 0x800
    const val STICK_RANGE = 0x800

    // 子命令（通过 0x01 输出报告下发）。
    const val SUBCMD_SET_REPORT_MODE = 0x03
    const val SUBCMD_ENABLE_IMU = 0x40
    const val SUBCMD_ENABLE_VIBRATION = 0x48

    // HD 振动幅度非线性曲线（原应用 RUMBLE_AMP_VAL，101 项）。
    private val RUMBLE_AMP_VAL = intArrayOf(
        0, 10, 12, 14, 17, 20, 24, 28, 33, 40, 47, 56, 67, 80, 95, 112, 117, 123,
        128, 134, 140, 146, 152, 159, 166, 173, 181, 189, 198, 206, 215, 225, 230,
        235, 240, 245, 251, 256, 262, 268, 273, 279, 286, 292, 298, 305, 311, 318,
        325, 332, 340, 347, 355, 362, 370, 378, 387, 395, 404, 413, 422, 431, 440,
        450, 460, 470, 480, 491, 501, 512, 524, 535, 547, 559, 571, 584, 596, 609,
        623, 636, 650, 665, 679, 694, 709, 725, 741, 757, 773, 790, 808, 825, 843,
        862, 881, 900, 920, 940, 960, 981, 1003,
    )

    private var packetCounter = 0

    /** 构造 0x01 子命令输出报告：[0x01, 8 字节空振子, subcmd, data...]。 */
    fun subcommand(cmd: Int, vararg data: Int): ByteArray {
        val out = ByteArray(11 + data.size)
        out[0] = 0x01
        out[9] = cmd.toByte()
        for (i in data.indices) out[10 + i] = data[i].toByte()
        return out
    }

    fun enableFullReport(): ByteArray = subcommand(SUBCMD_SET_REPORT_MODE, REPORT_FULL)

    fun enableImu(): ByteArray = subcommand(SUBCMD_ENABLE_IMU, 0x01)

    fun enableVibration(): ByteArray = subcommand(SUBCMD_ENABLE_VIBRATION, 0x01)

    /** 构造 0x10 纯振动输出报告，对应原应用 ShellRumbleService.packet10 / rumblePacket。 */
    fun rumblePacket(left: Boolean, amp: Int, freq: Int): ByteArray {
        val rumble = rumbleBytes(amp, freq)
        val zero = rumbleBytes(0, 0)
        val out = ByteArray(10)
        out[0] = 0x10
        out[1] = (packetCounter++ and 0x0F).toByte()
        if (left) {
            rumble.copyInto(out, 2)
            zero.copyInto(out, 6)
        } else {
            zero.copyInto(out, 2)
            rumble.copyInto(out, 6)
        }
        return out
    }

    /** 编码 4 字节 HD 振子帧，对应原应用 ShellRumbleService.rumbleBytes。 */
    fun rumbleBytes(a: Int, b: Int): ByteArray {
        val max = maxOf(a, b)
        val out = ByteArray(4)
        out[0] = 0
        out[2] = 64
        if (max <= 0) {
            out[1] = 1
            out[3] = 64
            return out
        }
        val idx = findRumbleAmp(minOf(max, 100) * 1003 / 100)
        out[1] = (2 * idx + 1).toByte()
        out[3] = (64 + idx / 2).toByte()
        return out
    }

    private fun findRumbleAmp(v: Int): Int {
        if (v <= RUMBLE_AMP_VAL[0]) return 0
        var i = 1
        while (i < RUMBLE_AMP_VAL.size - 1) {
            if (v > RUMBLE_AMP_VAL[i - 1] && v <= RUMBLE_AMP_VAL[i]) break
            i++
        }
        return i
    }
}