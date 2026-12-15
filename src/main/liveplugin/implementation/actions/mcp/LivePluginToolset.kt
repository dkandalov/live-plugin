// AI content: slop
@file:Suppress("FunctionName", "unused", "LocalVariableName")

package liveplugin.implementation.actions.mcp

import com.intellij.diagnostic.MessagePool
import com.intellij.ide.DataManager
import com.intellij.idea.LoggerFactory
import com.intellij.mcpserver.McpToolCallResult
import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.mcpFail
import com.intellij.mcpserver.projectOrNull
import com.intellij.notification.ActionCenter
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import liveplugin.implementation.LivePlugin
import liveplugin.implementation.Settings
import liveplugin.implementation.pluginrunner.PluginRunner.Companion.runPluginsAndAwait
import liveplugin.implementation.pluginrunner.PluginRunner.Companion.unloadPlugins
import liveplugin.implementation.pluginrunner.RunningError
import liveplugin.implementation.pluginrunner.SetupError
import java.awt.GraphicsEnvironment
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.nio.file.Files
import javax.swing.KeyStroke
import kotlin.io.path.exists

class LivePluginToolset : McpToolset {
    override fun isEnabled(): Boolean = Settings.instance.mcpToolsEnabled

    @McpTool
    @McpDescription("""
        |Lists ids of LivePlugin scripts available in the 'live-plugins' folder (Settings | Tools | Live Plugins tool window).
        |Each id is the plugin's folder name. Use these ids with 'run_live_plugin' or 'unload_live_plugin'.
    """)
    fun list_live_plugins(): String {
        val ids = LivePlugin.livePluginsById().keys.sorted()
        return if (ids.isEmpty()) "No LivePlugin scripts found" else ids.joinToString("\n")
    }

    @McpTool
    @McpDescription("""
        |Runs a LivePlugin script in the current IDE process without restarting the IDE.
        |If the plugin is already running, it's unloaded first and then run again (i.e. reloaded) so that code changes take effect.
        |Use 'list_live_plugins' to find out available plugin ids.
    """)
    suspend fun run_live_plugin(
        @McpDescription("Id (folder name) of the LivePlugin script to run.")
        plugin_id: String,
    ): String {
        val pluginsById = LivePlugin.livePluginsById()
        val livePlugin = pluginsById[plugin_id] ?: mcpFail("No LivePlugin found with id '$plugin_id'. Known ids: ${pluginsById.keys.sorted()}")
        val livePlugins = listOf(livePlugin)

        val event = syntheticActionEvent()
        val errorById = withContext(Dispatchers.IO) { runPluginsAndAwait(livePlugins, event) }

        return if (errorById.isEmpty()) {
            "Successfully ran: ${livePlugins.joinToString(", ") { it.id }}"
        } else buildString {
            val succeeded = livePlugins.map { it.id } - errorById.keys
            if (succeeded.isNotEmpty()) appendLine("Successfully ran: ${succeeded.joinToString(", ")}")
            errorById.forEach { (id, error) ->
                val message = when (error) {
                    is SetupError -> error.message
                    is RunningError -> error.throwable.message ?: error.throwable.toString()
                }
                appendLine("Failed to run '$id': $message")
            }
        }.trim()
    }

    @McpTool
    @McpDescription("Unloads a currently running LivePlugin script, disposing its resources without restarting the IDE.")
    fun unload_live_plugin(
        @McpDescription("Id (folder name) of the LivePlugin script to unload.")
        plugin_id: String,
    ): String {
        val livePlugin = LivePlugin.livePluginsById()[plugin_id] ?: mcpFail("No LivePlugin found with id '$plugin_id'.")
        unloadPlugins(listOf(livePlugin))
        return "Unloaded '$plugin_id'"
    }

