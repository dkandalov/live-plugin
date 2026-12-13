package liveplugin.implementation.pluginrunner

import com.intellij.ide.plugins.*
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IntellijInternalApi
import com.intellij.util.lang.ClassPath
import com.intellij.util.lang.UrlClassLoader
import liveplugin.implementation.LivePlugin
import liveplugin.implementation.common.*
import liveplugin.implementation.common.IdeUtil.runOnEdt
import liveplugin.implementation.pluginrunner.groovy.GroovyPluginRunner.Companion.mainGroovyPluginRunner
import liveplugin.implementation.pluginrunner.kotlin.KotlinPluginRunner.Companion.mainKotlinPluginRunner
import org.apache.oro.io.GlobFilenameFilter
import java.io.File
import java.io.FileFilter
import java.util.*
import kotlin.io.path.exists

interface PluginRunner {
    val scriptName: String

    fun setup(plugin: LivePlugin, project: Project?): Result<ExecutablePlugin, SetupError>

    fun run(executablePlugin: ExecutablePlugin, binding: Binding): Result<Unit, RunningError>

    companion object {
        @JvmStatic fun runPlugins(livePlugins: Collection<LivePlugin>, event: AnActionEvent) {
            livePlugins.forEach { livePlugin ->
                livePlugin.runAsyncWith(pluginRunners, event)
            }
        }

        @JvmStatic fun runPluginsAndAwait(livePlugins: Collection<LivePlugin>, event: AnActionEvent): Map<String, PluginError> {
            val errorByPluginId = LinkedHashMap<String, PluginError>()
            livePlugins.forEach { livePlugin ->
                livePlugin.runSyncWith(pluginRunners, event).peekFailure { errorByPluginId[livePlugin.id] = it }
            }
            return errorByPluginId
        }

        @JvmStatic fun unloadPlugins(livePlugins: Collection<LivePlugin>) {
            livePlugins.forEach { it.unload() }
        }

        fun List<LivePlugin>.canBeHandledBy(pluginRunners: List<PluginRunner>): Boolean =
            any { livePlugin ->
                pluginRunners.any { runner ->
                    livePlugin.path.allFiles().any { it.name == runner.scriptName }
                }
            }
    }
}

interface ExecutablePlugin

// Lazy to avoid trying to load runners during highlighting (workaround for https://github.com/dkandalov/live-plugin/issues/220, needs a better fix)
val pluginRunners by lazy { listOf(mainGroovyPluginRunner, mainKotlinPluginRunner) }

fun systemEnvironment(): Map<String, String> = HashMap(System.getenv())

sealed class PluginError
data class SetupError(val message: String = "", val throwable: Throwable? = null) : PluginError()
data class RunningError(val throwable: Throwable) : PluginError()

@OptIn(IntellijInternalApi::class)
@Suppress("UnstableApiUsage")
object PluginDependencies {
    @Suppress("UnstableApiUsage")
    fun createClassLoaderWithDependencies(
        classpath: List<File>,
        dependenciesDescriptors: List<IdeaPluginDescriptor>,
        plugin: LivePlugin
    ): Result<ClassLoader, SetupError> {
        val paths = classpath.map { file -> file.toPath() }.onEach { path ->
            if (!path.exists()) return SetupError("Didn't find plugin dependency '${path.toFile().absolutePath}'.").asFailure()
        }
        val selfDescriptor = PluginManagerCore.getPlugin(PluginId.getId(livePluginId))
        val parentDescriptors = (dependenciesDescriptors + selfDescriptor).filterIsInstance<PluginModuleDescriptor>()

        return PluginClassLoader_Fork(
            classPath = ClassPath(paths, UrlClassLoader.build(), null, false),
            parents = parentDescriptors.toTypedArray(),
            pluginDescriptor = DefaultPluginDescriptor(plugin.id),
            coreLoader = PluginManagerCore::class.java.classLoader,
            resolveScopeManager = null,
            packagePrefix = null,
            libDirectories = emptyList()
        ).asSuccess()
    }

    fun findPluginDescriptorsOfDependencies(lines: List<String>, keyword: String): List<Result<IdeaPluginDescriptor, String>> {
        return lines.filter { line -> line.startsWith(keyword) }
            .map { line -> line.replace(keyword, "").trim { it <= ' ' } }
            .map { PluginManagerCore.getPlugin(PluginId.getId(it))?.asSuccess() ?: "Failed to find dependent plugin '$it'.".asFailure() }
    }

