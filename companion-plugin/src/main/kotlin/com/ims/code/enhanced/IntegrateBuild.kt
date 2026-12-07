package com.ims.code.enhanced

import com.intellij.ide.actions.ShowFilePathAction
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import java.awt.Desktop
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * integrate-server 的构建。
 *
 * 原插件的 ModuleType 是封闭枚举，无法加入 integrate-server，因此这里单独实现：
 * 执行项目自己的 make（回退 mvn clean install），然后把它 lib 下的 jar 复制到输出目录。
 *
 * 交付物只有一个可执行 fat jar（integrate-server-<版本>.jar），不打 zip：
 * 部署时该 jar 直接替换即可，其余目录结构由部署环境提供。
 *
 * macOS 上与标准模块保持一致：开一个 Terminal 窗口构建（能看到输出），
 * 通过结果文件判断完成后再收集产物。
 */
object IntegrateBuild {

    private val LOG = Logger.getInstance(IntegrateBuild::class.java)

    private const val TITLE = "构建 integrate-server"
    private const val BUILD_TIMEOUT_MINUTES = 30L
    private const val POLL_INTERVAL_MS = 500L

    private data class Outcome(val ok: Boolean, val message: String)

    /**
     * 启动后台构建。
     *
     * onDone 一定会被调用（成功、失败、取消、异常），参数表示是否继续后续步骤：
     * 用户取消时为 false，其余情况（含构建失败）为 true，让其余模块照常构建。
     */
    fun start(project: Project, moduleDir: File, outputDir: File, onDone: (Boolean) -> Unit = {}) {
        LOG.info("integrate build: dir=${moduleDir.absolutePath}, output=${outputDir.absolutePath}")
        object : Task.Backgroundable(project, TITLE, true) {
            override fun run(indicator: ProgressIndicator) {
                val outcome = if (SystemInfo.isMac) {
                    buildInTerminal(project, moduleDir, outputDir, indicator)
                } else {
                    buildInBackground(project, moduleDir, outputDir, indicator)
                }
                LOG.info("integrate build finished: ok=${outcome.ok}")
                if (outcome.ok) {
                    notify(project, outcome.message, NotificationType.INFORMATION, outputDir.absolutePath)
                }
            }

            override fun onSuccess() = onDone(true)

            override fun onThrowable(error: Throwable) {
                LOG.warn("integrate build threw", error)
                notify(project, "integrate-server 构建异常：${error.message}", NotificationType.ERROR)
                onDone(true)
            }

            override fun onCancel() = onDone(false)
        }.queue()
    }