    @McpTool
    @McpDescription("""
        |Lists notifications shown in the IDE's 'Notifications' tool window for the current project
        |(or application-wide notifications if no project is open), most recent first.
        |'content' may contain simple HTML (e.g. links).
    """)
    suspend fun list_notifications(
        @McpDescription("Maximum number of notifications to return (default: 200)")
        limit: Int = 200,
    ): String {
        val project = currentCoroutineContext().projectOrNull
        val notifications = ActionCenter.getNotifications(project)
            .sortedByDescending { it.timestamp }
            .take(limit)

        return if (notifications.isEmpty()) "No notifications"
        else notifications.joinToString("\n\n") {
            listOfNotNull(
                "[${it.type}] ${it.groupId}${if (it.isExpired) " (expired)" else ""}",
                if (it.title.isNotEmpty()) "Title: ${it.title}" else null,
                it.subtitle?.let { subtitle -> if (subtitle.isNotBlank()) "Subtitle: $subtitle" else null },
                "Timestamp: ${it.timestamp}",
                "Content: ${it.content}"
            ).joinToString("\n")
        }
    }

    @McpTool
    @McpDescription("""
        |Lists IDE-internal fatal errors shown in the IDE's error widget/dialog (the 'Report IDE Errors' icon in the status bar).
        |These are IDE/plugin exceptions caught by the platform, not code inspection problems. Most recent first.
    """)
    @Suppress("UnstableApiUsage")
    fun list_ide_errors(
        @McpDescription("Maximum number of errors to return (default: 20)")
        limit: Int = 20,
        @McpDescription("Maximum stack trace lines per error (default: 50)")
        max_stack_trace_lines: Int = 50,
    ): String {
        val errors = MessagePool.getInstance().getFatalErrors(true, true)
            .sortedByDescending { it.date }
            .take(limit)

        return if (errors.isEmpty()) "No IDE errors"
        else errors.joinToString("\n\n") {
            val stackTraceLines = it.throwableText.lineSequence().take(max_stack_trace_lines).toList()
            val stackTrace = stackTraceLines.joinToString("\n") +
                if (stackTraceLines.size == max_stack_trace_lines) "\n... (truncated)" else ""

            listOfNotNull(
                "Date: ${it.date}${if (it.isRead) " (read)" else ""}${if (it.isSubmitted) " (submitted)" else ""}",
                it.message?.takeIf { message -> message.isNotBlank() }?.let { message -> "Message: $message" },
                stackTrace
            ).joinToString("\n")
        }
    }

    @McpTool
    @McpDescription("Clears all IDE-internal fatal errors from the IDE's error widget/dialog.")
    @Suppress("UnstableApiUsage")
    fun clear_ide_errors(): String {
        val count = MessagePool.getInstance().getFatalErrors(true, true).size
        MessagePool.getInstance().clearErrors()
        return "Cleared $count IDE error(s)"
    }

    @McpTool
    @McpDescription("""
        |Reads the tail of the IDE's main log file (idea.log, same file as 'Help | Show Log in Finder').
        |Only the current log file is read, not rotated backups (idea.log.1, etc.).
    """)
    fun read_ide_log(
        @McpDescription("Case-insensitive substring to filter lines by. When set, returns the last matching lines from anywhere in the file, not just its tail.")
        filter: String? = null,
        @McpDescription("Maximum number of lines to return, from the end of the file (default: $DEFAULT_LOG_TAIL_LINES, max: $MAX_LOG_TAIL_LINES)")
        tail_lines: Int = DEFAULT_LOG_TAIL_LINES,
    ): String {
        val normalizedTailLines = tail_lines.coerceIn(1, MAX_LOG_TAIL_LINES)
        val logFile = LoggerFactory.getLogFilePath()
        if (!logFile.exists()) mcpFail("Log file not found: $logFile")

        val lastLines = ArrayDeque<String>(normalizedTailLines)
        Files.newBufferedReader(logFile).useLines { lines ->
            lines.forEach { line ->
                if (filter == null || line.contains(filter, ignoreCase = true)) {
                    if (lastLines.size == normalizedTailLines) lastLines.removeFirst()
                    lastLines.addLast(line.take(MAX_LOG_LINE_LENGTH))
                }
            }
        }

        return if (lastLines.isEmpty()) "No matching lines in $logFile" else lastLines.joinToString("\n")
    }

