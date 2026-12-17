# Output, processes and terminal in live plugins

How to stream output into a console, add links to it, react to programs which users run,
and show results in the `Build`, `Run` and `Terminal` tool windows.
To run a command and use its result, see [running commands](Commands.md).
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

```kotlin
import com.intellij.execution.ui.ConsoleViewContentType.NORMAL_OUTPUT
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.showInConsole

registerAction(id = "Count to Ten") { event ->
    val console = event.project?.showInConsole("Counting\n", "Count") ?: return@registerAction
    runBackgroundTask("Counting") { indicator ->
        (1..10).forEach {
            indicator.checkCanceled()
            console.print("$it\n", NORMAL_OUTPUT) // Can be called from any thread.
            Thread.sleep(500)
        }
    }
}
```


## What to use

| You want to | Use |
|---|---|
| show text as it's produced | `project.showInConsole(...)` and `console.print(...)` |
| the same with `Stop` and `Rerun` buttons | [`RunContentExecutor`](#stop-and-rerun) |
| make parts of the output clickable | [filter](#links) |
| do something when a program prints a line or ends | [`ExecutionListener`](#programs-started-by-users) |
| show steps with errors and warnings in files | [`Build` tool window](#steps-in-the-build-tool-window) |
| show passed and failed checks | [tree of tests](#results-as-a-tree-of-tests) |
| run a command which needs a real terminal, or let the user continue in it | [terminal](#terminal) |


## Console

- **Text is added in batches**, so you can print often. 50,000 calls took 0.1 seconds.
- **Only the last 1 MB is kept** by default. Users can change it in `Settings | Editor | General | Console`.
  If all the output is important, write it to a file too.
- **To update the last line**, e.g. to show progress, start the text with `\r`: `console.print("\r80%", NORMAL_OUTPUT)`.
- **`print` doesn't understand colour codes** of terminals, they are shown as `[31m`. Decode them first:
  ```kotlin
  val decoder = AnsiEscapeDecoder() // Use the same one for the whole output.
  decoder.escapeText(text, ProcessOutputTypes.STDOUT) { part, type ->
      console.print(part, ConsoleViewContentType.getConsoleViewType(type))
  }
  ```
  This isn't needed for `ColoredProcessHandler` and `KillableColoredProcessHandler`.
- `console.printHyperlink("Open report", HyperlinkInfo { project -> ... })` adds one link.
  For links in text which you don't print yourself, use a [filter](#links).


## Stop and rerun

`RunContentExecutor` opens a tab in the `Run` tool window with `Rerun`, `Stop` and `Close` buttons. It shows output of a `ProcessHandler`.

### Output of the plugin

If the output comes from your code and not from a program, make a `ProcessHandler` which only passes text.
This example finds long lines. The file names in the output are links.

```kotlin
// example: job
import com.intellij.execution.RunContentExecutor
import com.intellij.execution.filters.RegexpFilter
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.openapi.project.Project
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.runOnEdt
import java.io.File

// Looks like a process to the IDE, but its output comes from the plugin.
class Job : ProcessHandler() {
    fun print(text: String) = notifyTextAvailable(text, ProcessOutputTypes.STDOUT)
    fun finish(exitCode: Int) = notifyProcessTerminated(exitCode)

    override fun destroyProcessImpl() = finish(exitCode = 1) // "Stop" button
    override fun detachProcessImpl() = notifyProcessDetached()
    override fun detachIsDefault() = false
    override fun getProcessInput() = null
}

fun findLongLines(project: Project, folder: File) {
    val job = Job()
    runOnEdt {
        RunContentExecutor(project, job)
            .withTitle("Long Lines")
            .withFilter(RegexpFilter(project, "${RegexpFilter.FILE_PATH_MACROS}:${RegexpFilter.LINE_MACROS}:.*"))
            .withStop({ job.destroyProcess() }, { !job.isProcessTerminated })
            .withRerun { findLongLines(project, folder) }
            .run()
    }
    runBackgroundTask("Looking for long lines") {
        try {
            folder.walk().filter { it.extension == "kt" }.forEach { file ->
                file.readLines().forEachIndexed { i, line ->
                    if (job.isProcessTerminated) return@runBackgroundTask
                    if (line.length > 140) job.print("$file:${i + 1}: ${line.length} characters\n")
                }
            }
        } finally {
            job.finish(exitCode = 0) // Does nothing if the job was already stopped.
        }
    }
}

registerAction(id = "Find Long Lines") { event ->
    val project = event.project ?: return@registerAction
    val projectPath = project.basePath ?: return@registerAction
    findLongLines(project, File(projectPath, "src"))
}
```

- `RegexpFilter` makes links from `$FILE_PATH$`, `$LINE$` and `$COLUMN$`. The rest of the text is a regular expression.
- **Always finish the job**, also after errors. Otherwise, the IDE thinks that it's still running.
- `run()` saves all files and must be called on the UI thread.
- If a tab with a finished process isn't pinned, the next one can replace it.

### Program which reads input

Text typed into the console is sent to the process, so there is nothing to add for it.

```kotlin
// example: input
import com.intellij.execution.RunContentExecutor
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.openapi.project.Project
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.runOnEdt

fun runPython(project: Project) {
    runBackgroundTask("Starting Python") {
        KillableColoredProcessHandler(
            GeneralCommandLine("python3", "-i", "-u").withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
        ).also { it.setShouldKillProcessSoftly(false) } // Because Python doesn't stop on Ctrl+C.
    }.thenAccept { process ->
        runOnEdt {
            RunContentExecutor(project, process)
                .withTitle("Python")
                .withStop({ process.destroyProcess() }, { !process.isProcessTerminated })
                .withRerun { process.destroyProcess(); runPython(project) }
                .run()
        }
    }
}

registerAction(id = "Run Python") { event -> runPython(event.project ?: return@registerAction) }
```

- Create the process in background, as here. Doing it on the UI thread is an IDE error.
- By default, `destroyProcess()` only sends Ctrl+C to the program, so that it can finish its work.
  **Some programs ignore it and keep running**, and calling `destroyProcess()` again does nothing.
  Use `setShouldKillProcessSoftly(false)` as above, or `killProcess()` if the program is still running after a while.


## Links

Adds links to IntelliJ issues, e.g. `IDEA-123456`, in all consoles, including programs which users run.

```kotlin
// example: links
import com.intellij.execution.filters.BrowserHyperlinkInfo
import com.intellij.execution.filters.ConsoleFilterProvider
import com.intellij.execution.filters.Filter
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project

class IssueLinks : Filter, DumbAware {
    private val regex = Regex("\\bIDEA-\\d+\\b")

    // "line" is the last line of the output, and "entireLength" is the length of the output including this line.
    override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
        val lineStart = entireLength - line.length
        val links = regex.findAll(line).map {
            val url = BrowserHyperlinkInfo("https://youtrack.jetbrains.com/issue/${it.value}")
            Filter.ResultItem(lineStart + it.range.first, lineStart + it.range.last + 1, url)
        }.toList()
        return if (links.isEmpty()) null else Filter.Result(links)
    }
}

class IssueLinksProvider : ConsoleFilterProvider {
    override fun getDefaultFilters(project: Project): Array<Filter> = arrayOf(IssueLinks())
}

ConsoleFilterProvider.FILTER_PROVIDERS.point.registerExtension(IssueLinksProvider(), pluginDisposable)
```

- Other links: `OpenFileHyperlinkInfo(project, virtualFile, line)` for files (lines start from 0),
  `HyperlinkInfo { project -> ... }` for any code.
- **It's called for each line of output of every program**, in background. Keep it fast.
- It's only used in consoles which are opened after it was registered. It's also used in the terminal.

### Hide lines

Collapses lines which start with `DEBUG`. Users can click to see them.

```kotlin
// example: folding
import com.intellij.execution.ConsoleFolding
import com.intellij.openapi.project.Project

class DebugFolding : ConsoleFolding() {
    override fun shouldFoldLine(project: Project, line: String) = line.startsWith("DEBUG")
    override fun shouldBeAttachedToThePreviousLine() = false
    override fun getPlaceholderText(project: Project, lines: List<String>) = "<${lines.size} debug lines>"
}

ConsoleFolding.EP_NAME.point.registerExtension(DebugFolding(), pluginDisposable)
```


## Programs started by users

Shows a message when a program which was running for more than 30 seconds ends, or when it prints `OutOfMemoryError`.

```kotlin
// example: listener
import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutionManager
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.util.Key
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.show

class OutputWatcher(private val name: String) : ProcessListener {
    private val startedAt = System.currentTimeMillis()
    private val line = StringBuilder()

    // The text can be a part of a line or several lines.
    override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
        if (outputType == ProcessOutputTypes.SYSTEM) return // E.g. the command line.
        line.append(event.text)
        while (true) {
            val end = line.indexOf("\n").takeIf { it >= 0 } ?: return
            onLine(line.substring(0, end))
            line.delete(0, end + 1)
        }
    }

    private fun onLine(text: String) {
        if ("OutOfMemoryError" in text) show("$name is out of memory")
    }

    override fun processTerminated(event: ProcessEvent) {
        val seconds = (System.currentTimeMillis() - startedAt) / 1000
        if (seconds >= 30) show("$name finished after $seconds seconds with exit code ${event.exitCode}")
    }
}

registerProjectOpenListener(pluginDisposable) { project ->
    val disposable = newDisposable().registerParent(pluginDisposable, project)
    project.messageBus.connect(disposable).subscribe(ExecutionManager.EXECUTION_TOPIC, object : ExecutionListener {
        override fun processStarting(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) {
            handler.addProcessListener(OutputWatcher(env.runProfile.name), disposable)
        }
    })
}
```

- Use `processStarting` to add the listener. In `processStarted` the first lines might be already printed.
- It works for run configurations, but not for commands in the terminal or consoles opened by plugins with `RunContentExecutor`.
- Listeners are called on background threads, and reading the output waits for them. Do slow work somewhere else.

To start a run configuration from a plugin (see also [Run configurations](RunConfigurations.md)):

```kotlin
val configuration = RunManager.getInstance(project).findConfigurationByName("My Tests") ?: return
ProgramRunnerUtil.executeConfiguration(configuration, DefaultRunExecutor.getRunExecutorInstance())
```


## Steps in the Build tool window

Good for work with several steps, or which finds problems in files. Clicking on an error opens the file.
This example finds `TODO` in the `docs` folder.

```kotlin
// example: build
import com.intellij.build.BuildViewManager
import com.intellij.build.DefaultBuildDescriptor
import com.intellij.build.FilePosition
import com.intellij.build.events.MessageEvent
import com.intellij.build.progress.BuildProgressDescriptor
import com.intellij.execution.process.ProcessOutputType
import com.intellij.util.ThreeState
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import java.io.File

registerAction(id = "Check Docs") { event ->
    val project = event.project ?: return@registerAction
    val projectPath = project.basePath ?: return@registerAction

    runBackgroundTask("Checking docs") {
        val descriptor = DefaultBuildDescriptor(Any(), "Check docs", projectPath, System.currentTimeMillis())
        descriptor.isActivateToolWindowWhenAdded = true
        descriptor.isNavigateToError = ThreeState.NO // By default, opens the first error in the editor.
        val build = BuildViewManager.createBuildProgress(project).start(object : BuildProgressDescriptor {
            override fun getTitle() = descriptor.title
            override fun getBuildDescriptor() = descriptor
        })
        var hasErrors = false
        File(projectPath, "docs").listFiles().orEmpty().filter { it.extension == "md" }.sorted().forEach { file ->
            val step = build.startChildProgress(file.name)
            step.output("Checking $file\n", ProcessOutputType.STDOUT)
            val errors = file.readLines().withIndex().filter { (_, line) -> "TODO" in line }
            errors.forEach { (i, line) ->
                step.fileMessage("Unfinished text", line, MessageEvent.Kind.ERROR, FilePosition(file, i, line.indexOf("TODO")))
            }
            if (errors.isEmpty()) step.finish() else step.fail()
            hasErrors = hasErrors || errors.isNotEmpty()
        }
        if (hasErrors) build.fail() else build.finish()
    }
}
```

- Lines and columns in `FilePosition` start from 0.
- **Errors don't make the step fail.** Call `fail()` for the step and the build, otherwise they are shown as finished.
  There are also `MessageEvent.Kind.WARNING` and `INFO`.
- **Always call `finish()`, `fail()` or `cancel()`** for the build and each step, otherwise they stay "running".
- `BuildProgress` is an experimental API.


## Results as a tree of tests

Any program can show its results as tests if it prints
[TeamCity messages](https://www.jetbrains.com/help/teamcity/service-messages.html).
This example checks which tools are installed.

```kotlin
// example: tests
// depends-on-plugin com.intellij.platform.testRunner
import com.intellij.execution.Executor
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.ui.RunContentManager
import com.intellij.icons.AllIcons
import com.intellij.openapi.util.Disposer
import liveplugin.registerAction
import liveplugin.runBackgroundTask

// Can be any program which prints these messages.
val script = """
    echo "##teamcity[testSuiteStarted name='Tools']"
    for tool in git java no-such-tool; do
        echo "##teamcity[testStarted name='${'$'}tool']"
        command -v ${'$'}tool || echo "##teamcity[testFailed name='${'$'}tool' message='Not installed']"
        echo "##teamcity[testFinished name='${'$'}tool' duration='10']"
    done
    echo "##teamcity[testSuiteFinished name='Tools']"
""".trimIndent()

class ToolsProfile : RunProfile {
    override fun getName() = "Check Tools"
    override fun getIcon() = AllIcons.Nodes.Plugin
    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState? = null
}

registerAction(id = "Check Tools") { event ->
    val project = event.project ?: return@registerAction
    runBackgroundTask("Starting") {
        KillableColoredProcessHandler(GeneralCommandLine("sh", "-c", script))
    }.thenAccept { process ->
        val executor = DefaultRunExecutor.getRunExecutorInstance()
        val properties = SMTRunnerConsoleProperties(project, ToolsProfile(), "Check Tools", executor)
        val console = SMTestRunnerConnectionUtil.createAndAttachConsole("Check Tools", process, properties)
        val descriptor = RunContentDescriptor(console, process, console.component, "Check Tools")
        Disposer.register(descriptor, console)
        RunContentManager.getInstance(project).showRunContent(executor, descriptor)
        process.startNotify()
    }
}
```

- Each message must be on its own line. In values, escape `'`, `|`, `[`, `]` and line breaks with `|`, e.g. `message='can|'t run'`.
- Passed tests are hidden at first. Use `Show Passed` in the toolbar to see them.


## Terminal

Use it if the program needs a real terminal, e.g. it draws its own UI, or if users are likely to continue with other commands.

```kotlin
// example: terminal
// depends-on-plugin org.jetbrains.plugins.terminal
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import liveplugin.registerAction

registerAction(id = "Git Log in Terminal") { event ->
    val project = event.project ?: return@registerAction
    val tab = TerminalToolWindowTabsManager.getInstance(project).createTabBuilder()
        .workingDirectory(project.basePath)
        .tabName("Git Log")
        .createTab()
    tab.view.createSendTextBuilder().shouldExecute().send("git --no-pager log --oneline -5")
}
```

- Without `shouldExecute()`, the command is only typed, and the user can change it before running.
- Commands which show long output one page at a time wait for a key, as in other terminals. That's why there is `--no-pager`.
- **You can't easily get the result.** To use the output or the exit code, run the command [without the terminal](Commands.md).
- `shellCommand(listOf("/bin/bash"))` uses another shell.
- It's an experimental API.


## See also

- [Running commands](Commands.md), [tool windows](ToolWindows.md), [threads and slow work](Threads.md) in live plugins
- [Execution](https://plugins.jetbrains.com/docs/intellij/execution.html) in IntelliJ Platform SDK docs