    /** macOS：开 Terminal 窗口跑构建，轮询结果文件。 */
    private fun buildInTerminal(
        project: Project,
        moduleDir: File,
        outputDir: File,
        indicator: ProgressIndicator
    ): Outcome {
        if (!moduleDir.isDirectory) {
            return fail(project, "integrate-server 目录不存在：${moduleDir.absolutePath}")
        }
        val mvn = resolveExecutable("mvn")
        LOG.info("integrate build: mvn=${mvn ?: \"<not found>\"}")
        if (mvn == null) {
            return fail(project, "找不到 mvn，请确认 Maven 已安装并在登录 shell 的 PATH 中")
        }

        val token = UUID.randomUUID().toString().take(8)
        val resultFile = File(moduleDir, ".ims-integrate-result-$token.txt")
        val wrapper = File(moduleDir, ".ims-integrate-wrapper.sh")
        resultFile.delete()

        // 与标准模块保持一致：优先跑项目自己的 make 脚本，缺失时才回退到 mvn 直调。
        val makeScript = File(moduleDir, "make").takeIf { it.isFile && it.canExecute() }

        val script = buildString {
            append("#!/bin/bash\n")
            append("echo -e \"\\033]0;integrate-server building\\007\"\n")
            EnvSupport.javaHome()?.takeIf { it.isNotBlank() }
                ?.let { append("export JAVA_HOME=${it.shellQuoted()}\n") }
            EnvSupport.loginPath()?.takeIf { it.isNotBlank() }
                ?.let { append("export PATH=${it.shellQuoted()}\n") }
            append("cd ${moduleDir.absolutePath.shellQuoted()}\n")
            if (makeScript != null) {
                append("${makeScript.absolutePath.shellQuoted()} < /dev/null\n")
            } else {
                append("${mvn.shellQuoted()} -B clean install < /dev/null\n")
            }
            append("if [ \$? -eq 0 ]; then\n")
            append("    echo SUCCESS > ${resultFile.absolutePath.shellQuoted()}\n")
            append("else\n")
            append("    echo FAILURE > ${resultFile.absolutePath.shellQuoted()}\n")
            append("fi\n")
        }
        wrapper.writeText(script)
        wrapper.setExecutable(true)

        indicator.isIndeterminate = true
        indicator.text = "构建 integrate-server（终端窗口已打开）..."

        val opened = try {
            val process = ProcessBuilder("open", "-a", "Terminal", wrapper.absolutePath).start()
            process.waitFor(10, TimeUnit.SECONDS)
            true
        } catch (ex: Exception) {
            LOG.warn("integrate build: failed to open Terminal", ex)
            false
        }
        if (!opened) {
            wrapper.delete()
            return fail(project, "无法打开 Terminal，integrate-server 未开始构建")
        }

        val deadline = System.currentTimeMillis() + BUILD_TIMEOUT_MINUTES * 60_000
        while (true) {
            if (indicator.isCanceled) {
                LOG.info("integrate build: canceled while waiting; terminal build keeps running")
                wrapper.delete()
                return Outcome(false, "")
            }
            if (resultFile.isFile) break
            if (System.currentTimeMillis() > deadline) {
                wrapper.delete()
                return fail(project, "integrate-server 构建超时（${BUILD_TIMEOUT_MINUTES} 分钟）")
            }
            Thread.sleep(POLL_INTERVAL_MS)
        }

        val result = try {
            resultFile.readText().trim()
        } catch (ex: Exception) {
            ""
        }
        resultFile.delete()
        wrapper.delete()
        LOG.info("integrate build: terminal result=$result")
        if (result != "SUCCESS") {
            return fail(project, "integrate-server 构建失败，请查看终端输出")
        }
        return collectArtifact(project, moduleDir, outputDir)
    }

    /** 非 macOS：后台跑构建，输出写进日志。 */
    private fun buildInBackground(
        project: Project,
        moduleDir: File,
        outputDir: File,
        indicator: ProgressIndicator
    ): Outcome {
        if (!moduleDir.isDirectory) {
            return fail(project, "integrate-server 目录不存在：${moduleDir.absolutePath}")
        }

        indicator.isIndeterminate = true
        indicator.text = "构建 integrate-server..."

        val mvn = resolveExecutable("mvn")
        LOG.info("integrate build: mvn=${mvn ?: \"<not found>\"}")
        if (mvn == null) {
            return fail(project, "找不到 mvn，请确认 Maven 已安装并在登录 shell 的 PATH 中")
        }

        val makeScript = File(moduleDir, "make")
        val command = if (makeScript.isFile && makeScript.canExecute()) {
            listOf(makeScript.absolutePath)
        } else {
            listOf(mvn, "-B", "clean", "install")
        }

        val process = try {
            val builder = ProcessBuilder(command)
                .directory(moduleDir)
                .redirectErrorStream(true)
            EnvSupport.applyTo(builder)
            builder.start()
        } catch (ex: Exception) {
            LOG.warn("integrate build: failed to start process", ex)
            return fail(project, "启动构建进程失败：${ex.message}")
        }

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
            if (!process.waitFor(BUILD_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly()
                return fail(project, "integrate-server 构建超时（${BUILD_TIMEOUT_MINUTES} 分钟）")
            }
        } finally {
            process.destroy()
        }

        if (indicator.isCanceled) {
            LOG.info("integrate build: canceled")
            return Outcome(false, "")
        }

        val exitCode = try {
            process.exitValue()
        } catch (ex: IllegalThreadStateException) {
            -1
        }
        LOG.info("integrate build: exit=$exitCode")
        if (exitCode != 0) {
            LOG.warn("integrate build failed, last output:\n" + tail.joinToString("\n"))
            return fail(project, "integrate-server 构建失败（exit $exitCode），详见 IDEA 日志")
        }
        return collectArtifact(project, moduleDir, outputDir)
    }

