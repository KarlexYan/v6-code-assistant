package com.ims.code.enhanced

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent

/**
 * 菜单入口：Tools → 构建项目（增强）
 */
class EnhancedBuildAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        // 复用原插件的配置门禁：项目未配置三端路径时，引导用户先去原插件设置页
        if (!Bridge.requireConfigured(project)) return
        val dialog = EnhancedBuildDialog(project)
        if (!dialog.showAndGet()) return
        dialog.startBuild()
    }
}
