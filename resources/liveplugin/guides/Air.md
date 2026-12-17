# Extending the Air chat in live plugins

Air (`com.intellij.air`) is the JetBrains plugin for working with AI agents (Claude, Codex, Junie, etc.) in the IDE.
This guide is about adding your own things to its chat: blocks in answers, actions, context for prompts and tools for agents.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3 with Air 263.8311.230.

**This API isn't public.** Most of it is marked as internal and can change in any update of Air.
There are no published sources, so this guide is based on decompiled code, see [how to find more](#how-to-find-more).


## Quick version

Shows a code block with the language `bars` as progress bars instead of code:

```kotlin
// example: bars
// depends-on-plugin com.intellij.air
import com.intellij.air.frontend.session.ui.AgentSessionMarkdownCodeFenceRenderContext
import com.intellij.air.frontend.session.ui.AgentSessionMarkdownCodeFenceRenderer
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.util.ui.FormBuilder
import javax.swing.JComponent
import javax.swing.JProgressBar

class BarsRenderer : AgentSessionMarkdownCodeFenceRenderer {
    override fun render(context: AgentSessionMarkdownCodeFenceRenderContext): JComponent? {
        // Return null to let other renderers show the block. It isn't closed while the agent is still writing it.
        if (context.infoString.trim() != "bars" || !context.isClosed) return null
        val bars = context.source.lines().mapNotNull { line ->
            val percent = line.substringAfter(":", "").trim().toIntOrNull()
            if (percent == null) null else line.substringBefore(":") to percent
        }
        if (bars.isEmpty()) return null

        val form = FormBuilder.createFormBuilder()
        bars.forEach { (name, percent) ->
            form.addLabeledComponent("$name $percent%", JProgressBar(0, 100).also { it.value = percent })
        }
        return form.panel.also { it.isOpaque = false }
    }
}

AgentSessionMarkdownCodeFenceRenderer.EP_NAME.point
    .registerExtension(BarsRenderer(), LoadingOrder.FIRST, pluginDisposable)
```

To try it, ask an agent to answer with a code block like this:

````
```bars
tests: 92
docs: 40
```
````


## What to use

All names of extension points start with `com.intellij.air.`

| To do                                           | Use                                                                              |
|-------------------------------------------------|----------------------------------------------------------------------------------|
| show a block of an answer as your own component | `ui.markdownCodeFenceRenderer`, see [the quick version](#quick-version)          |
| add a button under answers                      | action group `Air.ThreadGui.AgentResponse.Actions`, see [the example](#button-under-answers) |
| add something to the "+" menu of the prompt     | `promptManualContextSource`, see [the example](#attaching-context)               |
| add text to every prompt                        | `acpPromptSupplement`, see [the example](#text-for-every-prompt)                 |
| open a new chat with text in the prompt         | `AgentPromptGlobalPaletteService`, see [the example](#new-chat-with-text)        |
| give agents a new tool                          | `com.intellij.mcpServer.mcpToolset`, see [the example](#tool-for-agents)         |
| add your own agent                              | `~/.jetbrains/acp.json`, see [own agents](#own-agents)                           |

There are also extension points which weren't tried for this guide:

| Extension point                        | What it seems to be for                              |
|----------------------------------------|------------------------------------------------------|
| `frontend.session.view.gui.mcpContentRenderer` | showing results of MCP tools                 |
| `promptContextContributor`             | adding context automatically when a chat is opened   |
| `promptPasteContributor`               | turning pasted content into context                  |
| `promptSuggestionSeedsContributor`     | suggested prompts for the attached context           |
| `thread.view.sessionBannerContributor` | banners in a chat                                    |
| `thread.view.transcriptChipExtension`  | turning parts of the text in messages into chips     |
| `sessionUserPromptAcceptedListener`    | getting the text of prompts after they are sent      |

And action groups: `Air.Prompt.Composer.LeftActions` (next to the prompt), `Air.ThreadGui.Message.Actions`,
`Air.ThreadGui.CodeFence.Actions`, `Air.ThreadGui.Plan.Actions`, `AgentThreads.TreePopup` (list of sessions).


## Examples

### Button under answers

Saves the answer to a scratch file.

```kotlin
// example: save
import com.intellij.icons.AllIcons
import com.intellij.ide.scratch.ScratchRootType
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.PlainTextLanguage
import liveplugin.registerAction

// The class of this value is internal in Air, so it can only be used with reflection.
val copyKey = DataKey.create<Any>("Air.ThreadGui.CopyToClipboard")

fun answerText(event: AnActionEvent): String? {
    val content = event.getData(copyKey)?.let { it.javaClass.getMethod("getContent").invoke(it) } ?: return null
    return content.javaClass.getMethod("getText").invoke(content) as String?
}

class SaveAnswerAction : AnAction("Save Answer to Scratch", "Open the answer in a scratch file", AllIcons.Actions.MenuSaveall) {
    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val text = answerText(event) ?: return
        val file = ScratchRootType.getInstance().createScratchFile(project, "answer.md", PlainTextLanguage.INSTANCE, text) ?: return
        FileEditorManager.getInstance(project).openFile(file, true)
    }
}

registerAction(id = "Save Answer to Scratch", actionGroupId = "Air.ThreadGui.AgentResponse.Actions", action = SaveAnswerAction())
```

### Attaching context

Adds "Open Files" to the "+" menu of the prompt. It attaches the list of files which are open in editor tabs.
There are two parts. The source creates an item, the renderer makes text for the agent from it.

```kotlin
// example: context
// depends-on-plugin com.intellij.air
import com.intellij.air.frontend.prompt.api.AgentPromptChipRender
import com.intellij.air.frontend.prompt.api.AgentPromptChipRenderInput
import com.intellij.air.frontend.prompt.api.AgentPromptContextItem
import com.intellij.air.frontend.prompt.api.AgentPromptContextRendererBridge
import com.intellij.air.frontend.prompt.api.AgentPromptEnvelopeRenderInput
import com.intellij.air.frontend.prompt.api.AgentPromptManualContextPickerRequest
import com.intellij.air.frontend.prompt.api.AgentPromptManualContextSourceBridge
import com.intellij.icons.AllIcons
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileEditorManager

val openFilesId = "my.open.files"

class OpenFilesSource : AgentPromptManualContextSourceBridge {
    override val sourceId = openFilesId
    override fun getDisplayName() = "Open Files"
    override fun getDisplayIcon() = AllIcons.Actions.ListFiles

    override fun showPicker(request: AgentPromptManualContextPickerRequest) {
        val files = FileEditorManager.getInstance(request.hostProject).openFiles.filter { it.isInLocalFileSystem }
        if (files.isEmpty()) {
            request.onError("No open files")
        } else {
            request.onSelected(AgentPromptContextItem(
                rendererId = openFilesId,
                title = "Open files",
                body = files.joinToString("\n") { it.path },
                source = openFilesId
            ))
        }
    }
}

class OpenFilesRenderer : AgentPromptContextRendererBridge {
    override val rendererId = openFilesId
    // Text for the agent.
    override fun renderEnvelope(input: AgentPromptEnvelopeRenderInput) = "Files open in the IDE:\n${input.item.body}"
    // What is shown in the prompt.
    override fun renderChip(input: AgentPromptChipRenderInput) = AgentPromptChipRender(text = "Open files", icon = AllIcons.Actions.ListFiles)
}

ExtensionPointName<AgentPromptContextRendererBridge>("com.intellij.air.promptContextRenderer").point
    .registerExtension(OpenFilesRenderer(), pluginDisposable)
ExtensionPointName<AgentPromptManualContextSourceBridge>("com.intellij.air.promptManualContextSource").point
    .registerExtension(OpenFilesSource(), pluginDisposable)
```

### Text for every prompt

Adds an instruction to each prompt. **It isn't shown in the chat**, so it's easy to forget about it.

```kotlin
// example: supplement
// depends-on-plugin com.intellij.air
import com.intellij.air.acp.api.AcpPromptSupplement
import com.intellij.air.acp.api.AcpPromptSupplementContext

class SimpleEnglish : AcpPromptSupplement {
    // Return null to add nothing, e.g. depending on `context.projectPath` or `context.deliveredText`.
    override fun supplement(context: AcpPromptSupplementContext) = "Answer in simple English."
}

AcpPromptSupplement.EP_NAME.point.registerExtension(SimpleEnglish(), pluginDisposable)
```

### New chat with text

Opens the window for a new chat with a question about the selected code. Air attaches the file and the selection itself.
Nothing is sent until you press Enter.

```kotlin
// example: ask
// depends-on-plugin com.intellij.air
import com.intellij.air.frontend.prompt.api.AgentPromptGlobalPaletteService
import com.intellij.openapi.components.service
import liveplugin.registerAction

registerAction(id = "Ask Air Why", actionGroupId = "EditorPopupMenu") { event ->
    service<AgentPromptGlobalPaletteService>().open(event.dataContext, "Why is this code needed?", event.place)
}
```

### Tool for agents

Air connects agents to the MCP server of the IDE, so tools added to this server can be used in the chat.

```kotlin
// example: tool
// depends-on-plugin com.intellij.mcpServer
import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.ProjectManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SelectionToolset : McpToolset {
    // Without this, agents only see the `execute_tool` tool, which can run the others by name.
    override fun alwaysIncluded() = true

    @McpTool
    @McpDescription("Returns the text which is selected in editors of the IDE.")
    suspend fun get_selected_text(): String = withContext(Dispatchers.EDT) {
        // Not `selectedTextEditor`, because the chat can be in the selected tab.
        ProjectManager.getInstance().openProjects
            .flatMap { FileEditorManager.getInstance(it).allEditors.filterIsInstance<TextEditor>() }
            .mapNotNull { it.editor.selectionModel.selectedText }
            .joinToString("\n\n")
            .ifEmpty { "Nothing is selected" }
    }
}

ExtensionPointName<McpToolset>("com.intellij.mcpServer.mcpToolset").point
    .registerExtension(SelectionToolset(), pluginDisposable)
```


## Own agents

Air talks to agents using [Agent Client Protocol](https://agentclientprotocol.com): JSON messages over stdin and stdout.
Any program which supports it can be added to `~/.jetbrains/acp.json`:

```json
{"agent_servers": {"my-agent": {"command": "/usr/bin/python3", "args": ["/path/to/agent.py"], "env": {}}}}
```

This is also useful for testing plugins. A small script which always sends the same answer lets you check how the chat looks
without using a real agent. It has to answer `initialize`, `session/new` and `session/prompt`.
Each `session/new` needs a new `sessionId`: if the id was used before, even before a restart of the IDE, the chat stays empty.


## Good to know

- All extension points from this guide can be used without restarting the IDE, and the extensions are removed when the plugin is unloaded.
- The examples were run with a small test agent, not with Claude, Codex or Junie.
  `acpPromptSupplement` is for agents which use Agent Client Protocol, so check that it works for the agent you use.
- `depends-on-plugin com.intellij.air` is enough to use classes from all modules of Air.
  Without it, Air's classes aren't found. Action groups can be used without it.
- An extension point can be found by name, e.g. `ExtensionPointName<Type>("com.intellij.air.promptContextRenderer")`,
  if its interface doesn't have `EP_NAME`.
- Classes which are `internal` in Kotlin can't be used directly. Use reflection, like in [the example with a button](#button-under-answers).
- Text from `promptContextRenderer` is sent to the agent as a separate part after the prompt.
- The chat is an editor tab, so `FileEditorManager.selectedTextEditor` is `null` while the chat is the selected tab.
- Air has its own "light extensions" in JavaScript, which can add tool windows, actions and status bar widgets, but not parts of the chat.
  They are off by default (registry key `air.light.extensions.enabled`) and weren't tried for this guide.


## How to find more

Air is in the `plugins/air-plugin` folder of the IDE. If it was updated, the newer version is in the folder with your installed plugins.
Its extension points and actions are in `META-INF/plugin.xml` inside of `lib/air-plugin.jar`, and the code is in `lib/modules`.

To read the code, open a class in the IDE, or decompile a whole jar with the decompiler which is included in the IDE
(on macOS, `mkdir air-src` first):

```bash
IDEA="/Applications/IntelliJ IDEA.app/Contents"
"$IDEA/jbr/Contents/Home/bin/java" -cp "$IDEA/plugins/java-decompiler/lib/java-decompiler.jar" \
  org.jetbrains.java.decompiler.main.decompiler.ConsoleDecompiler -log=ERROR -dgs=1 \
  "$IDEA/plugins/air-plugin/lib/modules/intellij.air.frontend.prompt.ui.jar" air-src
```

The result is a jar with `.java` files. The decompiler is called FernFlower, its source code is in
[plugins/java-decompiler/engine](https://github.com/JetBrains/intellij-community/tree/master/plugins/java-decompiler/engine).


## See also

- [Actions](Actions.md), [Graphs](Graphs.md) and [Browser](Browser.md) for things to show in answers
- [MCP tools in the IDE](https://github.com/JetBrains/intellij-community/blob/master/plugins/mcp-server/README.md)