    fun List<IdeaPluginDescriptor>.withTransitiveDependencies(): List<IdeaPluginDescriptor> {
        // Use LinkedHashSet so that the order of dependencies is deterministic.
        val result = LinkedHashSet<IdeaPluginDescriptor>()
        val queue = LinkedList(this)
        while (queue.isNotEmpty()) {
            val descriptor = queue.remove()
            val wasAdded = result.add(descriptor)
            if (wasAdded) {
                // Legacy `<depends>` elements
                val legacyDependencies = descriptor.dependencies
                    .mapNotNull { if (it.isOptional) null else PluginManagerCore.getPlugin(it.pluginId) }
                    .filter { it.pluginId != PluginManagerCore.CORE_ID }
                    .distinctBy { it.pluginId }

                // Modern `<dependencies>` elements and content modules
                val moduleDependencies = (descriptor as? IdeaPluginDescriptorImpl)?.moduleDependencies
                val pluginDependencies = moduleDependencies?.plugins
                    ?.mapNotNull { PluginManagerCore.getPlugin(it) }
                    ?.filter { it.pluginId != PluginManagerCore.CORE_ID }
                    ?: emptyList()
                val moduleDependencyDescriptors = moduleDependencies?.modules
                    ?.mapNotNull { PluginManagerCore.getPluginSet().findEnabledModule(it) }
                    ?: emptyList()
                val contentModules = (descriptor as? PluginMainDescriptor)?.contentModules ?: emptyList()

                queue.addAll(legacyDependencies + pluginDependencies + moduleDependencyDescriptors + contentModules)
            }
        }
        return result.toList()
    }

    fun findClasspathAdditions(lines: List<String>, keyword: String, environment: Map<String, String>): List<Result<List<File>, String>> {
        return lines.filter { line -> line.startsWith(keyword) }
            .map { line -> line.replace(keyword, "").trim { it <= ' ' } }
            .map { line -> line.inlineEnvironmentVariables(environment) }
            .map { path ->
                val files = findMatchingFiles(path).map { File(it) }
                if (files.isEmpty()) path.asFailure() else files.asSuccess()
            }
    }

    private fun findMatchingFiles(pathAndPattern: String): List<String> {
        if (File(pathAndPattern).exists()) return listOf(pathAndPattern)

        val separatorIndex = pathAndPattern.lastIndexOf(File.separator)
        val path = pathAndPattern.substring(0, separatorIndex + 1)
        val pattern = pathAndPattern.substring(separatorIndex + 1)

        val files = File(path).listFiles(GlobFilenameFilter(pattern) as FileFilter) ?: emptyArray()
        return files.map { it.absolutePath }
    }

    private fun String.inlineEnvironmentVariables(environment: Map<String, String>): String {
        var result = this
        environment.forEach { (key, value) ->
            result = result.replace("$$key", value)
        }
        return result
    }
}

private fun LivePlugin.runAsyncWith(pluginRunners: List<PluginRunner>, event: AnActionEvent) {
    val project = event.project
    val pluginRunner = pluginRunners.find { path.find(it.scriptName) != null }
        ?: return displayError(id, SetupError(message = "Startup script was not found. Tried: ${pluginRunners.map { it.scriptName }}"), project)

    runInBackground(project, "Running live-plugin '$id'") {
        val plugin = pluginRunner.setup(this, project)
            .onFailure { return@runInBackground displayError(id, it.reason, project) }

        runOnEdt { pluginRunner.run(plugin, Binding.create(this, event)) }
            .onFailure { return@runInBackground displayError(id, it.reason, project) }
    }
}

private fun LivePlugin.runSyncWith(pluginRunners: List<PluginRunner>, event: AnActionEvent): Result<Unit, PluginError> {
    val project = event.project
    val pluginRunner = pluginRunners.find { path.find(it.scriptName) != null }
        ?: return SetupError(message = "Startup script was not found. Tried: ${pluginRunners.map { it.scriptName }}").asFailure()

    val plugin = pluginRunner.setup(this, project).onFailure { return it }
    return runOnEdt {
        pluginRunner.run(plugin, Binding.create(this, event))
    }
}

private fun LivePlugin.unload() {
    runOnEdt {
        Binding.lookup(this)?.dispose()
    }
}

private fun runInBackground(project: Project?, taskDescription: String, function: () -> Unit) {
    if (project == null) {
        // Can't use ProgressManager here because it will show with modal dialogs on IDE startup when there is no project
        ApplicationManager.getApplication().executeOnPooledThread { function() }
    } else {
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, taskDescription, false, ALWAYS_BACKGROUND) {
            override fun run(indicator: ProgressIndicator) = function()
        })
    }
}

fun displayError(pluginId: String, error: PluginError, project: Project?) {
    val (title, message) = when (error) {
        is SetupError   -> Pair("Loading error: $pluginId", error.message + if (error.throwable != null) "\n" + IdeUtil.unscrambleThrowable(error.throwable) else "")
        is RunningError -> Pair("Running error: $pluginId", IdeUtil.unscrambleThrowable(error.throwable))
    }
    IdeUtil.displayError(title, message, project)
}
