package liveplugin.implementation

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInspection.InspectionProfileEntry
import com.intellij.codeInspection.InspectionWrapperUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import liveplugin.whenDisposed


fun registerInspectionIn(project: Project, disposable: Disposable = project, inspection: InspectionProfileEntry) {
    val projectProfile = InspectionProjectProfileManager.getInstance(project).currentProfile
    projectProfile.addTool(project, InspectionWrapperUtil.wrapTool(inspection), emptyMap())
    projectProfile.enableTool(inspection.shortName, project)
    restartCodeAnalyzer(project, reason = "Registered inspection ${inspection.shortName}")

    disposable.whenDisposed {
        projectProfile.removeTool(InspectionWrapperUtil.wrapTool(inspection))
        restartCodeAnalyzer(project, reason = "Unregistered inspection ${inspection.shortName}")
    }
}

private fun restartCodeAnalyzer(project: Project, reason: String) {
    if (!project.isDisposed) DaemonCodeAnalyzer.getInstance(project).restart(reason)
}