    @McpTool
    @McpDescription(
        """
        |Describes where to find a local checkout of the IntelliJ Platform source code and how to use it
        |to look up APIs (extension points, interfaces, default implementations, etc.) when writing LivePlugin scripts
        |or other plugin code. Call this tool first before guessing API signatures.
        |If no checkout is configured yet, returns instructions for cloning one and setting its path.
    """
    )
    fun get_intellij_source_code_path(): String {
        val path = Settings.instance.intellijSourceCodePath

        return if (isValidDirectory(Settings.instance.intellijSourceCodePath))
            """
                |IntelliJ Platform source code is available at: $path
                |This path points to a local git clone of https://github.com/JetBrains/intellij-community, so standard file search
                |and grep tools work directly against it.
                |
                |Use it to look up exact API signatures, extension point declarations (plugin.xml files), default implementations,
                |and Javadoc/KDoc comments instead of guessing them. For example:
                |- Search for an extension point by its qualified name (e.g. 'com.intellij.someExtensionPoint') across '*.xml' files
                |  to find where it's declared and what interface/class it expects.
                |- Search for a class or interface name to find its source file, see its full API, and read usage examples
                |  in other plugins within the same checkout.
                |- Search for a string like a notification group id or action id to see how existing plugins use a particular API.
            """.trimMargin()
        else
            """
                |No local checkout of IntelliJ Platform (intellij-community) source code is configured.
                |
                |To set it up:
                |1. Ask the user where they want to clone the repository to (e.g. a path next to their other projects).
                |2. Clone it there (a shallow clone is enough for source lookups):
                |   git clone --depth 1 https://github.com/JetBrains/intellij-community.git <chosen-path>
                |3. In the IDE, open the 'Live Plugins' tool window, click the toolbar's Settings dropdown,
                |   and select 'Set IntelliJ Source Code Path for MCP…', then point it at the cloned directory.
                |4. Call this tool again to get usage instructions.
            """.trimMargin()
    }

    @McpTool
    @McpDescription("""
        |Runs an IDE action by its registered action id via ActionManager - the same mechanism used by menu items,
        |toolbar buttons, and keyboard shortcuts (e.g. 'SaveAll', 'Undo', 'Redo', 'ActivateProjectToolWindow').
        |It runs in the context of the focused UI component (e.g. the one clicked with 'mouse_in_ide') or the selected editor,
        |so for example 'Delete' action applies to what is selected there. The component is included in the result.
        |The action's own 'update' logic still applies: if it's disabled or not visible in the current context, it's not run.
        |Action groups (e.g. menus) are not supported and will fail.
        |Use 'find_ide_actions' to look up an action id by its display text.
    """)
    suspend fun run_ide_action(
        @McpDescription("Action id as registered with ActionManager, e.g. 'SaveAll', 'Undo', 'Redo'.")
        action_id: String,
    ): String {
        val action = ActionManager.getInstance().getAction(action_id) ?: mcpFail("No action found with id '$action_id'")
        if (action is ActionGroup) mcpFail("Action '$action_id' is an action group (e.g. a menu) and can't be run directly.")

        val project = currentCoroutineContext().projectOrNull
        val component = if (project == null || GraphicsEnvironment.isHeadless()) null else withIdeInput { it.actionContext(project) }
        val projectOnlyEvent = syntheticActionEvent(action)

        // Don't wait for the action forever because it can open a modal dialog.
        val result = CompletableDeferred<Result<String>>()
        val modality = if (component == null) ModalityState.nonModal() else ModalityState.stateForComponent(component)
        ApplicationManager.getApplication().invokeLater({
            result.complete(runCatching {
                val event = if (component == null) projectOnlyEvent
                else AnActionEvent.createEvent(action, DataManager.getInstance().getDataContext(component), null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null)
                updateAndPerform(action, action_id, event) + if (component == null) "" else " Context: ${describe(component)}."
            })
        }, modality)
        return withTimeoutOrNull(ACTION_TIMEOUT_MILLIS) { result.await() }?.getOrThrow()
            ?: "Action '$action_id' is still running, maybe because it opened a dialog. Use 'take_ide_screenshot' to check."
    }

