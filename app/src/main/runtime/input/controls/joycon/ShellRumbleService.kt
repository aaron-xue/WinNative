package com.winlator.cmod.runtime.input.controls.joycon

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.lang.reflect.Method
import java.util.Locale

/**
 * HD 振动独立进程。
 *
 * 通过 Shizuku 以 app_process 启动，运行在 shell/root 环境：
 *  - 从 stdin 读取 AMP/QUIT/STOP/STATUS 等指令；
 *  - 优先直写 /dev/hidrawN 发送 0x10 振动包（不占用系统 HID Host，避免手柄掉线）；
 *  - hidraw 不可用时回退系统 HID Host 反射 sendData。
 */
object ShellRumbleService {

    private const val PROFILE_HID_HOST = 4
    private const val STATE_PATH = "/data/local/tmp/.joylink_rumble_state"
    private const val LEASE_MS = 900L
    private const val TICK_MS = 20L
    private const val DEVICE_REFRESH_MS = 2000L
    private const val HIDRAW_OPEN_RETRY_MS = 3000L
    private const val MIN_SEND_GAP_MS = 50L
    private const val RESEND_INTERVAL_MS = 100L
    private const val IDLE_RESEND_MS = 200L

    @Volatile private var adapter: BluetoothAdapter? = null
    @Volatile private var proxy: BluetoothProfile? = null
    @Volatile private var deviceLeft: BluetoothDevice? = null
    @Volatile private var deviceRight: BluetoothDevice? = null

    @Volatile private var running = true
    @Volatile private var silent = false
    @Volatile private var autoSilenced = false

    @Volatile private var ampLeft = 0
    @Volatile private var ampRight = 0
    @Volatile private var fineLeft = 0
    @Volatile private var fineRight = 0

    // 游戏振动状态文件（与游戏侧共享）
    @Volatile private var gameLeft = 0
    @Volatile private var gameRight = 0
    @Volatile private var gameLeftFine = 0
    @Volatile private var gameRightFine = 0
    @Volatile private var stateModified = 0L
    @Volatile private var stateSeenAt = 0L

    @Volatile private var lastCmdAt = SystemClock.elapsedRealtime()

    private val hidrawStreams = arrayOfNulls<FileOutputStream>(2)
    private val hidrawNodes = arrayOfNulls<String>(2)
    private val hidrawNextTryAt = LongArray(2)
    private var hidrawScanAssign = false

    private var sendDataMethod: Method? = null
    private var lastErrorLogAt = 0L
    private var lastDeviceRefreshAt = 0L

    // ------------------------------------------------------------------ 入口

