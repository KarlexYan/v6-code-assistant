package com.ims.code.enhanced

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.awt.FlowLayout
import java.io.File
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * 增强构建对话框：记住输出目录、版本号可保持当前、支持 integrate-server、支持清理。
 */
class EnhancedBuildDialog(private val project: Project) : DialogWrapper(project) {

    private val outputField = TextFieldWithBrowseButton()
    private val versionField = JBTextField()
    private val keepVersionCheck = JBCheckBox("保持当前版本（不修改任何项目文件）")

    private data class Option(val type: String?, val label: String, val path: String) {
        val available: Boolean get() = path.isNotBlank() && File(path).isDirectory
        val key: String get() = type ?: INTEGRATE_KEY
    }

    private val options: List<Option> = buildOptions()
    private val checks: Map<String, JBCheckBox> = options.associate { it.key to JBCheckBox(it.label) }
    private val panel: JPanel

    init {
        title = "构建项目（增强）"

        val properties = PropertiesComponent.getInstance()
        outputField.text = properties.getValue(KEY_OUTPUT) ?: defaultOutputDir()
        outputField.addBrowseFolderListener(
            "选择输出目录", null, project,
            FileChooserDescriptorFactory.createSingleFolderDescriptor()
        )

        versionField.text = defaultVersion()
        keepVersionCheck.isSelected = properties.getBoolean(KEY_KEEP_VERSION, true)
        versionField.isEnabled = !keepVersionCheck.isSelected
        keepVersionCheck.addActionListener {
            versionField.isEnabled = !keepVersionCheck.isSelected
        }

        panel = buildPanel()
        init()
    }

    private fun buildOptions(): List<Option> = listOf(
        Option("SERVER", "Server（server）", Bridge.serverPath(project).orEmpty()),
        Option("WEB", "Web（web）", Bridge.webPath(project).orEmpty()),
        Option("PDA", "PDA（pda）", Bridge.pdaPath(project).orEmpty()),
        Option("PAD", "PAD（pad）", Bridge.padPath(project).orEmpty()),
        Option(null, "integrate-server", detectIntegrateDir())
    )

    private fun buildPanel(): JPanel {
        val builder = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel("输出目录："), outputField)
            .addLabeledComponent(JBLabel("版本号："), versionField)
            .addComponent(keepVersionCheck)
            .addSeparator(12)
            .addComponent(JBLabel("构建模块："))

        options.forEach { option ->
            val box = checks.getValue(option.key)
            box.isSelected = option.available
            box.isEnabled = option.available
            if (!option.available) {
                box.text = "${option.label}（未配置或目录不存在）"
            }
            builder.addComponent(box)
        }

