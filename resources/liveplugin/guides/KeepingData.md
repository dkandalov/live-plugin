# Keeping data and settings in live plugins

How to remember values after a plugin is run again and after the IDE is restarted.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Remembers one file in each project, and opens it later.

```kotlin
// example: quick
import com.intellij.ide.util.PropertiesComponent
import liveplugin.openInEditor
import liveplugin.registerAction
import liveplugin.show
import liveplugin.virtualFile

val key = "RememberFile.path"

registerAction(id = "Remember This File") { event ->
    val project = event.project ?: return@registerAction
    val file = event.virtualFile ?: return@registerAction
    PropertiesComponent.getInstance(project).setValue(key, file.path)
    show("Remembered ${file.name}")
}

registerAction(id = "Open Remembered File") { event ->
    val project = event.project ?: return@registerAction
    val path = PropertiesComponent.getInstance(project).getValue(key)
    if (path == null) show("There is no remembered file") else project.openInEditor(path)
}
```


## What to use

| To keep | Use | Lasts until |
|---|---|---|
| something while the plugin is running | a variable | the plugin is run again or unloaded |
| settings which rarely change | constants at the top of the script | you edit them |
| a few simple values | `PropertiesComponent` | you remove them |
| lists of objects, or data you want to see and edit | a JSON file in the plugin folder | you delete the file |
| passwords and tokens | `PasswordSafe` | you remove them |


## What is lost when the plugin is run again

Each time, the script is loaded as new classes. All its variables, including the ones in `object`s, start from scratch.
Two common ways to avoid this **don't work** in live plugins:

- **Keeping objects of your own classes somewhere in the IDE**, e.g. in `putUserData`.
  After the next run, reading them fails with `ClassCastException: class Plugin$Data cannot be cast to class Plugin$Data`,
  because the old and the new class are different, even if the code is the same.
- **Services with `@Service` and `@State`**, which are recommended for usual plugins.
  They work after the first run, then fail with the same exception until the IDE is restarted.

`putUserData` has another problem: `Key.create("name")` makes a different key each time, so the value isn't found after the next run.

Instead, save the data as text or numbers in one of the ways below, and create the objects again.


## PropertiesComponent

```kotlin
val properties = PropertiesComponent.getInstance() // For all projects
val projectProperties = PropertiesComponent.getInstance(project) // For one project

properties.setValue("MyPlugin.name", "Anna")
properties.getValue("MyPlugin.name")          // null if there is no value
properties.getValue("MyPlugin.name", "Bob")   // "Bob" if there is no value

properties.setValue("MyPlugin.size", 20, 10)  // The last parameter is the default value
properties.getInt("MyPlugin.size", 10)
properties.setValue("MyPlugin.enabled", true)
properties.getBoolean("MyPlugin.enabled")

properties.setList("MyPlugin.names", listOf("Anna", "Bob"))
properties.getList("MyPlugin.names")          // null if there is no value

properties.unsetValue("MyPlugin.name")
```

- Names are shared with the IDE and all plugins, so start them with the name of your plugin.
- Use the same default value when setting and getting. If the value is equal to the default, it isn't stored.
- Values are available immediately, but the IDE writes them to disk later, sometimes after several minutes.
  If the IDE crashes, the latest changes might be lost.
- Values of a project are in `.idea/workspace.xml`, which shouldn't be in Git. So they aren't shared with other people.
- Values for all projects are in `options/other.xml` in the IDE config folder, together with everything else.
  Don't edit it while the IDE is running. If you want to edit the data, use a JSON file instead.
- **They aren't removed with the plugin**. Use `unsetValue` if you don't need them anymore.
- Don't keep passwords there because they aren't encrypted.


## JSON file

