---
name: live-plugin
description: "Writes and runs LivePlugin scripts which change IntelliJ IDEs (IntelliJ IDEA, PyCharm, WebStorm, etc.) while they are running: actions, shortcuts, tool windows, inspections, editor highlights, status bar widgets and other IDE features, without making a plugin project or restarting the IDE. Use it when the user asks to add or change something in their JetBrains IDE, to automate the IDE, or to try IntelliJ Platform APIs."
---

# LivePlugin

LivePlugin is an IntelliJ plugin which runs Kotlin or Groovy scripts inside the IDE process.
A script can use any IntelliJ Platform API, so it can do everything a normal plugin can do.
Use Kotlin for new plugins.

## Where plugins are

Each plugin is a folder with a `plugin.kts` file (or `plugin.groovy`). The folder name is the plugin id.

- Plugins of the user: `{{livePluginsPath}}`
- Plugins of a project: `.live-plugins` folder in the project.
  They run only if "Run Project Specific Plugins" is on in the settings of the "Live Plugins" tool window.

## A plugin

```kotlin
// depends-on-plugin com.intellij.java
import liveplugin.*

// Shows a balloon notification.
show("Hello from ${project?.name}")

// Adds an action with a shortcut to the Tools menu.
registerAction(id = "Say Hello", keyStroke = "ctrl shift H", actionGroupId = "ToolsMenu") { event ->
    show("Hello in ${event.project?.name}")
}
```

Variables available in `plugin.kts`:
- `project`: the project in which the plugin runs. It's `null` on IDE start or if there are no open projects.
- `pluginDisposable`: disposed when the plugin is unloaded or run again. Pass it to listeners and extensions,
  so that the previous version of the plugin is removed when it runs again.
- `pluginPath`: absolute path of the plugin folder.
- `isIdeStartup`: `true` if the plugin runs on IDE start.

Comments at the top of the file:
- `// depends-on-plugin <plugin id>` to use classes of another plugin, e.g. `com.intellij.java`, `org.jetbrains.kotlin`, `Git4Idea`.
- `// add-to-classpath <path>` to use a jar or a folder with classes.

Useful functions in the `liveplugin` package:
- `show(message)`, `Project.showInConsole(text, title)`
- `registerAction(...)`, `registerEditorAction(...)`, `PopupActionGroup(...)`
- `registerIdeToolWindow(...)`, `registerProjectToolWindow(...)`, `registerWidget(...)`
- `registerInspection(...)`, `registerIntention(...)`
- `runOnEdt {}`, `runLaterOnEdt {}`, `runWithReadLock {}`, `runOnEdtWithWriteLock {}`, `runBackgroundTask(...)`
- `Document.executeCommand(project, description) {}` to change code with undo
- `AnActionEvent.editor`, `.psiFile`, `.virtualFile`, `Project.currentEditor`, `Project.currentFile`
- `runShellCommand(...)`, `runShellScript(...)`
- `Disposable.whenDisposed {}`, `newDisposable()`

To check what these functions do and which parameters they have, read their source with the `read_live_plugin_skill` MCP tool,
e.g. `read_live_plugin_skill(path="liveplugin/toolwindows.kt")`. The source files are {{apiFiles}}.

## Running plugins

If the MCP tools of LivePlugin are on ("Expose LivePlugin Tools via MCP" in the settings of the "Live Plugins" tool window),
use them through the MCP server of the IDE:
- `read_live_plugin_skill` to read these instructions, guides and examples
- `list_live_plugins`, `run_live_plugin` (it unloads the previous version first), `unload_live_plugin`
- `list_ide_errors`, `read_ide_log`, `list_notifications` to see what went wrong
- `take_ide_screenshot`, `read_ide_ui`, `mouse_in_ide`, `keyboard_in_ide` to see and use the IDE
- `find_ide_actions`, `run_ide_action`

The tools may be available only through `execute_tool`, e.g. `execute_tool(command="run_live_plugin --plugin_id {{livePluginsPath}}/my-plugin")`.
Plugin ids are full paths of plugin folders as listed by `list_live_plugins`.

If there are no MCP tools, ask the user to run the plugin with the "Run Plugin" action (`ctrl/cmd+shift+L` or `alt+C, alt+E`)
in the "Live Plugins" tool window.

## How to work

- Check the API in IntelliJ source code instead of remembering it. APIs change between IDE versions.
  {{intellijSourceCode}}
- After running a plugin, check `list_ide_errors` and `read_ide_log`. Compile errors are also shown there.
- Check the result in the IDE, e.g. with `take_ide_screenshot`, and not only that there are no errors.
- Register everything with `pluginDisposable`, so that the plugin can be run many times.
- Don't block the UI thread with slow work. Change files and PSI only in write actions on the UI thread.

## Guides

Guides with tested examples. Paths are relative to this file.
If the files aren't available, read them with the `read_live_plugin_skill` MCP tool, e.g. `read_live_plugin_skill(path="guides/Actions.md")`.

{{guides}}
