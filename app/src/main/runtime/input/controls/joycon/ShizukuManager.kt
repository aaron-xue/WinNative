package com.winlator.cmod.runtime.input.controls.joycon

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Shizuku 权限接入封装。
 *
 * 负责检测 Shizuku 管理器安装/运行/授权状态，并拉起授权流程。
 */
object ShizukuManager {

    private const val TAG = "ShizukuManager"
    private const val MANAGER_PRIMARY = "moe.shizuku.privileged.api"
    private const val MANAGER_FALLBACK = "roro.stellar.manager"

    const val REQUEST_CODE = 0x1001

    enum class Status { NOT_INSTALLED, NOT_RUNNING, NOT_GRANTED, GRANTED }

    fun isManagerInstalled(context: Context): Boolean {
        val pm = context.packageManager
        return isPkgInstalled(pm, MANAGER_PRIMARY) || isPkgInstalled(pm, MANAGER_FALLBACK)
    }

    private fun isPkgInstalled(pm: PackageManager, pkg: String): Boolean = try {
        pm.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    fun status(context: Context): Status = try {
        if (!isManagerInstalled(context)) {
            Log.i(TAG, "status -> NOT_INSTALLED")
            Status.NOT_INSTALLED
        } else if (!Shizuku.pingBinder()) {
            Log.i(TAG, "status -> NOT_RUNNING (pingBinder=false)")
            Status.NOT_RUNNING
        } else {
            val self = Shizuku.checkSelfPermission()
            Log.i(
                TAG,
                "status pingBinder=true, version=${Shizuku.getVersion()}, " +
                    "serverUid=${Shizuku.getUid()}, checkSelfPermission=$self",
            )
            if (self != PackageManager.PERMISSION_GRANTED) {
                Log.i(TAG, "status -> NOT_GRANTED")
                Status.NOT_GRANTED
            } else {
                Log.i(TAG, "status -> GRANTED")
                Status.GRANTED
            }
        }
    } catch (t: Throwable) {
        Log.i(TAG, "status -> NOT_RUNNING (${t.javaClass.simpleName})")
        Status.NOT_RUNNING
    }

    fun statusText(context: Context): String = when (status(context)) {
        Status.NOT_INSTALLED -> "未安装 Shizuku"
        Status.NOT_RUNNING -> "Shizuku 未运行"
        Status.NOT_GRANTED -> "Shizuku 未授权"
        Status.GRANTED -> "Shizuku 已授权"
    }

    fun requestPermission(requestCode: Int) {
        try {
            Shizuku.requestPermission(requestCode)
        } catch (e: Exception) {
            // 忽略：权限请求可能因服务未就绪而失败
        }
    }

    fun openManager(context: Context) {
        val pm = context.packageManager
        val pkg = when {
            isPkgInstalled(pm, MANAGER_PRIMARY) -> MANAGER_PRIMARY
            isPkgInstalled(pm, MANAGER_FALLBACK) -> MANAGER_FALLBACK
            else -> return
        }
        pm.getLaunchIntentForPackage(pkg)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(it)
        }
    }
}