package com.winlator.cmod.runtime.input.controls.joycon

import rikka.shizuku.Shizuku
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Launches a helper process through Shizuku's (hidden) newProcess API.
 *
 * The Joy-Con rumble helper runs as /system/bin/app_process in shell/root context so it can write
 * the raw hidraw node (or, as a fallback, reflectively call BluetoothHidHost.sendData).
 */
object ShizukuProcessLauncher {

    @Volatile
    private var newProcessMethod: Method? = null

    /** 以 shell 命令方式启动进程（等价于 sh -c command）。 */
    @Throws(Throwable::class)
    fun shell(command: String): Process =
        start(arrayOf("/system/bin/sh", "-c", command), null, null)

    @Throws(Throwable::class)
    fun start(cmd: Array<String>, env: Array<String>?, dir: String?): Process {
        val method = loadMethod()
        return try {
            method.invoke(null, cmd, env, dir) as Process
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    private fun loadMethod(): Method {
        newProcessMethod?.let { return it }
        synchronized(this) {
            newProcessMethod?.let { return it }
            val method = try {
                Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java,
                ).apply { isAccessible = true }
            } catch (e: NoSuchMethodException) {
                throw IllegalStateException("当前 Shizuku API 没有 newProcess（版本不匹配）", e)
            }
            newProcessMethod = method
            return method
        }
    }
}