        val cleanRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            add(JButton("清理所选模块").apply {
                toolTipText = "对勾选的模块执行清理（macOS/Linux 用 clean 脚本，Windows 用 clean.bat）"
                addActionListener { doClean() }
            })
        }
        builder.addSeparator(8)
        builder.addComponent(cleanRow)
        builder.addSeparator(12)
        return builder.panel
    }

    override fun createCenterPanel(): JComponent = panel

    override fun doValidate(): ValidationInfo? {
        if (outputField.text.isBlank()) {
            return ValidationInfo("请选择输出目录", outputField)
        }
        if (selectedOptions().isEmpty()) {
            return ValidationInfo("请至少选择一个构建模块", panel)
        }
        if (!keepVersionCheck.isSelected && !VERSION_PATTERN.matches(versionField.text.trim())) {
            return ValidationInfo("版本号格式应为 x.y.z", versionField)
        }
        return null
    }

    private fun doClean() {
        val targets = selectedOptions().map { it.label to File(it.path) }
        if (targets.isEmpty()) {
            return
        }
        CleanBuild.start(project, targets)
    }

    fun startBuild() {
        val outputDir = outputField.text.trim()
        val properties = PropertiesComponent.getInstance()
        properties.setValue(KEY_OUTPUT, outputDir)
        properties.setValue(KEY_KEEP_VERSION, keepVersionCheck.isSelected)

        val chosen = selectedOptions()
        val standard = chosen.filter { it.type != null }
        val integrate = chosen.firstOrNull { it.type == null }
        val keepVersion = keepVersionCheck.isSelected
        val version = if (keepVersion) "" else versionField.text.trim()

        LOG.info(
            "enhanced build: output=$outputDir, standard=${standard.map { it.type }}, " +
                    "integrate=${integrate?.path}, keepVersion=$keepVersion, version=$version"
        )

        if (integrate != null) {
            // integrate-server 先构建，完成后再交给原插件引擎构建标准模块。
            // 这样不依赖引擎的 onComplete 回调，顺序确定、失败也不会静默。
            IntegrateBuild.start(project, File(integrate.path), File(outputDir)) { proceed ->
                if (proceed) {
                    runStandardBuild(outputDir, standard, version, keepVersion)
                }
            }
        } else {
            runStandardBuild(outputDir, standard, version, keepVersion)
        }
    }

    private fun runStandardBuild(
        outputDir: String,
        standard: List<Option>,
        version: String,
        keepVersion: Boolean
    ) {
        if (standard.isEmpty()) return

        val modules = ArrayList<Any>()
        standard.forEach { modules.add(Bridge.module(it.type!!, it.path, version)) }

        // 保持当前版本时 versionModules 传空：原插件引擎不会写任何版本号
        val versionModules = ArrayList<Any>()
        if (!keepVersion) {
            options.filter { it.type != null && it.available }
                .forEach { versionModules.add(Bridge.module(it.type!!, it.path, version)) }
        }

        LOG.info("standard build: modules=${standard.map { it.type }}, versionModules=${versionModules.size}")
        try {
            Bridge.build(project, outputDir, modules, versionModules) {
                LOG.info("standard build: engine callback fired")
                Unit
            }
        } catch (ex: Throwable) {
            LOG.warn("standard build: engine call failed", ex)
        }
    }

    private fun selectedOptions(): List<Option> =
        options.filter { it.available && checks[it.key]?.isSelected == true }

    private fun defaultOutputDir(): String {
        val base = project.basePath ?: return System.getProperty("user.home")
        return File(base, "dist").absolutePath
    }

    /** 现有版本的展示值：优先 server，其次 web、pda；读不到就留空。 */
    private fun defaultVersion(): String {
        val server = Bridge.serverPath(project).orEmpty()
        if (server.isNotBlank()) {
            val version = Bridge.currentServerVersion(project, server).orEmpty()
            if (version.isNotBlank()) return version
        }
        val web = Bridge.webPath(project).orEmpty()
        if (web.isNotBlank()) {
            val version = Bridge.currentWebVersion(web).orEmpty()
            if (version.isNotBlank()) return version
        }
        val pda = Bridge.pdaPath(project).orEmpty()
        if (pda.isNotBlank()) {
            val version = Bridge.currentPdaVersion(pda).orEmpty()
            if (version.isNotBlank()) return version
        }
        return ""
    }

    /** integrate-server 目录：优先 server 的同级目录，其次是项目根目录。 */
    private fun detectIntegrateDir(): String {
        val candidates = LinkedHashSet<File>()

        val serverPath = Bridge.serverPath(project).orEmpty()
        if (serverPath.isNotBlank()) {
            File(serverPath).parentFile?.let { candidates.add(File(it, "integrate-server")) }
        }

        val base = project.basePath?.let(::File)
        if (base != null) {
            candidates.add(File(base, "integrate-server"))
            base.listFiles()?.filter { it.isDirectory }?.forEach {
                candidates.add(File(it, "integrate-server"))
            }
        }

        return candidates.firstOrNull { it.isDirectory }?.absolutePath.orEmpty()
    }

    companion object {
        private val LOG = Logger.getInstance(EnhancedBuildDialog::class.java)
        private const val KEY_OUTPUT = "ims.enhanced.build.outputDir"
        private const val KEY_KEEP_VERSION = "ims.enhanced.build.keepVersion"
        private const val INTEGRATE_KEY = "INTEGRATE_SERVER"
        private val VERSION_PATTERN = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}$""")
    }
}