    @JvmStatic
    fun main(args: Array<String>) {
        System.setErr(System.out)
        try {
            Looper.prepareMainLooper()
            val at = Class.forName("android.app.ActivityThread")
            val systemMain = at.getMethod("systemMain").invoke(null)
            ensureBluetoothServiceManager()
            ensureHidrawPermission()

            var ctx = at.getMethod("getSystemContext").invoke(systemMain) as Context
            try {
                ctx = ctx.createPackageContext("com.android.shell", 1)
            } catch (_: Throwable) {
            }

            val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            if (bm == null) {
                out("ERR no_bluetooth_manager")
                return
            }
            val a = bm.adapter
            adapter = a
            if (a == null || !a.isEnabled) {
                out("ERR no_adapter")
                return
            }

            Thread({ readStdin() }, "rumble-stdin").apply { isDaemon = true; start() }
            Thread({ sendLoop() }, "rumble-send").apply { isDaemon = true; start() }

            a.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, bp: BluetoothProfile) {
                    if (profile != PROFILE_HID_HOST) return
                    proxy = bp
                    out("READY pid=${Process.myPid()} state=${if (File(STATE_PATH).exists()) "on" else "off"}")
                    refreshDevices(true)
                }

                override fun onServiceDisconnected(profile: Int) {
                    if (profile != PROFILE_HID_HOST) return
                    proxy = null
                    deviceLeft = null
                    deviceRight = null
                }
            }, PROFILE_HID_HOST)

            Looper.loop()
        } catch (t: Throwable) {
            out("ERR ${t.javaClass.simpleName}:${t.message}")
        }
    }

    // ------------------------------------------------------------------ 输出

    private fun out(s: String) {
        System.out.println(s)
        System.out.flush()
    }

    private fun logError(s: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastErrorLogAt < 2000) return
        lastErrorLogAt = now
        out(s)
    }

    // ------------------------------------------------------------------ 环境准备

    private fun ensureBluetoothServiceManager() {
        try {
            val cls = Class.forName("android.bluetooth.BluetoothFrameworkInitializer")
            val get = cls.getMethod("getBluetoothServiceManager")
            if (get.invoke(null) != null) return
            try {
                cls.getMethod("initializeMainlineModules").invoke(null)
            } catch (_: Throwable) {
            }
            if (get.invoke(null) != null) return
            val cls2 = Class.forName("android.os.BluetoothServiceManager")
            cls.getMethod("setBluetoothServiceManager", cls2)
                .invoke(null, cls2.getDeclaredConstructor().newInstance())
        } catch (_: Throwable) {
        }
    }

    private fun ensureHidrawPermission() {
        if (Process.myUid() != 0) {
            val su = runSuQuiet("chmod 666 /dev/hidraw* 2>&1; ls -l /dev/hidraw* 2>&1 | head -6")
            if (su == null) {
                out("[hidraw] 非 root 且无可用 su，/dev/hidraw 不可写")
            } else {
                out("[hidraw] su 提权结果：$su")
            }
            return
        }
        var n = 0
        for (i in 0 until 16) {
            val f = File("/dev/hidraw$i")
            if (f.exists() && f.setReadable(true, false) && f.setWritable(true, false)) n++
        }
        out("[hidraw] uid=0 → 已 chmod 666，成功 $n 个节点")
    }

    private fun runSuQuiet(cmd: String): String? = try {
        val p = ProcessBuilder("/system/bin/sh", "-c", cmd)
            .redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text
    } catch (_: Throwable) {
        null
    }

    // ------------------------------------------------------------------ stdin

    private fun readStdin() {
        try {
            val reader = BufferedReader(InputStreamReader(System.`in`))
            while (running) {
                val line = reader.readLine() ?: break
                val cmd = line.trim()
                if (cmd.isEmpty()) continue
                lastCmdAt = SystemClock.elapsedRealtime()
                when {
                    cmd == "QUIT" -> {
                        shutdown()
                        return
                    }
                    cmd == "PING" -> out("PONG")
                    cmd == "STOP" -> {
                        ampLeft = 0; ampRight = 0; fineLeft = 0; fineRight = 0
                        sendSide(true, 0, 0)
                        sendSide(false, 0, 0)
                    }
                    cmd == "STATUS" -> out(
                        "STATUS ${statusLine()} ampL=$ampLeft ampR=$ampRight silent=${if (silent) 1 else 0}",
                    )
                    cmd.startsWith("SILENT ") -> {
                        silent = cmd.substring(7).trim() != "0"
                        out("SILENT=${if (silent) 1 else 0}")
                    }
                    cmd.startsWith("HIDRAW_SCAN ") -> {
                        hidrawScanAssign = cmd.substring(12).trim() != "0"
                        closeHidraw(0)
                        closeHidraw(1)
                        out("HIDRAW_SCAN=${if (hidrawScanAssign) 1 else 0}")
                    }
                    cmd.startsWith("AMP ") -> handleAmp(cmd)
                }
            }
        } catch (t: Throwable) {
            out("ERR stdin ${t.javaClass.simpleName}")
            shutdown()
        }
    }

    private fun handleAmp(cmd: String) {
        val parts = cmd.split("\\s+".toRegex())
        if (parts.size < 3) return
        val amp = parsePercent(parts[2])
        val fine = if (parts.size >= 4) parsePercent(parts[3]) else amp
        when (parts[1]) {
            "L" -> {
                val wasSilent = ampLeft == 0 && fineLeft == 0
                ampLeft = amp; fineLeft = fine
                sendImmediatelyIfNeeded(true, wasSilent, amp, fine)
            }
            "R" -> {
                val wasSilent = ampRight == 0 && fineRight == 0
                ampRight = amp; fineRight = fine
                sendImmediatelyIfNeeded(false, wasSilent, amp, fine)
            }
            "BOTH" -> {
                val wasSilentL = ampLeft == 0 && fineLeft == 0
                val wasSilentR = ampRight == 0 && fineRight == 0
                ampLeft = amp; ampRight = amp; fineLeft = fine; fineRight = fine
                sendImmediatelyIfNeeded(true, wasSilentL, amp, fine)
                sendImmediatelyIfNeeded(false, wasSilentR, amp, fine)
            }
        }
    }

    private fun sendImmediatelyIfNeeded(left: Boolean, wasSilent: Boolean, amp: Int, fine: Int) {
        if (amp == 0 && fine == 0) {
            sendSide(left, 0, 0)
        } else if (wasSilent) {
            sendSide(left, amp, fine)
        }
    }

    private fun parsePercent(s: String): Int {
        val v = s.toIntOrNull() ?: 0
        return when {
            v < 0 -> 0
            v > 100 -> 100
            else -> v
        }
    }

    // ------------------------------------------------------------------ 发送循环

    private fun sendLoop() {
        var lastLeftAmp = -1
        var lastLeftFine = -1
        var lastRightAmp = -1
        var lastRightFine = -1
        var lastLeftSendAt = 0L
        var lastRightSendAt = 0L
        var lastLeftChangedAt = 0L
        var lastRightChangedAt = 0L

        while (running) {
            val now = SystemClock.elapsedRealtime()

            if (now - lastCmdAt > LEASE_MS) {
                ampLeft = 0; ampRight = 0; fineLeft = 0; fineRight = 0
            }
            if (now - lastDeviceRefreshAt >= DEVICE_REFRESH_MS) {
                lastDeviceRefreshAt = now
                refreshDevices(false)
            }
            pollStateFile()

            val lAmp = maxOf(ampLeft, gameLeft)
            val lFine = maxOf(fineLeft, gameLeftFine)
            val rAmp = maxOf(ampRight, gameRight)
            val rFine = maxOf(fineRight, gameRightFine)

            if (lAmp != lastLeftAmp || lFine != lastLeftFine) {
                lastLeftAmp = lAmp; lastLeftFine = lFine; lastLeftChangedAt = now
            }
            if (rAmp != lastRightAmp || rFine != lastRightFine) {
                lastRightAmp = rAmp; lastRightFine = rFine; lastRightChangedAt = now
            }

            if (shouldSend(lAmp, lFine, lastLeftSendAt, lastLeftChangedAt, now)) {
                sendSide(true, lAmp, lFine)
                lastLeftSendAt = now
            }
            if (shouldSend(rAmp, rFine, lastRightSendAt, lastRightChangedAt, now)) {
                sendSide(false, rAmp, rFine)
                lastRightSendAt = now
            }

            try {
                Thread.sleep(TICK_MS)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun shouldSend(
        amp: Int,
        fine: Int,
        lastSendAt: Long,
        lastChangedAt: Long,
        now: Long,
    ): Boolean {
        if (lastSendAt != 0L && now - lastSendAt < MIN_SEND_GAP_MS) return false
        // 值变化时立即发送（由 lastLeftAmp 判断已并入外层逻辑），此处恒发。
        if (amp <= 0 && fine <= 0) return false
        val interval = if (now - lastChangedAt > 2000) IDLE_RESEND_MS else RESEND_INTERVAL_MS
        val gap = maxOf(interval, MIN_SEND_GAP_MS)
        return now - lastSendAt >= gap
    }

    // ------------------------------------------------------------------ 发送

    private fun sendSide(left: Boolean, amp: Int, fine: Int) {
        if (silent || autoSilenced) return
        val packet = JoyconProtocol.rumblePacket(left, amp, fine)
        if (hidrawWrite(left, packet)) return

        val bp = proxy ?: run {
            logError("ERR no_device ${side(left)} (proxy 未就绪)")
            return
        }
        val device = (if (left) deviceLeft else deviceRight) ?: run {
            logError("ERR no_device ${side(left)} (HID 列表无该手柄)")
            return
        }
        if (sendDataMethod == null) {
            try {
                sendDataMethod = bp.javaClass.getMethod(
                    "sendData", BluetoothDevice::class.java, String::class.java,
                )
            } catch (t: Throwable) {
                logError("ERR reflect ${t.javaClass.simpleName}")
                return
            }
        }
        val hex = toHex(packet)
        try {
            if (sendDataMethod?.invoke(bp, device, hex) != true) {
                logError("ERR send=false ${side(left)}=${safeAddress(device)}")
            }
        } catch (t: Throwable) {
            logError("ERR send ${side(left)} ${t.javaClass.simpleName}:${t.message}")
        }
    }

    // ------------------------------------------------------------------ hidraw

    private fun hidrawWrite(left: Boolean, data: ByteArray): Boolean {
        val i = if (left) 0 else 1
        val device = if (left) deviceLeft else deviceRight
        if (device == null) return false

        var stream = hidrawStreams[i]
        if (stream == null) {
            val now = SystemClock.elapsedRealtime()
            if (now < hidrawNextTryAt[i]) return false
            hidrawNextTryAt[i] = now + HIDRAW_OPEN_RETRY_MS
            val path = hidrawPathFor(device, left) ?: return false
            try {
                stream = FileOutputStream(path)
                hidrawStreams[i] = stream
                hidrawNodes[i] = path
                out("HIDRAW ${side(left)} open $path ok")
            } catch (_: Throwable) {
                return false
            }
        }
        return try {
            stream.write(data)
            stream.flush()
            true
        } catch (_: Throwable) {
            closeHidraw(i)
            false
        }
    }

    private fun hidrawPathFor(device: BluetoothDevice, left: Boolean): String? {
        hidrawPathBySysfs(device, left)?.let { return it }
        if (hidrawScanAssign) return hidrawPickByScan(left)
        return null
    }

    private fun hidrawPathBySysfs(device: BluetoothDevice, left: Boolean): String? {
        val mac = safeAddress(device).lowercase(Locale.US).replace(":", "")
        val sideTag = if (left) "(l)" else "(r)"
        var fallback: String? = null
        for (i in 0 until 8) {
            val uevent = readSmallFile("/sys/class/hidraw/hidraw$i/device/uevent") ?: continue
            val lower = uevent.lowercase(Locale.US)
            if (mac.isNotEmpty() && lower.replace(":", "").contains(mac)) return "/dev/hidraw$i"
            if (fallback == null && lower.contains(sideTag)) fallback = "/dev/hidraw$i"
        }
        return fallback
    }

    private fun hidrawPickByScan(left: Boolean): String? {
        val count = (if (deviceLeft != null) 1 else 0) + (if (deviceRight != null) 1 else 0)
        if (count == 0) return null
        val openable = mutableListOf<String>()
        for (i in 0 until 16) {
            val path = "/dev/hidraw$i"
            val f = File(path)
            if (!f.exists()) continue
            try {
                FileOutputStream(path).close()
                openable.add(path)
            } catch (_: Throwable) {
            }
        }
        if (openable.size != count) return null
        val idx = if (left) 0 else 1
        return openable.getOrNull(idx)
    }

    private fun closeHidraw(i: Int) {
        hidrawStreams[i]?.let {
            try {
                it.close()
            } catch (_: Throwable) {
            }
        }
        hidrawStreams[i] = null
        hidrawNodes[i] = null
    }

    private fun readSmallFile(path: String): String? = try {
        val reader = BufferedReader(InputStreamReader(FileInputStream(path)))
        val sb = StringBuilder()
        while (true) {
            val line = reader.readLine() ?: break
            sb.append(line).append('\n')
        }
        reader.close()
        sb.toString()
    } catch (_: Throwable) {
        null
    }

    // ------------------------------------------------------------------ 设备与状态

    private fun refreshDevices(forceLog: Boolean) {
        val bp = proxy ?: return
        lastDeviceRefreshAt = SystemClock.elapsedRealtime()
        try {
            var l: BluetoothDevice? = null
            var r: BluetoothDevice? = null
            for (d in bp.connectedDevices) {
                val name = safeName(d)
                if (!isJoyConName(name)) continue
                val lower = name.lowercase(Locale.US)
                when {
                    l == null && (lower.contains("(l)") || lower.contains("joy-con l")) -> l = d
                    r == null && (lower.contains("(r)") || lower.contains("joy-con r")) -> r = d
                    l == null -> l = d
                    r == null && d != l -> r = d
                }
            }
            if (deviceLeft == null || l == null || safeAddress(deviceLeft!!) != safeAddress(l)) closeHidraw(0)
            if (deviceRight == null || r == null || safeAddress(deviceRight!!) != safeAddress(r)) closeHidraw(1)
            deviceLeft = l
            deviceRight = r
            val line = "DEV L=${l?.let { safeAddress(it) } ?: "-"} R=${r?.let { safeAddress(it) } ?: "-"}"
            if (forceLog) out(line)
        } catch (_: Throwable) {
        }
    }

    private fun isJoyConName(name: String): Boolean {
        if (name.isEmpty()) return false
        val lower = name.lowercase(Locale.US)
        if (lower.contains("android") || lower.contains("ds5") || lower.contains("xbox") ||
            lower.contains("dualsense") || lower.contains("dualshock")
        ) return false
        if (!(lower.contains("joy-con") || lower.contains("joycon"))) return false
        if (lower.startsWith("nintendo switch")) return false
        return lower.contains("(l)") || lower.contains("(r)") ||
            lower.contains("joy-con l") || lower.contains("joy-con r") ||
            lower.contains("joycon l") || lower.contains("joycon r") ||
            lower.contains("left joy") || lower.contains("right joy")
    }

    private fun pollStateFile() {
        val f = File(STATE_PATH)
        val modified = f.lastModified()
        val now = SystemClock.elapsedRealtime()
        if (modified != stateModified && modified > 0L) {
            val v = readStateValues(f)
            if (v != null) {
                stateModified = modified
                gameLeft = v[0]
                gameLeftFine = v[1]
                gameRight = v[2]
                gameRightFine = v[3]
                stateSeenAt = now
            }
        }
        if ((gameLeft > 0 || gameRight > 0 || gameLeftFine > 0 || gameRightFine > 0) &&
            now - stateSeenAt > 2500
        ) {
            gameLeft = 0; gameRight = 0; gameLeftFine = 0; gameRightFine = 0
            out("WARN 游戏振动状态文件已过期，停止振动")
        }
    }

    private fun readStateValues(f: File): IntArray? = try {
        val line = f.inputStream().bufferedReader().readLine() ?: return null
        val parts = line.trim().split("\\s+".toRegex())
        if (parts.size == 6 && parts[0] == "L" && parts[3] == "R") {
            intArrayOf(
                parsePercent(parts[1]), parsePercent(parts[2]),
                parsePercent(parts[4]), parsePercent(parts[5]),
            )
        } else null
    } catch (_: Throwable) {
        null
    }

    // ------------------------------------------------------------------ 工具

    private fun shutdown() {
        if (running) {
            running = false
            ampLeft = 0; ampRight = 0; fineLeft = 0; fineRight = 0
            try {
                proxy?.let {
                    sendSide(true, 0, 0)
                    sendSide(false, 0, 0)
                    adapter?.closeProfileProxy(PROFILE_HID_HOST, it)
                }
            } catch (_: Throwable) {
            }
            proxy = null
            closeHidraw(0)
            closeHidraw(1)
            out("BYE")
        }
    }

    private fun safeAddress(d: BluetoothDevice): String = try {
        d.address
    } catch (_: Throwable) {
        "?"
    }

    private fun safeName(d: BluetoothDevice): String = try {
        d.name ?: ""
    } catch (_: Throwable) {
        ""
    }

    private fun side(left: Boolean): String = if (left) "L" else "R"

    private fun statusLine(): String =
        "L=${deviceLeft?.let { safeAddress(it) } ?: "-"} R=${deviceRight?.let { safeAddress(it) } ?: "-"}"

    private fun toHex(data: ByteArray): String {
        val sb = StringBuilder(data.size * 2)
        for (b in data) sb.append(String.format(Locale.US, "%02X", b.toInt() and 0xFF))
        return sb.toString()
    }
}