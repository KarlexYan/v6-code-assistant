package com.ims.code.enhanced

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 清理所选模块，规则与原插件一致：
 * Windows 执行 clean.bat，macOS / Linux 执行无扩展名的 clean 脚本。
 */
object CleanBuild {

    private val LOG = Logger.getInstance(CleanBuild::class.java)

    private const val TITLE = "清理模块"
    private const val TIMEOUT_MINUTES = 10L

    fun start(project: Project, targets: List<Pair<String, File>>) {
        if (targets.isEmpty()) {
            notify(project, "没有可清理的模块", NotificationType.WARNING)
            return
        }
        LOG.info("clean: targets=${targets.map { it.first }}")

        object : Task.Backgroundable(project, TITLE, true) {
            override fun run(indicator: ProgressIndicator) {
                val failed = mutableListOf<String>()
                val skipped = mutableListOf<String>()

                targets.forEach { (label, dir) ->
                    if (indicator.isCanceled) return
                    val command = resolveCleanCommand(dir)
                    if (command == null) {
                        LOG.info("clean: no script for $label (${dir.absolutePath})")
                        skipped.add(label)
                        return@forEach
                    }
                    indicator.isIndeterminate = true
                    indicator.text = "清理 $label..."

                    val ok = try {
                        runCommand(command, dir, indicator)
                    } catch (ex: Exception) {
                        LOG.warn("clean: $label failed to start", ex)
                        false
                    }
                    if (!ok) failed.add(label)
                }

                val message = buildString {
                    append("清理完成")
                    if (failed.isNotEmpty()) append("；失败：${failed.joinToString("、")}")
                    if (skipped.isNotEmpty()) append("；无 clean 脚本跳过：${skipped.joinToString("、")}")
                }
                val type = when {
                    failed.isEmpty() && skipped.isEmpty() -> NotificationType.INFORMATION
                    failed.isEmpty() -> NotificationType.WARNING
                    else -> NotificationType.WARNING
                }
                notify(project, message, type)
            }
        }.queue()
    }

    private fun resolveCleanCommand(dir: File): List<String>? {
        if (!dir.isDirectory) return null
        return if (SystemInfo.isWindows) {
            val bat = File(dir, "clean.bat")
            if (bat.isFile) listOf("cmd.exe", "/c", "clean.bat") else null
        } else {
            val script = File(dir, "clean")
            if (script.isFile && script.canExecute()) listOf(script.absolutePath) else null
        }
    }

    private fun runCommand(command: List<String>, dir: File, indicator: ProgressIndicator): Boolean {
        val builder = ProcessBuilder(command)
            .directory(dir)
            .redirectErrorStream(true)
        EnvSupport.applyTo(builder)
        val process = builder.start()

        val tail = ArrayDeque<String>()
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                if (indicator.isCanceled) {
                    process.destroyForcibly()
                } else if (line.isNotBlank()) {
                    indicator.text2 = line.take(200)
                    tail.addLast(line)
                    if (tail.size > 40) tail.removeFirst()
                }
            }
            if (!process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly()
                return false
            }
        } finally {
            process.destroy()
        }
        val exitCode = try {
            process.exitValue()
        } catch (ex: IllegalThreadStateException) {
            -1
        }
        LOG.info("clean: ${dir.name} exit=$exitCode")
        if (exitCode != 0) {
            LOG.warn("clean failed in ${dir.absolutePath}, last output:\n" + tail.joinToString("\n"))
        }
        return exitCode == 0
    }

    private fun notify(project: Project, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("ImsEnhancedBuild")
            .createNotification(TITLE, content, type)
            .notify(project)
    }
}