    private fun updateAndPerform(action: AnAction, actionId: String, event: AnActionEvent): String {
        val updateResult = ActionUtil.updateAction(action, event)
        if (updateResult is AnActionResult.Failed) {
            mcpFail("Failed to update action '$actionId': ${updateResult.cause.message ?: updateResult.cause}")
        }
        if (!event.presentation.isEnabledAndVisible) {
            return "Action '$actionId' is disabled or not visible in the current context, so it wasn't run."
        }
        return when (val result = ActionUtil.performAction(action, event)) {
            is AnActionResult.Performed -> "Performed action '$actionId'."
            is AnActionResult.Ignored -> "Action '$actionId' was ignored: ${result.reason}."
            is AnActionResult.Failed -> mcpFail("Failed to perform action '$actionId': ${result.cause.message ?: result.cause}")
        }
    }

    @McpTool
    @McpDescription("""
        |Finds IDE action ids whose display text (e.g. as shown in Help | Find Action) matches the given
        |case-insensitive regex. Use this to discover an action id before calling 'run_ide_action'.
        |Action groups (e.g. menus) are excluded since they can't be run directly.
    """)
    fun find_ide_actions(
        @McpDescription("Case-insensitive regex matched against each action's display text.")
        text_regex: String,
        @McpDescription("Maximum number of matches to return (default: 50)")
        limit: Int = 50,
    ): String {
        val regex = runCatching { Regex(text_regex, RegexOption.IGNORE_CASE) }
            .getOrElse { mcpFail("Invalid 'text_regex': ${it.message}") }

        val actionManager = ActionManager.getInstance()
        val matches = actionManager.getActionIdList("").mapNotNull { id ->
            val action = actionManager.getAction(id) ?: return@mapNotNull null
            if (action is ActionGroup) return@mapNotNull null
            val presentation = action.templatePresentation.clone()
            action.applyTextOverride(ActionPlaces.ACTION_SEARCH, presentation)
            val text = presentation.text ?: return@mapNotNull null
            if (regex.containsMatchIn(text)) id to text else null
        }.take(limit)

        return if (matches.isEmpty()) "No actions found with text matching '$text_regex'"
        else matches.joinToString("\n") { (id, text) -> "$id: '$text'" }
    }

    @McpTool
    @McpDescription("""
        |Takes a screenshot of the IDE window of the current project and saves it as a PNG file.
        |Returns the file path, and also the image itself if this IDE version supports images in MCP results.
        |It waits until the UI stops changing (up to ~3 seconds) and works even if the IDE is behind other windows. Use it to check how the UI looks, e.g. after running a LivePlugin script,
        |or to find where to click with 'mouse_in_ide'.
    """)
    suspend fun take_ide_screenshot(
        @McpDescription("What to capture: 'frame' for the whole IDE window with its popups, dialogs and separate windows of the project (default), 'editor' for the selected editor, or id of a visible tool window, e.g. 'Project'.")
        target: String = "frame",
        @McpDescription("Image scale (default: 1.0, min: 0.25, max: 3.0). Use 2.0 to see small details.")
        scale: Double = 1.0,
        @McpDescription("Draw numbered boxes around clickable elements and list them as text (default: false). Use the numbers as 'mark' in 'mouse_in_ide'.")
        marks: Boolean = false,
        @McpDescription("Wait up to 10 seconds until UI in the 'target' has this text (case-insensitive), e.g. because it's loaded in background. Finds the same text as 'read_ide_ui'.")
        wait_for_text: String = "",
    ): McpToolCallResult {
        val project = currentCoroutineContext().projectOrNull ?: mcpFail("No open project to take a screenshot of.")
        val normalizedScale = scale.coerceIn(0.25, 3.0)
        val notes = StringBuilder()
        if (wait_for_text.isNotEmpty() && !waitForText(project, target, wait_for_text)) {
            notes.append("\nText '$wait_for_text' didn't appear in 10 seconds.")
        }
        if (!waitUntilStable { onEdtWithFrame { takeIdeScreenshot(project, target, scale = 1.0).image } }) {
            notes.append("\nThe UI was still changing when the screenshot was taken.")
        }
        val (image, uiMarks) = onEdtWithFrame { frame ->
            val screenshot = takeIdeScreenshot(project, target, normalizedScale)
            val uiMarks = if (marks) findMarks(notBlockedWindows(frame)).filter { screenshot.area.contains(it.center) } else emptyList()
            val mapping = ScreenshotMapping(screenshot.area, normalizedScale, uiMarks)
            IdeInput.of(frame).mapping = mapping
            drawMarks(screenshot.image, mapping)
            Pair(screenshot.image, uiMarks)
        }
        val description = uiMarks.withIndex().joinToString("") { (i, mark) -> "\n${i + 1}: $mark" }
        return withContext(Dispatchers.IO) { screenshotResult(image, "$notes$description") }
    }

