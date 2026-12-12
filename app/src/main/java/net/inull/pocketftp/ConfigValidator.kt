package net.inull.pocketftp

import java.io.File

/**
 * 启动前的配置校验结果。
 *
 * [Valid] 带回规范化后的端口、最大连接数与根目录绝对路径；[Invalid] 只带错误类型，
 * 由界面负责映射成文案（便于 i18n 与单测）。
 */
sealed interface ConfigValidation {

    data class Valid(
        val port: Int,
        val maxConnections: Int,
        val rootPath: String,
    ) : ConfigValidation

    data class Invalid(val error: Error) : ConfigValidation

    enum class Error {
        PORT,
        MAX_CONNECTIONS,
        ROOT_EMPTY,
        ROOT_UNAVAILABLE,
        USERNAME_EMPTY,
    }
}

/**
 * 纯校验逻辑（不依赖 Android），与界面、服务解耦，可直接 JVM 单测。
 *
 * 规则与界面提示一一对应：
 * - 端口 1024–65535；
 * - 最大连接数 ≥ 0（空视为 0，即不限）；
 * - 根目录非空、可创建且必须是目录；
 * - 非匿名登录时用户名不能为空。
 */
object ConfigValidator {

    fun validate(
        portText: String,
        maxConnectionsText: String,
        rootText: String,
        username: String,
        anonymous: Boolean,
    ): ConfigValidation {
        val port = portText.trim().toIntOrNull()
        if (port == null || port !in 1024..65535) {
            return ConfigValidation.Invalid(ConfigValidation.Error.PORT)
        }

        val maxConnections = maxConnectionsText.trim().toIntOrNull() ?: 0
        if (maxConnections < 0) {
            return ConfigValidation.Invalid(ConfigValidation.Error.MAX_CONNECTIONS)
        }

        val rootPath = rootText.trim()
        if (rootPath.isEmpty()) {
            return ConfigValidation.Invalid(ConfigValidation.Error.ROOT_EMPTY)
        }
        val root = File(rootPath)
        if (!root.exists() && !root.mkdirs()) {
            return ConfigValidation.Invalid(ConfigValidation.Error.ROOT_UNAVAILABLE)
        }
        if (!root.isDirectory) {
            return ConfigValidation.Invalid(ConfigValidation.Error.ROOT_UNAVAILABLE)
        }

        if (!anonymous && username.trim().isEmpty()) {
            return ConfigValidation.Invalid(ConfigValidation.Error.USERNAME_EMPTY)
        }

        return ConfigValidation.Valid(port, maxConnections, root.absolutePath)
    }
}
