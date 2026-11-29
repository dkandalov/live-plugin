@file:Suppress("FunctionName", "unused", "LocalVariableName")

package liveplugin.implementation.actions.mcp

import com.intellij.diagnostic.MessagePool
import com.intellij.idea.LoggerFactory
import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.mcpFail
import com.intellij.mcpserver.projectOrNull
import com.intellij.notification.ActionCenter
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.vfs.LocalFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import liveplugin.implementation.LivePlugin
import liveplugin.implementation.Settings
import liveplugin.implementation.pluginrunner.PluginRunner.Companion.runPluginsAndAwait
import liveplugin.implementation.pluginrunner.PluginRunner.Companion.unloadPlugins
import liveplugin.implementation.pluginrunner.RunningError
import liveplugin.implementation.pluginrunner.SetupError
import java.nio.file.Files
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

        val event = syntheticActionEvent(action)
        return withContext(Dispatchers.EDT) {
            val updateResult = ActionUtil.updateAction(action, event)
            if (updateResult is AnActionResult.Failed) {
                mcpFail("Failed to update action '$action_id': ${updateResult.cause.message ?: updateResult.cause}")
            }
            if (!event.presentation.isEnabledAndVisible) {
                return@withContext "Action '$action_id' is disabled or not visible in the current context, so it wasn't run."
            }

            when (val result = ActionUtil.performAction(action, event)) {
                is AnActionResult.Performed -> "Performed action '$action_id'"
                is AnActionResult.Ignored -> "Action '$action_id' was ignored: ${result.reason}"
                is AnActionResult.Failed -> mcpFail("Failed to perform action '$action_id': ${result.cause.message ?: result.cause}")
            }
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
    }
}

fun isValidDirectory(path: String): Boolean =
    path.isNotBlank() && LocalFileSystem.getInstance().findFileByPath(path)?.isDirectory == true
