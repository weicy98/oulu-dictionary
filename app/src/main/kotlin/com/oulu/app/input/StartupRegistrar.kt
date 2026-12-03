package com.oulu.app.input

import dev.nucleusframework.autolaunch.AutoLaunch
import dev.nucleusframework.autolaunch.AutoLaunchResult

/**
 * Thin wrapper over Nucleus' autolaunch module.
 *
 * The module already handles per-OS specifics (Windows Run key / Startup
 * Approve, macOS SMAppService, Linux XDG autostart or systemd user unit), so
 * the app only expresses intent.
 */
object StartupRegistrar {

    data class Status(val enabled: Boolean, val supported: Boolean, val detail: String)

    fun status(): Status = runCatching {
        val state = AutoLaunch.state()
        Status(
            enabled = state == dev.nucleusframework.autolaunch.AutoLaunchState.ENABLED ||
                state == dev.nucleusframework.autolaunch.AutoLaunchState.ENABLED_BY_POLICY,
            supported = state != dev.nucleusframework.autolaunch.AutoLaunchState.UNSUPPORTED,
            detail = AutoLaunch.diagnostic(),
        )
    }.getOrElse {
        Status(enabled = false, supported = false, detail = it.message ?: "无法读取自启状态")
    }

    /** Returns null on success, or a human-readable failure reason. */
    fun setEnabled(enabled: Boolean): String? = runCatching {
        val result = if (enabled) AutoLaunch.enable() else AutoLaunch.disable()
        when (result) {
            AutoLaunchResult.OK, AutoLaunchResult.UNCHANGED -> null
            AutoLaunchResult.BLOCKED_BY_USER -> "系统禁止了自启动，请在系统设置里手动允许"
            AutoLaunchResult.BLOCKED_BY_POLICY -> "该设备策略禁止自启动"
            AutoLaunchResult.UNSUPPORTED -> "当前平台不支持自动启动"
            AutoLaunchResult.ERROR -> "设置自启动失败"
        }
    }.getOrElse { it.message ?: "设置自启动失败" }
}
