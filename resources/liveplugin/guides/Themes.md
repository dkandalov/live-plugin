# Themes and colors in live plugins

How to switch themes, change editor colors, make your own theme without building a plugin, and use colors which fit any theme.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.

There are two separate things:

- **Theme** has colors of the IDE itself: tool windows, toolbars, buttons. Use `LafManager` ("look and feel").
- **Editor color scheme** has colors of code, the caret line, the console. Use `EditorColorsManager`.

Most themes have their own color scheme, and the IDE switches to it together with the theme.


## Quick version

Switches between the default light and dark themes:

```kotlin
// example: toggle
import com.intellij.ide.ui.LafManager
import liveplugin.registerAction

registerAction(id = "Toggle Light and Dark", keyStroke = "ctrl alt shift L") {
    val manager = LafManager.getInstance()
    val isDark = manager.currentUIThemeLookAndFeel.isDark
    val theme = if (isDark) manager.defaultLightLaf else manager.defaultDarkLaf
    manager.setCurrentLookAndFeel(theme!!, false)
    manager.updateUI() // Required. Without it, some parts of the IDE keep the old colors.
}
```


## What to use

| To do                                      | Use                                                                          |
|--------------------------------------------|------------------------------------------------------------------------------|
| get the current theme                      | `LafManager.getInstance().currentUIThemeLookAndFeel`                         |
| find a theme                               | `manager.installedThemes.find { it.name == "Islands Light" }`                |
| switch the theme                           | `manager.setCurrentLookAndFeel(theme, false)` and `manager.updateUI()`       |
| switch it and keep the editor colors       | `manager.setCurrentLookAndFeel(theme, true)` and `manager.updateUI()`        |
| follow the theme of the operating system   | `manager.autodetect = true`                                                  |
| switch only the editor colors              | `EditorColorsManager.getInstance().setGlobalScheme(scheme)`                  |
| find a color scheme                        | `EditorColorsManager.getInstance().getScheme("Darcula")`                     |
| know when the theme is changed             | `LafManagerListener.TOPIC`                                                   |
| know when the editor colors are changed    | `EditorColorsManager.TOPIC`                                                  |
| use a color which fits the theme           | `JBColor(light, dark)` or `JBColor.namedColor("ToolWindow.background")`      |
| change one color of the IDE                | `UIManager.put(...)`, see [below](#one-color-of-the-ide)                     |


## Examples

### Light theme during the day

If your operating system does this already, use `LafManager.getInstance().autodetect = true` instead.

```kotlin
// example: daytime
import com.intellij.ide.ui.LafManager
import liveplugin.whenDisposed
import java.time.LocalTime
import javax.swing.Timer

fun updateTheme() {
    val manager = LafManager.getInstance()
    val isDay = LocalTime.now().hour in 8..17
    if (manager.currentUIThemeLookAndFeel.isDark != isDay) return

    val theme = if (isDay) manager.defaultLightLaf else manager.defaultDarkLaf
    manager.setCurrentLookAndFeel(theme!!, false)
    manager.updateUI()
}

updateTheme()
val timer = Timer(60_000) { updateTheme() }
timer.start()
pluginDisposable.whenDisposed { timer.stop() }
```

### Choose a color scheme with preview

Move through the list to see each scheme in the editor. Press Enter to keep it or Escape to go back.

```kotlin
// example: schemes
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.ui.SimpleListCellRenderer
import liveplugin.registerAction

registerAction(id = "Preview Color Schemes") { event ->
    val project = event.project ?: return@registerAction
    val manager = EditorColorsManager.getInstance()
    val originalScheme = manager.globalScheme

    JBPopupFactory.getInstance().createPopupChooserBuilder(manager.allSchemes.toList())
        .setTitle("Color Scheme")
        .setRenderer(SimpleListCellRenderer.create<EditorColorsScheme>("") { it.displayName })
        .setSelectedValue(originalScheme, true)
        .setItemSelectedCallback { scheme -> if (scheme != null) manager.setGlobalScheme(scheme) }
        .addListener(object : JBPopupListener {
            override fun onClosed(event: LightweightWindowEvent) {
                if (!event.isOk) manager.setGlobalScheme(originalScheme)
            }
        })
        .createPopup()
        .showCenteredInCurrentWindow(project)
}
```

### Different background in some editors

Read-only files, for example sources of libraries, have a different background, so you notice that you can't change them.

```kotlin
// example: readonly
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.ui.JBColor
import liveplugin.whenDisposed
import java.awt.Color

val readOnlyBackground = JBColor(Color(0xFFF6E5), Color(0x2B2418))

fun isReadOnly(editor: Editor) = editor.editorKind == EditorKind.MAIN_EDITOR && editor.virtualFile?.isWritable == false

fun update(editor: Editor) {
    if (isReadOnly(editor)) (editor as EditorEx).backgroundColor = readOnlyBackground
}

val factory = EditorFactory.getInstance()
factory.allEditors.forEach { update(it) }
factory.addEditorFactoryListener(object : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) = update(event.editor)
}, pluginDisposable)

pluginDisposable.whenDisposed {
    factory.allEditors.filter { isReadOnly(it) }.forEach { editor ->
        (editor as EditorEx).backgroundColor = editor.colorsScheme.defaultBackground
    }
}
```

### Your own theme

Create `my.theme.json` next to `plugin.kts`. It needs only the colors which are different from the parent theme:

```json
{
  "name": "My Theme",
  "dark": true,
  "parentTheme": "Islands Dark",
  "colors": {
    "background": "#2A1F38",
    "frame": "#3A2A4D"
  },
  "ui": {
    "MainWindow.background": "frame",
    "MainToolbar.background": "frame",
    "StatusBar.background": "frame",
    "ToolWindow.background": "background",
    "Panel.background": "background",
    "*": { "selectionBackground": "#7A4FB0" }
  }
}
```

Run the plugin to see the theme. After you change the file, run the plugin again. Unload it to go back to the previous theme.

```kotlin
// example: own
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.laf.TempUIThemeLookAndFeelInfo
import com.intellij.openapi.util.IconPathPatcher
import liveplugin.whenDisposed
import java.io.File

val manager = LafManager.getInstance()
val previousTheme = manager.currentUIThemeLookAndFeel

val theme = File(pluginPath, "my.theme.json").inputStream().use { input ->
    TempUIThemeLookAndFeelInfo.loadTempTheme(input, object : IconPathPatcher() {})
}
manager.setCurrentLookAndFeel(TempUIThemeLookAndFeelInfo(theme, previousTheme), false)
manager.updateUI()

pluginDisposable.whenDisposed {
    manager.setCurrentLookAndFeel(previousTheme, false)
    manager.updateUI()
}
```

- This is the API which the IDE uses to preview a theme while you write a theme plugin.
  It's internal, so it might change in new versions of the IDE.
- The IDE doesn't save this theme. After a restart you have the previous one until the plugin runs again.
- To find the name of a color, use `UI Inspector` or `LaF Defaults` from the internal actions of the IDE,
  or look at `*.theme.json` files in the IntelliJ source code.

### One color of the IDE

Makes the frame of the IDE red, e.g. if you work with something where mistakes are expensive:

```kotlin
// example: frame
import com.intellij.ide.ui.LafManager
import com.intellij.ui.JBColor
import liveplugin.whenDisposed
import java.awt.Color
import javax.swing.UIManager

val keys = listOf("MainWindow.background", "MainToolbar.background", "StatusBar.background")

fun setColor(color: Color?) {
    keys.forEach { UIManager.put(it, color) }
    LafManager.getInstance().updateUI()
}

setColor(JBColor(Color(0xF2C9C9), Color(0x5A2F2F)))
pluginDisposable.whenDisposed { setColor(null) } // null returns the color of the theme.
```

This changes windows of all projects. The color stays when you switch themes, until you `put` null or restart the IDE.

### Know when colors are changed

```kotlin
// example: listen
import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsManager
import liveplugin.show

var lastTheme = ""
val connection = ApplicationManager.getApplication().messageBus.connect(pluginDisposable)
connection.subscribe(LafManagerListener.TOPIC, LafManagerListener { manager ->
    val theme = manager.currentUIThemeLookAndFeel.name
    val scheme = EditorColorsManager.getInstance().globalScheme.displayName
    if ("$theme $scheme" != lastTheme) {
        lastTheme = "$theme $scheme"
        show("Theme: $theme, editor colors: $scheme")
    }
})
```

The listener is also called when only the editor colors or UI settings are changed, so compare with the previous value.


## Colors in your own UI

- **`JBColor(light, dark)`** is one object which changes its value when the theme is changed. Don't use `java.awt.Color` for UI,
  because it will be wrong in the other theme.
- **`JBColor.namedColor("List.selectionBackground", default)`** takes the color from the theme.
  The default is used if the theme doesn't have it.
- **`JBColor.isBright()`** is true if the theme is light. For the editor, use `EditorColorsManager.getInstance().isDarkEditor`,
  because you can have dark code in a light IDE.
- **`scheme.getColor(...)` and `scheme.getAttributes(...)`** have colors of code, e.g.
  `EditorColorsManager.getInstance().globalScheme.getAttributes(DefaultLanguageHighlighterColors.KEYWORD)`.
- If you convert a color to something else, e.g. HTML or an image, it doesn't change with the theme. Do it again in `LafManagerListener`.


## Good to know

- **Use the UI thread** for everything here. Actions already run on it. See [Threads](Threads.md).
- **Switching a theme takes a few hundred milliseconds** and the IDE doesn't respond during that time. Don't do it often.
- **The IDE remembers the color scheme for each theme.** If you switch to a light theme and keep the dark editor colors,
  you get the same combination the next time you choose that theme, even from the settings.
  To fix it, choose the light color scheme while that theme is on.
- **Names of color schemes can start with `_@user_`.** Use `displayName` to show or compare them.
  `getScheme("Darcula")` works without the prefix, and returns null if there is no such scheme.
- **`setGlobalScheme()` calls the listeners later**, not before it returns.
- **If `autodetect` is on**, the IDE can change your theme again when the operating system switches.
- **`editor.backgroundColor` is for one editor** and stays after the color scheme is changed. Return the old value when the plugin is unloaded.


## See also

- [Highlights, icons and hints in the editor](Highlighting.md)
- [Listeners and cleanup](Listeners.md)
- [Custom themes](https://plugins.jetbrains.com/docs/intellij/themes-getting-started.html) in IntelliJ Platform SDK docs
- `LafManagerImpl.kt` and `EditorColorsManagerImpl.kt` in the IntelliJ source code