    /** 把 target/integrate-server/lib 下的 jar 复制到输出目录（不再打 zip）。 */
    private fun collectArtifact(project: Project, moduleDir: File, outputDir: File): Outcome {
        val libDir = File(moduleDir, "target/integrate-server/lib")
        if (!libDir.isDirectory) {
            return fail(project, "构建产物目录不存在：${libDir.absolutePath}")
        }
        val jars = libDir.listFiles { file -> file.isFile && file.extension.equals("jar", true) }
            ?.sortedBy { it.name }
            .orEmpty()
        if (jars.isEmpty()) {
            return fail(project, "构建产物中没有 jar：${libDir.absolutePath}")
        }
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            return fail(project, "无法创建输出目录：${outputDir.absolutePath}")
        }

        return try {
            jars.forEach { source -> source.copyTo(File(outputDir, source.name), overwrite = true) }
            LOG.info("integrate build: copied ${jars.map { it.name }} -> ${outputDir.absolutePath}")
            reveal(jars.map { File(outputDir, it.name) }.firstOrNull() ?: outputDir)
            Outcome(
                true,
                "integrate-server 构建完成：${jars.joinToString("、") { it.name }} 已复制到 ${outputDir.absolutePath}"
            )
        } catch (ex: Exception) {
            LOG.warn("integrate build: copy failed", ex)
            fail(project, "复制产物失败：${ex.message}")
        }
    }

    /** 构建完成后在访达里选中产物；失败则退回打开所在目录。 */
    private fun reveal(target: File) {
        try {
            ShowFilePathAction.openFile(target)
        } catch (ex: Throwable) {
            LOG.info("reveal(${target.absolutePath}) via ShowFilePathAction failed: ${ex.message}")
            try {
                Desktop.getDesktop().open(target.parentFile ?: target)
            } catch (ignored: Exception) {
                // 打不开就只留通知里的路径
            }
        }
    }

    private fun fail(project: Project, message: String): Outcome {
        notify(project, message, NotificationType.ERROR)
        return Outcome(false, "")
    }

    private fun String.shellQuoted(): String = "'" + replace("'", "'\\''") + "'"

    /** 解析可执行文件；IDE 启动的进程 PATH 往往不含 sdkman、fnm 注入的内容。 */
    fun resolveExecutable(name: String): String? {
        val names = if (SystemInfo.isWindows) listOf("$name.cmd", "$name.bat", name) else listOf(name)
        val pathDirs = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        for (dir in pathDirs) {
            for (exe in names) {
                val file = File(dir, exe)
                if (file.isFile && file.canExecute()) return file.absolutePath
            }
        }
        if (SystemInfo.isWindows) return null

        val shell = System.getenv("SHELL") ?: "/bin/zsh"
        return try {
            val process = ProcessBuilder(shell, "-lic", "command -v $name")
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            process.waitFor(10, TimeUnit.SECONDS)
            output.lineSequence()
                .map { it.trim() }
                .lastOrNull { it.startsWith("/") && File(it).canExecute() }
        } catch (ex: Exception) {
            LOG.warn("resolveExecutable($name) failed", ex)
            null
        }
    }

    private fun notify(project: Project, content: String, type: NotificationType, path: String? = null) {
        val group = NotificationGroupManager.getInstance().getNotificationGroup("ImsEnhancedBuild")
        val notification = group.createNotification(TITLE, content, type)
        if (path != null) {
            notification.addAction(NotificationAction.createSimple("打开输出目录") {
                try {
                    Desktop.getDesktop().open(File(path))
                } catch (ignored: Exception) {
                    // 打不开就只留文字路径
                }
            })
        }
        notification.notify(project)
    }
}
