@file:Suppress("unused")

package liveplugin

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowAnchor.RIGHT
import com.intellij.openapi.wm.ToolWindowManager
import liveplugin.implementation.pluginrunner.kotlin.LivePluginScript
import javax.swing.Icon
import javax.swing.JComponent

/**
 * Registers tool windows with [toolWindowId] in all IDE frames.
 * Each tool window will have content created by [createComponent] function.
 */
fun LivePluginScript.registerIdeToolWindow(
    toolWindowId: String,
    anchor: ToolWindowAnchor = RIGHT,
    icon: Icon? = null,
    canCloseContent: Boolean = false,
    createComponent: (Project) -> JComponent
) {
    registerProjectOpenListener(pluginDisposable) { project ->
        project.registerToolWindow(toolWindowId, createComponent(project), pluginDisposable, anchor, icon, canCloseContent)
    }
}

fun LivePluginScript.registerProjectToolWindow(
    toolWindowId: String,
    component: JComponent,
    anchor: ToolWindowAnchor = RIGHT,
    icon: Icon? = null,
    canCloseContent: Boolean = false
): ToolWindow =
    if (project == null) {
        error("Can't register tool window '$toolWindowId' because project is null")
    } else {
        project!!.registerToolWindow(toolWindowId, component, pluginDisposable, anchor, icon, canCloseContent)
    }

/**
 * Registers tool window with [toolWindowId] and content specified by [component] in the project.
 */
fun Project.registerToolWindow(
    toolWindowId: String,
    component: JComponent,
    disposable: Disposable,
    anchor: ToolWindowAnchor = RIGHT,
    icon: Icon? = null,
    canCloseContent: Boolean = false
): ToolWindow = runOnEdtWithWriteLock {
    val toolWindow = ToolWindowManager.getInstance(this)
        .registerToolWindow(RegisterToolWindowTask(toolWindowId, anchor, component, icon = icon, canCloseContent = canCloseContent))
    newDisposable(whenDisposed = { toolWindow.remove() }).registerParent(disposable, this)
    toolWindow
}