    private suspend fun waitForText(project: Project, target: String, text: String): Boolean =
        withTimeoutOrNull(WAIT_FOR_TEXT_MILLIS) {
            while (onEdtWithFrame { findIdeComponents(project, target).none { c -> uiTextOf(c).any { it.contains(text, ignoreCase = true) } } }) {
                delay(200)
            }
            true
        } ?: false

    @McpTool
    @McpDescription("""
        |Reads UI of the current project window as text: trees, lists, tables, labels, buttons, text fields and consoles.
        |Unlike 'take_ide_screenshot', it includes everything that is scrolled out of view, e.g. rows of 'Project' tool window.
        |Doesn't include children of collapsed tree nodes, content of files open in editors and custom-painted components.
    """)
    suspend fun read_ide_ui(
        @McpDescription("What to read: 'frame' for the whole IDE window with its popups, dialogs and separate windows of the project (default), 'editor' for the selected editor, or id of a visible tool window, e.g. 'Project'.")
        target: String = "frame",
        @McpDescription("Maximum number of rows in each tree, list, table and console (default: 100).")
        max_rows: Int = 100,
        @McpDescription("Maximum number of characters to return (default: 20000).")
        max_chars: Int = 20_000,
        @McpDescription("Wait up to 10 seconds until UI in the 'target' has this text (case-insensitive), e.g. because a window is still opening. It's also found in rows beyond 'max_rows'.")
        wait_for_text: String = "",
    ): String {
        val project = currentCoroutineContext().projectOrNull ?: mcpFail("No open project to read UI of.")
        val note = if (wait_for_text.isEmpty() || waitForText(project, target, wait_for_text)) "" else "Text '$wait_for_text' didn't appear in 10 seconds.\n"
        val text = onEdtWithFrame {
            findIdeComponents(project, target).asSequence()
                .flatMap { uiTextOf(it, max_rows.coerceAtLeast(1)) }
                .joinWithLimit(max_chars.coerceAtLeast(1))
        }
        return note + text.ifEmpty { "No text in '$target'. Use 'take_ide_screenshot' to see it." }
    }

    @McpTool
    @McpDescription("""
        |Clicks, hovers or scrolls in the IDE window at the position from the last screenshot taken with 'take_ide_screenshot'.
        |Specify either 'mark' (number of an element, more reliable) or 'x' and 'y' (pixels of the screenshot image).
        |The mark of a table row is in the middle of the row, use 'x' and 'y' for a particular column.
        |It doesn't move the real mouse cursor and works even if the IDE is behind other windows.
        |Returns the element at the position. Take a new screenshot to see the result.
        |Prefer 'run_ide_action' if there is an action which does the same as the click.
    """)
    suspend fun mouse_in_ide(
        @McpDescription("What to do: 'click', 'right_click', 'hover' (e.g. to see a tooltip) or 'scroll'.")
        action: String,
        @McpDescription("Number of the element in the last screenshot taken with 'marks = true'.")
        mark: Int = 0,
        @McpDescription("X coordinate in pixels of the last screenshot.")
        x: Int = -1,
        @McpDescription("Y coordinate in pixels of the last screenshot.")
        y: Int = -1,
        @McpDescription("Only for clicks: number of clicks, e.g. 2 for double-click, 3 to select all text in a text field (default: 1, max: 3).")
        count: Int = 1,
        @McpDescription("Only for 'scroll', required: number of lines (or rows in trees, lists and tables) to scroll down, or up if it's negative.")
        lines: Int = 0,
    ): String {
        if (action == "scroll" && lines == 0) mcpFail("Specify non-zero 'lines' to scroll.")
        val clicks = count.coerceIn(1, 3)
        val result = withIdeInput {
            val point = it.pointOf(x, y, mark)
            when (action) {
                "click"       -> "Clicked ${it.click(point, MouseEvent.BUTTON1, clicks)}"
                "right_click" -> "Right-clicked ${it.click(point, MouseEvent.BUTTON3, clicks)}"
                "hover"       -> "Moved the mouse over ${it.hover(point)}"
                "scroll"      -> "Scrolled ${it.scroll(point, lines)}"
                else          -> mcpFail("Unknown action '$action'. Use 'click', 'right_click', 'hover' or 'scroll'.")
            }
        }
        delay(UI_UPDATE_DELAY_MILLIS)
        return result
    }

