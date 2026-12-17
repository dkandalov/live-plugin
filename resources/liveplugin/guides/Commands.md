# Running commands in live plugins

How to run command line tools and scripts, and show their output in a console.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3 on macOS.


## Quick version

```kotlin
// example: quick
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.runShellCommand
import liveplugin.show
import liveplugin.showInConsole

registerAction(id = "Show Git Status") { event ->
    val project = event.project ?: return@registerAction
    val projectPath = project.basePath ?: return@registerAction
    runBackgroundTask("Running git status") {
        val result = runShellCommand("git", "-C", projectPath, "status")
        if (result.exitCode == 0) project.showInConsole(result.stdout, "Git Status")
        else show("Git failed: ${result.stderr}")
    }
}
```


## What to use

| To | Use |
|---|---|
| run a command, then use its output | `runShellCommand("git", "status")` |
| run a script with pipes, variables etc. | `runShellScript("...")` |
| cancel it, set a timeout, send it some input | `CapturingProcessHandler` |
| show output while the command is running | `OSProcessHandler` and a console |

**Always run commands in background**, e.g. with `runBackgroundTask`. Otherwise, the whole IDE freezes
until the command finishes, and the IDE reports an error. See [threads and slow work](Threads.md).


## Commands and scripts

`runShellCommand` and `runShellScript` wait until the command finishes
and return `CommandResult` with `exitCode`, `stdout` and `stderr`.

- **Each argument is a separate string.** `runShellCommand("git status")` fails because there is no program called `git status`.
- Despite its name, `runShellCommand` doesn't use a shell. Pipes, `*`, `~` and `$HOME` are passed to the command as they are.
  For these, use `runShellScript`.
- If the program doesn't exist, they throw an exception. If the command fails, they **don't**, so check `exitCode`.
- `stdout` usually ends with a line break. Use `stdout.trim()` to get a single value.
- The working directory is the home directory, not the project. Use an option like `git -C path`, or `cd` in the script.
- `PATH` and other variables are the same as in your terminal. With plain `ProcessBuilder` they often aren't,
  e.g. if the IDE was started from the Dock on macOS, and tools like `brew` can't be found.
