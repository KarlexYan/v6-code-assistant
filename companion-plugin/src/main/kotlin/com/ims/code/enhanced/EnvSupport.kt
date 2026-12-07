package com.ims.code.enhanced

import com.intellij.openapi.diagnostic.Logger
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * IDEA 从 Finder / Dock 启动时环境非常干净：PATH 不含 sdkman、fnm 注入的内容，
 * JAVA_HOME 为空。直接调用 mvn 会在几十毫秒内失败（mvn 脚本找不到 JDK）。
 *
 * 这里向用户的登录 shell 借一份 PATH 与 JAVA_HOME，再注入到子进程。
 */
object EnvSupport {

    private val LOG = Logger.getInstance(EnvSupport::class.java)

    private data class LoginEnv(val path: String?, val javaHome: String?)

    private val login: LoginEnv by lazy { resolve() }

    /** 登录 shell 里的 JAVA_HOME，供写进 Terminal 脚本时使用。 */
    fun javaHome(): String? = login.javaHome

    /** 登录 shell 里的 PATH，供写进 Terminal 脚本时使用。 */
    fun loginPath(): String? = login.path

    fun applyTo(processBuilder: ProcessBuilder) {
        val env = processBuilder.environment()

        login.javaHome?.takeIf { it.isNotBlank() }?.let { env["JAVA_HOME"] = it }

        login.path?.takeIf { it.isNotBlank() }?.let { loginPath ->
            val current = env["PATH"].orEmpty()
            env["PATH"] = if (current.isBlank()) loginPath else loginPath + File.pathSeparator + current
        }
    }

    private fun resolve(): LoginEnv {
        val shell = System.getenv("SHELL") ?: "/bin/zsh"
        return try {
            val process = ProcessBuilder(
                shell, "-lic",
                "echo \"__IMS_PATH__\$PATH\"; echo \"__IMS_JAVA_HOME__\$JAVA_HOME\""
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            process.waitFor(10, TimeUnit.SECONDS)
            val lines = output.lines()
            LoginEnv(
                path = lines.lastOrNull { it.startsWith("__IMS_PATH__") }?.removePrefix("__IMS_PATH__"),
                javaHome = lines.lastOrNull { it.startsWith("__IMS_JAVA_HOME__") }?.removePrefix("__IMS_JAVA_HOME__")
            ).also {
                LOG.info("login env resolved: JAVA_HOME=${it.javaHome}, PATH entries=${it.path?.split(File.pathSeparator)?.size}")
            }
        } catch (ex: Exception) {
            LOG.warn("failed to resolve login env", ex)
            LoginEnv(null, null)
        }
    }
}
