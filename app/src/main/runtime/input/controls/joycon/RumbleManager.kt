package com.winlator.cmod.runtime.input.controls.joycon

import android.content.Context
import android.util.Log
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 常驻振动进程管理器。
 *
 * 通过 Shizuku 拉起 ShellRumbleService 独立进程（app_process），幂等复用同一进程，
 * 通过 stdin 下发 AMP/STOP 等指令驱动 Joy-Con 振动。
 */
object RumbleManager {

    private const val TAG = "RumbleManager"
    private const val MAIN_CLASS =
        "com.winlator.cmod.runtime.input.controls.joycon.ShellRumbleService"
    private const val LAUNCH_TIMEOUT_MS = 6000L

    private var process: Process? = null
    private var stdin: OutputStream? = null
    private val launching = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)

    // ShizukuRemoteProcess.isAlive() 在进程未退出时抛 IllegalArgumentException（而非
    // IllegalThreadStateException），不能直接调用，因此以「进程对象仍在 + 已 READY」作为就绪判据。
    fun isReady(): Boolean = ready.get() && process != null

    /** 幂等拉起振动进程。返回 true 表示进程已就绪。 */
    @Synchronized
    fun ensureStarted(context: Context): Boolean {
        if (isReady()) return true
        if (launching.get()) return false

        launching.set(true)
        try {
            val apk = context.getPackageCodePath()
            // 对齐 geek-mode：单引号包裹并转义路径，且用绝对路径 app_process，避免 sh 环境 PATH 缺失。
            val escaped = apk.replace("'", "'\\''")
            val cmd = "exec env CLASSPATH='$escaped' /system/bin/app_process /system/bin $MAIN_CLASS"
            Log.i(TAG, "启动振动进程: $cmd")

            val p = ShizukuProcessLauncher.shell(cmd)
            process = p
            stdin = p.outputStream
            ready.set(false)

            // 持续排空 stdout，避免子进程日志塞满管道缓冲导致卡死；同时识别 READY/ERR。
            Thread(
                {
                    try {
                        val reader = p.inputStream.bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            Log.i(TAG, "[rumble] $line")
                            if (line.startsWith("READY")) ready.set(true)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        if (process === p) reset()
                    }
                },
                "rumble-stdout",
            ).apply { isDaemon = true; start() }

            // 排空 stderr：app_process 启动失败（类找不到 / classpath 错误）时错误写在这里，
            // 不排空会阻塞，且看不到失败原因。
            Thread(
                {
                    try {
                        val reader = p.errorStream.bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            Log.e(TAG, "[rumble-err] $line")
                        }
                    } catch (_: Throwable) {
                    }
                },
                "rumble-stderr",
            ).apply { isDaemon = true; start() }

            // 看门狗：通过 waitFor() 监听进程退出，退出后 reset 掉 process/ready。
            Thread(
                {
                    val exit = try { p.waitFor() } catch (_: Throwable) { -1 }
                    Log.i(TAG, "振动进程退出 exit=$exit")
                    if (process === p) reset()
                },
                "rumble-watchdog",
            ).apply { isDaemon = true; start() }

            val deadline = System.currentTimeMillis() + LAUNCH_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                if (ready.get()) break
                if (process !== p) {
                    Log.e(TAG, "振动进程启动失败（进程已退出）")
                    return false
                }
                try {
                    Thread.sleep(20)
                } catch (_: InterruptedException) {
                    break
                }
            }

            if (!ready.get()) {
                Log.e(TAG, "振动进程启动失败（等待 READY 超时）")
                return false
            }
            Log.i(TAG, "振动进程就绪")
            return true
        } catch (t: Throwable) {
            Log.e(TAG, "启动振动进程异常", t)
            return false
        } finally {
            launching.set(false)
        }
    }

    /** 触发单侧/双侧振动。amp/fine 为 0-100。 */
    fun rumble(left: Boolean, right: Boolean, amp: Int, fine: Int, durationMs: Long) {
        if (!ready.get()) return
        val out = stdin ?: return
        val cmd = when {
            left && right -> "AMP BOTH $amp $fine\n"
            left -> "AMP L $amp $fine\n"
            right -> "AMP R $amp $fine\n"
            else -> return
        }
        try {
            out.write(cmd.toByteArray(Charsets.UTF_8))
            out.flush()
        } catch (_: Throwable) {
        }
        if (durationMs > 0) {
            Thread({ Thread.sleep(durationMs); stopRumble(left, right) }, "rumble-stop")
                .apply { isDaemon = true; start() }
        }
    }

    private fun stopRumble(left: Boolean, right: Boolean) {
        val out = stdin ?: return
        val cmd = when {
            left && right -> "STOP\n"
            left -> "AMP L 0 0\n"
            right -> "AMP R 0 0\n"
            else -> return
        }
        try {
            out.write(cmd.toByteArray(Charsets.UTF_8))
            out.flush()
        } catch (_: Throwable) {
        }
    }

    fun stopAll() {
        val out = stdin ?: return
        try {
            out.write("STOP\n".toByteArray(Charsets.UTF_8))
            out.flush()
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun shutdown() {
        val p = process
        val out = stdin
        if (out != null) {
            try {
                out.write("QUIT\n".toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (_: Throwable) {
            }
        }
        if (p != null) {
            try {
                p.destroy()
            } catch (_: Throwable) {
            }
        }
        reset()
    }

    private fun reset() {
        process = null
        stdin = null
        ready.set(false)
    }
}