    @McpTool
    @McpDescription("""
        |Types text and/or presses a key in the IDE component that was clicked with 'mouse_in_ide' (or got the focus after that).
        |Specify 'text', 'key' or both. If there are both, the text is typed first, e.g. to fill in a field and press enter.
        |Use separate calls if typing can open a popup (e.g. code completion), because the popup can get the key.
        |The text is inserted at the caret. To replace text in a text field, click it with 'count = 3' first.
        |In editors it works like typing on a keyboard, i.e. the IDE can add indentation, closing brackets and quotes.
        |If there is an open popup with a list (e.g. intentions), it gets the key first. The result says what got the key.
    """)
    suspend fun keyboard_in_ide(
        @McpDescription("Text to type. Line breaks are typed as the enter key.")
        text: String = "",
        @McpDescription("Key with optional modifiers in the format of Java KeyStroke, e.g. 'ENTER', 'ESCAPE', 'TAB', 'BACK_SPACE', 'DOWN', 'shift TAB', 'ctrl SPACE', 'meta A'.")
        key: String = "",
    ): String {
        if (text.isEmpty() && key.isEmpty()) mcpFail("Specify 'text', 'key' or both.")
        // Check the key before typing, so that the text is not typed if the key is wrong.
        val keyStroke = if (key.isEmpty()) null
            else KeyStroke.getKeyStroke(key)?.takeIf { it.keyCode != KeyEvent.VK_UNDEFINED } ?: mcpFail("Unknown key '$key'.")

        val results = mutableListOf<String>()
        if (text.isNotEmpty()) {
            val target = withIdeInput { it.type(text) }
            delay(UI_UPDATE_DELAY_MILLIS)
            results += "Typed ${text.length} character(s) into $target"
        }
        if (keyStroke != null) {
            val receiver = withIdeInput { it.press(keyStroke) }
            delay(UI_UPDATE_DELAY_MILLIS)
            results += "Pressed '$key' in ${withIdeInput { receiver() }}"
        }
        return results.joinToString("\n")
    }

    private suspend fun <T> withIdeInput(f: (IdeInput) -> T): T = onEdtWithFrame { frame -> f(IdeInput.of(frame)) }

    /** Uses any modality, so that it's possible to take a screenshot of a modal dialog and click in it. */
    private suspend fun <T> onEdtWithFrame(f: (Window) -> T): T {
        if (GraphicsEnvironment.isHeadless()) mcpFail("There is no UI because the IDE is running in headless mode.")
        val project = currentCoroutineContext().projectOrNull ?: mcpFail("No open project.")
        return withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
            val frame = WindowManager.getInstance().getFrame(project) ?: mcpFail("No IDE frame for project '${project.name}'.")
            f(frame)
        }
    }

    private suspend fun syntheticActionEvent(action: AnAction? = null): AnActionEvent {
        val project = currentCoroutineContext().projectOrNull
        val dataContext = SimpleDataContext.builder().apply {
            if (project != null) add(CommonDataKeys.PROJECT, project)
        }.build()
        return if (action != null) AnActionEvent.createEvent(action, dataContext, null, "", ActionUiKind.NONE, null)
        else AnActionEvent.createEvent(dataContext, null, "", ActionUiKind.NONE, null)
    }

    private companion object {
        const val DEFAULT_LOG_TAIL_LINES = 200
        const val MAX_LOG_TAIL_LINES = 2000
        const val MAX_LOG_LINE_LENGTH = 2000
        const val UI_UPDATE_DELAY_MILLIS = 300L
        const val WAIT_FOR_TEXT_MILLIS = 10_000L
        const val ACTION_TIMEOUT_MILLIS = 10_000L
    }
}

fun isValidDirectory(path: String): Boolean =
    path.isNotBlank() && LocalFileSystem.getInstance().findFileByPath(path)?.isDirectory == true
