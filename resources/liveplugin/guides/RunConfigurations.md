# Run configurations in live plugins

How to start, create and change run configurations, add steps before they start, and make your own type of run configuration.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.

To react to programs which users start and to read their output, see [Output, processes and terminal](Output.md#programs-started-by-users).
To run a command without a run configuration, see [Running commands](Commands.md).


## Quick version

```kotlin
// example: quick
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import liveplugin.registerAction
import liveplugin.show

registerAction(id = "Run My Tests") { event ->
    val project = event.project ?: return@registerAction
    val settings = RunManager.getInstance(project).findConfigurationByName("My Tests")
        ?: return@registerAction show("There is no run configuration with the name 'My Tests'")
    ProgramRunnerUtil.executeConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance())
}
```


## Main classes

- `RunnerAndConfigurationSettings` (called "settings" in the examples) is one line in the list of run configurations:
  name, folder, steps before launch, where it's saved.
- `RunConfiguration` (`settings.configuration`) is what to run, e.g. a script and its parameters. Each type has its own class.
- `ConfigurationType` is the type, e.g. "Shell Script" or "Gradle".
- `Executor` is how to run it, e.g. run or debug.


## What to use

| To do                                    | Use                                                                                  |
|------------------------------------------|--------------------------------------------------------------------------------------|
| get all run configurations               | `RunManager.getInstance(project).allSettings`                                        |
| get or change the selected one           | `RunManager.getInstance(project).selectedConfiguration`                              |
| find by name                             | `RunManager.getInstance(project).findConfigurationByName("Name")`                    |
| run it                                   | `ProgramRunnerUtil.executeConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance())` |
| debug it                                 | the same with `DefaultDebugExecutor.getDebugExecutorInstance()`                      |
| run it and wait for the result           | `ProgramRunnerUtil.executeConfigurationAsync(...)`, see [the example](#run-several-one-after-another) |
| add, remove                              | `addConfiguration(settings)`, `removeConfiguration(settings)` in `RunManager`        |
| share it with the team in `.idea`        | `settings.storeInDotIdeaFolder()` before `addConfiguration(settings)`                |
| get running programs                     | `ExecutionManager.getInstance(project).getRunningProcesses()`                        |
| know when configurations are changed     | `RunManagerListener.TOPIC` in the message bus of the project                         |


## Examples

### Run several one after another

Runs `Build`, then `Tests` and then `Deploy`. Stops if one of them fails.

```kotlin
// example: chain
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.project.Project
import liveplugin.registerAction
import liveplugin.runLaterOnEdt
import liveplugin.show

fun runAll(project: Project, names: List<String>) {
    val name = names.firstOrNull() ?: return show("All done")
    val settings = RunManager.getInstance(project).findConfigurationByName(name) ?: return show("Couldn't find '$name'")
    val environment = ExecutionEnvironmentBuilder.create(DefaultRunExecutor.getRunExecutorInstance(), settings).build()

    ProgramRunnerUtil.executeConfigurationAsync(environment, false, true, ProgramRunner.Callback { descriptor ->
        descriptor?.processHandler?.addProcessListener(object : ProcessListener {
            override fun processTerminated(event: ProcessEvent) {
                if (event.exitCode == 0) runLaterOnEdt { runAll(project, names.drop(1)) }
                else show("'$name' failed with exit code ${event.exitCode}")
            }
        })
    })
}

registerAction(id = "Build Test Deploy") { event ->
    runAll(event.project ?: return@registerAction, listOf("Build", "Tests", "Deploy"))
}
```

### Create a run configuration

Creates a "Shell Script" run configuration from the selected text, and runs it.

```kotlin
// example: create
// depends-on-plugin com.jetbrains.sh
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.sh.run.ShConfigurationType
import com.intellij.sh.run.ShRunConfiguration
import liveplugin.editor
import liveplugin.registerAction

registerAction(id = "Run Selection as Script") { event ->
    val project = event.project ?: return@registerAction
    val script = event.editor?.selectionModel?.selectedText ?: return@registerAction

    val runManager = RunManager.getInstance(project)
    val name = "Script: " + script.lines().first().take(30)
    val settings = runManager.findConfigurationByName(name)
        ?: runManager.createConfiguration(name, ShConfigurationType::class.java)

    val configuration = settings.configuration as ShRunConfiguration
    configuration.scriptText = script
    configuration.isExecuteScriptFile = false // Use the text above and not a file.
    configuration.isExecuteInTerminal = false
    configuration.scriptWorkingDirectory = project.basePath

    runManager.setTemporaryConfiguration(settings) // Also selects it.
    ProgramRunnerUtil.executeConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance())
}
```

- Temporary run configurations have a paler icon, and the IDE keeps only the last few of them.
  To keep it forever, use `runManager.addConfiguration(settings)` instead.
- Other types work in the same way. To find the class, create a run configuration in the IDE and run
  `show(RunManager.getInstance(project!!).selectedConfiguration?.configuration?.javaClass)`.

### Step before launch

Adds "Check Free Disk Space" to `Before launch` in the run configuration window. If there is not enough space, nothing is started.

```kotlin
// example: before
import com.intellij.execution.BeforeRunTask
import com.intellij.execution.BeforeRunTaskProvider
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.Key
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.show
import java.io.File

val taskId = Key.create<CheckDiskTask>("my-plugin.check-disk")

class CheckDiskTask(id: Key<CheckDiskTask>) : BeforeRunTask<CheckDiskTask>(id)

class CheckDisk(private val taskId: Key<CheckDiskTask>) : BeforeRunTaskProvider<CheckDiskTask>() {
    override fun getId() = taskId
    override fun getName() = "Check Free Disk Space"
    override fun getIcon() = AllIcons.Actions.ProfileMemory
    override fun createTask(runConfiguration: RunConfiguration) = CheckDiskTask(taskId)

    // Called in background. Return false to cancel the launch.
    override fun executeTask(
        context: DataContext, configuration: RunConfiguration, environment: ExecutionEnvironment, task: CheckDiskTask
    ): Boolean {
        val freeGb = File(configuration.project.basePath!!).usableSpace / 1_000_000_000
        if (freeGb < 5) show("Not started: only $freeGb GB of disk space left")
        return freeGb >= 5
    }
}

registerProjectOpenListener(pluginDisposable) { project ->
    val disposable = newDisposable().registerParent(pluginDisposable, project)
    @Suppress("UNCHECKED_CAST")
    BeforeRunTaskProvider.EP_NAME.getPoint(project)
        .registerExtension(CheckDisk(taskId) as BeforeRunTaskProvider<BeforeRunTask<*>>, disposable)

    // Replace steps which were loaded before the plugin or created by its previous version. Without this they are skipped.
    StartupManager.getInstance(project).runAfterOpened {
        RunManager.getInstance(project).allConfigurationsList.forEach { configuration ->
            configuration.beforeRunTasks = configuration.beforeRunTasks.map { task ->
                if (task.providerId.toString() != taskId.toString()) task
                else CheckDiskTask(taskId).also { it.isEnabled = task.isEnabled }
            }
        }
    }
}
```

To add the step from code: `settings.configuration.beforeRunTasks += CheckDiskTask(taskId).also { it.isEnabled = true }`.

### Your own type

Adds the "Make Target" type, which runs a target from a `Makefile`. You can also right-click on a target in a `Makefile` to run it.

```kotlin
// example: type
import com.intellij.execution.Executor
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.configurations.SimpleConfigurationType
import com.intellij.execution.configurations.runConfigurationType
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.NotNullLazyValue
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import liveplugin.whenDisposed
import javax.swing.JComponent

// What is saved.
class MakeOptions : RunConfigurationOptions() {
    var target by string("")
}

class MakeType : SimpleConfigurationType(
    "my-plugin.make", "Make Target", "Runs a target from Makefile", NotNullLazyValue.createValue { AllIcons.Actions.Compile }
) {
    override fun createTemplateConfiguration(project: Project) = MakeConfiguration(project, this, "Make")
    override fun getOptionsClass() = MakeOptions::class.java
    override fun isEditableInDumbMode() = true
}

class MakeConfiguration(project: Project, factory: ConfigurationFactory, name: String) :
    RunConfigurationBase<MakeOptions>(project, factory, name) {

    var target: String
        get() = (options as MakeOptions).target ?: ""
        set(value) { (options as MakeOptions).target = value }

    override fun getConfigurationEditor() = MakeEditor()

    override fun checkConfiguration() {
        if (target.isBlank()) throw RuntimeConfigurationError("Target is empty")
    }

    override fun getState(executor: Executor, environment: ExecutionEnvironment) = object : CommandLineState(environment) {
        override fun startProcess(): ProcessHandler {
            val commandLine = GeneralCommandLine("make", target).withWorkDirectory(project.basePath)
            return ColoredProcessHandler(commandLine).also { ProcessTerminatedListener.attach(it) } // Prints the exit code.
        }
    }
}

// The form in the window with run configurations.
class MakeEditor : SettingsEditor<MakeConfiguration>() {
    private val targetField = JBTextField()

    override fun createEditor(): JComponent = FormBuilder.createFormBuilder().addLabeledComponent("Target:", targetField).panel
    override fun resetEditorFrom(configuration: MakeConfiguration) { targetField.text = configuration.target }
    override fun applyEditorTo(configuration: MakeConfiguration) { configuration.target = targetField.text }
}

// Adds "Run" to the right-click menu.
class MakeProducer : LazyRunConfigurationProducer<MakeConfiguration>() {
    override fun getConfigurationFactory(): ConfigurationFactory = runConfigurationType<MakeType>()

    override fun setupConfigurationFromContext(
        configuration: MakeConfiguration, context: ConfigurationContext, sourceElement: Ref<PsiElement>
    ): Boolean {
        val target = targetAt(context) ?: return false
        configuration.target = target
        configuration.name = "make $target"
        return true
    }

    // If there is already a run configuration for this place, the IDE uses it.
    override fun isConfigurationFromContext(configuration: MakeConfiguration, context: ConfigurationContext) =
        configuration.target == targetAt(context)

    private fun targetAt(context: ConfigurationContext): String? {
        val location = context.location ?: return null
        val file = location.psiElement.containingFile ?: return null
        if (file.name != "Makefile") return null
        val offset = context.dataContext.getData(CommonDataKeys.CARET)?.offset ?: return null
        val line = file.text.substring(0, offset).substringAfterLast('\n') + file.text.substring(offset).substringBefore('\n')
        return Regex("([\\w.-]+)\\s*:(?!=).*").matchEntire(line)?.groupValues?.get(1)
    }
}

ConfigurationType.CONFIGURATION_TYPE_EP.point.registerExtension(MakeType(), pluginDisposable)
RunConfigurationProducer.EP_NAME.point.registerExtension(MakeProducer(), pluginDisposable)

// Without this, run configurations which weren't saved yet are lost when you run the plugin again.
pluginDisposable.whenDisposed { ProjectManager.getInstance().openProjects.forEach { it.save() } }
```

- **Your options class is what is saved.** Use `by string()`, `by property(0)`, `by list<String>()` etc. from `BaseState` for its fields.
- **When the plugin is unloaded, its run configurations are shown as "Unknown".** They work again after you run the plugin.
- For a button in the editor next to a target, add an icon as described
  in [editor gutter](Gutter.md) and run the configuration from it.


## Good to know

- **Registering or unloading a `ConfigurationType` reloads run configurations in all open projects.**
  While you are writing the plugin, try it in a project where you can lose run configurations.
- **Don't change the id of the type or of the step.** Saved run configurations refer to them.
- **`findConfigurationByName` returns the first one** if there are several with the same name and different types.
  To be precise, use `findConfigurationByTypeAndName`.
- **Start run configurations on the UI thread**, e.g. directly in an action or with `runLaterOnEdt`.
- **`processHandler` can be null** in the callback, because some run configurations don't start a process.
- **A step before launch only works in run configurations which have it.** There is no need to add it to each of them:
  add it to the template in `Edit configuration templates...`, and new run configurations will have it.


## See also

- [Output, processes and terminal](Output.md)
- [Running commands](Commands.md)
- [Listeners and cleanup](Listeners.md)
- [Run configurations](https://plugins.jetbrains.com/docs/intellij/run-configurations.html) in IntelliJ Platform SDK docs
- `RunManager.kt`, `ProgramRunnerUtil.java` and `ShRunConfiguration.java` in the IntelliJ source code
