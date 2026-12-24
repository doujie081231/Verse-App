package com.verse.explorer.app.util

import android.app.ActivityManager
import android.content.Context
import android.os.Process

/** 设备内存安全上限（为系统预留可用内存） */
object MemoryLimits {

    fun maxMemoryForSettings(context: Context): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 2048
        val info = ActivityManager.MemoryInfo()
        runCatching { am.getMemoryInfo(info) }.onFailure { return 2048 }
        val deviceRamMb = (info.totalMem / (1024L * 1024L)).toInt()
        if (deviceRamMb <= 0) return 2048
        val is32Bit = !Process.is64Bit()
        val maxRam = if (is32Bit || deviceRamMb < 2048) {
            minOf(1024, deviceRamMb)
        } else {
            deviceRamMb - if (deviceRamMb < 3064) 800 else 1024
        }
        return maxRam.coerceAtLeast(256)
    }
}