- Commands which wait for input never finish. Use options like `--yes` or `--no-edit`,
  or send the input as in the [example](#send-text-to-a-command) below.

About scripts:

- Without `#!` in the first line, the script is run by `sh`. For others, start with e.g. `#!/bin/zsh` or `#!/usr/bin/env python3`.
  There must be nothing before `#!`, so use `trimIndent()` and don't start with an empty line.
- Aliases and functions from your shell settings aren't available.
- The script continues after a failed command, and the exit code is the one of the last command. Add `set -e` to stop at the first error.
- In Kotlin strings, write `\$name` for variables of the script (`${'$'}name` in `"""` strings).
- Don't insert paths or user's text into a script. Spaces and quotes in them will break it or run something unexpected.
  Pass them as arguments, as in the [example](#script-with-arguments) below.


## Cancel and timeout

`runShellCommand` can't be cancelled: if the user cancels the background task, the command still runs to the end.
For slow commands, use `CapturingProcessHandler`:

```kotlin
val command = GeneralCommandLine("git", "fetch")
    .withWorkDirectory(project.basePath)
    .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
val output = CapturingProcessHandler(command).runProcessWithProgressIndicator(indicator, 60_000)
when {
    output.isCancelled -> return@runBackgroundTask
    output.isTimeout   -> show("Too slow")
    output.exitCode != 0 -> show(output.stderr)
}
```

- `indicator` is the parameter of `runBackgroundTask("...") { indicator -> ... }`. The timeout is in milliseconds.
- `GeneralCommandLine` also has `withEnvironment("NAME", "value")` and `withInput(file)`.


## Console

`project.showInConsole(text, title)` opens a new tab in the `Run` tool window and returns a `ConsoleView`.

- To add text later, use `console.print("text\n", ConsoleViewContentType.NORMAL_OUTPUT)`, from any thread.
  `ERROR_OUTPUT` is red, `SYSTEM_OUTPUT` is for your own messages.
- Each call opens a new tab. To use the same one again, keep the `ConsoleView` and call `clear()`.
- For short results, a notification or a popup is better, see [messages and input](Messages.md).
- For links, `Stop` and `Rerun` buttons, trees of results and the terminal, see [output, processes and terminal](Output.md).


## If the command uses or changes files

- The command doesn't see unsaved changes. Save them before starting it, on EDT:
  `FileDocumentManager.getInstance().saveAllDocuments()`. Code in actions is already on EDT.
- The IDE doesn't see changed files immediately. After the command, call `VfsUtil.markDirtyAndRefresh(true, true, true, folder)`.

See also [changing code and files](Editing.md).


## Examples

### Script with arguments

Shows the files with most `TODO`s. The path is passed as an argument (`$1` in the script), so it can have spaces and quotes.

```kotlin
// example: args
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.runShellCommand
import liveplugin.showInConsole

val script = """
    cd "${'$'}1" || exit 1
    git grep -c TODO | sort -t: -k2 -nr | head -20
""".trimIndent()

registerAction(id = "Files with Most TODOs") { event ->
    val project = event.project ?: return@registerAction
    val projectPath = project.basePath ?: return@registerAction
    runBackgroundTask("Searching for TODOs") {
        val result = runShellCommand("sh", "-c", script, "sh", projectPath) // The second "sh" is $0.
        project.showInConsole(result.stdout + result.stderr, "TODOs")
    }
}
```

### Send text to a command

Formats selected JSON with Python. It can be cancelled, and stops after 10 seconds.

```kotlin
// example: input
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.util.TextRange
import liveplugin.*
import java.io.File

registerAction(id = "Format Selected JSON") { event ->
    val project = event.project ?: return@registerAction
    val editor = event.editor ?: return@registerAction
    val document = editor.document
    val selection = TextRange(editor.selectionModel.selectionStart, editor.selectionModel.selectionEnd)
    val changesBefore = document.modificationStamp
    val inputFile = File.createTempFile("format-json", ".json")
    inputFile.writeText(document.getText(selection))

    runBackgroundTask("Formatting JSON") { indicator ->
        try {
            val command = GeneralCommandLine("python3", "-m", "json.tool", "--no-ensure-ascii")
                .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
                .withInput(inputFile)
            CapturingProcessHandler(command).runProcessWithProgressIndicator(indicator, 10_000)
        } finally {
            inputFile.delete()
        }
    }.thenAccept { output ->
        when {
            output.isTimeout     -> show("Formatting is too slow")
            output.exitCode != 0 -> show("Failed to format JSON: ${output.stderr}")
            document.modificationStamp != changesBefore -> show("The text has changed, please try again")
            else -> document.executeCommand(project, "Format Selected JSON") {
                replaceString(selection.startOffset, selection.endOffset, output.stdout.trim())
            }
        }
    }
}
```

### Show output while the command is running

Closing the console tab or unloading the plugin stops the command.

```kotlin
// example: stream
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ColoredProcessHandler
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.showInConsole
import liveplugin.whenDisposed

registerAction(id = "Ping Localhost") { event ->
    val project = event.project ?: return@registerAction
    val console = project.showInConsole("", "Ping")

    runBackgroundTask("Starting ping") {
        val command = GeneralCommandLine("ping", "127.0.0.1")
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
        ColoredProcessHandler(command)
    }.thenAccept { process ->
        console.whenDisposed { process.destroyProcess() } // When the tab is closed.
        pluginDisposable.whenDisposed { process.destroyProcess() }
        console.attachToProcess(process)
        process.startNotify() // Call it after attaching, otherwise the console might miss the first lines.
    }
}
```

`ColoredProcessHandler` is an `OSProcessHandler` which also shows colors.
Many tools only use colors in a terminal, so they might need an option like `--color=always`.


## See also

- [Threads and slow work](Threads.md), [messages and input](Messages.md), [tool windows](ToolWindows.md) in live plugins
- [Run configurations](RunConfigurations.md) in live plugins
- [Execution](https://plugins.jetbrains.com/docs/intellij/execution.html) in IntelliJ Platform SDK docs