`pluginPath` is the folder of your plugin, and the IDE includes the Gson library. See the [example](#list-of-objects) below.

- Changing files in the plugin folder doesn't recompile the plugin, except for `.kt` and `.kts` files.
- If plugins are in Git, add the data file to `.gitignore`, or keep it somewhere else.
- Gson ignores default values and null-safety of Kotlin classes. If a field isn't in the file, it's null
  even if its type isn't nullable. When you add a field to the class, make its type nullable.
- For big files, read and write them in background, see [threads and slow work](Threads.md).


## Passwords and tokens

`PasswordSafe` uses the storage chosen in `Settings → Appearance & Behavior → System Settings → Passwords`,
e.g. Keychain on macOS.

```kotlin
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe

val tokenAttributes = CredentialAttributes(generateServiceName("LivePlugin", "MyPlugin token"))

fun saveToken(token: String?) = // Null removes the token.
    PasswordSafe.instance.set(tokenAttributes, token?.let { Credentials("token", it) })

fun loadToken(): String? =
    PasswordSafe.instance.getPassword(tokenAttributes)
```

- Call both in background. The operating system might ask the user for permission, so it can take long.
- To ask for a token, use `Messages.showPasswordDialog(project, "GitHub token:", "My Plugin", null)`.
- Environment variables are fine for your own plugins. Use `EnvironmentUtil.getValue("GITHUB_TOKEN")`
  because `System.getenv` often doesn't have variables from your shell settings, e.g. if the IDE was started from the Dock on macOS.


## Examples

### Turn something on and off

Saves the previous file when you switch to another tab. The checkbox in `Find Action` is remembered.

```kotlin
// example: toggle
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.DumbAwareToggleAction
import liveplugin.document
import liveplugin.registerAction
import liveplugin.registerProjectOpenListener

val key = "SaveOnTabSwitch.enabled"
val properties = PropertiesComponent.getInstance()

registerAction(id = "Save File on Tab Switch", action = object : DumbAwareToggleAction() {
    override fun isSelected(event: AnActionEvent) = properties.getBoolean(key)
    override fun setSelected(event: AnActionEvent, state: Boolean) = properties.setValue(key, state)
    override fun getActionUpdateThread() = ActionUpdateThread.BGT
})

registerProjectOpenListener(pluginDisposable) { project ->
    project.messageBus.connect(pluginDisposable).subscribe(
        FileEditorManagerListener.FILE_EDITOR_MANAGER,
        object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) {
                if (!properties.getBoolean(key)) return
                event.oldFile?.document?.let { FileDocumentManager.getInstance().saveDocument(it) }
            }
        }
    )
}
```

### List of objects

Saves selected text as a snippet, and inserts the last one. Snippets are in `snippets.json` in the plugin folder.

```kotlin
// example: json
import com.google.gson.GsonBuilder
import liveplugin.*
import java.io.File
import java.time.LocalDateTime

data class Snippet(val text: String, val savedAt: String)

val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
val snippetsFile = File(pluginPath, "snippets.json")

fun loadSnippets(): List<Snippet> =
    if (snippetsFile.exists()) gson.fromJson(snippetsFile.readText(), Array<Snippet>::class.java).toList()
    else emptyList()

fun saveSnippets(snippets: List<Snippet>) =
    snippetsFile.writeText(gson.toJson(snippets))

registerAction(id = "Save Snippet") { event ->
    val text = event.editor?.selectionModel?.selectedText ?: return@registerAction
    saveSnippets(loadSnippets() + Snippet(text, LocalDateTime.now().toString()))
    show("Saved snippet")
}

registerAction(id = "Insert Last Snippet") { event ->
    val project = event.project ?: return@registerAction
    val editor = event.editor ?: return@registerAction
    val snippet = loadSnippets().lastOrNull() ?: return@registerAction
    editor.document.executeCommand(project, "Insert Last Snippet") {
        insertString(editor.caretModel.offset, snippet.text)
    }
}
```


## See also

- [Persisting state](https://plugins.jetbrains.com/docs/intellij/persisting-state-of-components.html) and
  [sensitive data](https://plugins.jetbrains.com/docs/intellij/persisting-sensitive-data.html) in IntelliJ Platform SDK docs
- [Listeners and cleanup](Listeners.md), [messages and input](Messages.md), [threads and slow work](Threads.md) in live plugins
