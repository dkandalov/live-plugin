# Embedded browser in live plugins

How to show web pages and your own HTML inside the IDE, call the IDE from JavaScript, and call JavaScript from the IDE.
The browser is Chromium. In the IntelliJ API it's called JCEF (Java Chromium Embedded Framework).
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Shows a website in a tool window:

```kotlin
// depends-on-plugin com.intellij.modules.jcef
// example: quick
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefBrowser
import liveplugin.registerProjectToolWindow

val browser = JBCefBrowser("https://kotlinlang.org/docs/home.html")
Disposer.register(pluginDisposable, browser)
registerProjectToolWindow("Kotlin Docs", browser.component)
```

- The `depends-on-plugin` line is required. Without it, the script doesn't compile.
- `Disposer.register()` closes the browser when the plugin is unloaded. Without it, the page keeps running.


## What to use

| To do                                        | Use                                                                        |
|----------------------------------------------|----------------------------------------------------------------------------|
| open a page in the usual browser             | `openInBrowser(url)` from `liveplugin`                                     |
| open a page in an editor tab                 | `project.openInIdeBrowser(url, title)` from `liveplugin`                   |
| show your HTML in an editor tab              | `HTMLEditorProvider.openEditor(project, title, Request.html(html))`        |
| show a page in a tool window, popup or dialog | `JBCefBrowser(url)` and `browser.component`                               |
| show your HTML there                         | `JBCefBrowser()` and `browser.loadHTML(html)`                              |
| call the IDE from JavaScript                 | `JBCefJSQuery`, or `jbCefQuery` in pages opened with `HTMLEditorProvider`  |
| run JavaScript and ignore the result         | `browser.runJavaScript(code)`                                              |
| run JavaScript and get the result            | `browser.executeJavaScript(code)` in a coroutine                           |
| find out that a page is loaded               | `browser.jbCefClient.addLoadHandler(...)`                                  |
| see `console.log` and JavaScript errors      | `browser.jbCefClient.addDisplayHandler(...)` or `browser.openDevtools()`   |

Only `JBCefBrowser` needs `depends-on-plugin com.intellij.modules.jcef`. The first three rows work without it.

If you only need a few labels, buttons or a table, Swing is simpler and faster. See [Tool windows](ToolWindows.md).


## Examples

### Search the web for selected text

Select some code and run the action. It opens the search results in a tool window.

```kotlin
// depends-on-plugin com.intellij.modules.jcef
// example: search
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefBrowser
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.registerProjectToolWindow
import liveplugin.show
import java.net.URLEncoder

project?.let {
    val browser = JBCefBrowser()
    Disposer.register(pluginDisposable, browser)
    val toolWindow = registerProjectToolWindow("MDN", browser.component)

    registerAction(id = "Search in MDN") { event ->
        val text = event.editor?.selectionModel?.selectedText ?: return@registerAction show("Please select some text")
        browser.loadURL("https://developer.mozilla.org/en-US/search?q=" + URLEncoder.encode(text, "UTF-8"))
        toolWindow.show()
    }
}
```

### Your own page which talks to the IDE

Shows open files as bars with the number of lines. It's updated when you switch files. Click on a file to open it.

```kotlin
// depends-on-plugin com.intellij.modules.jcef
// example: files
import com.google.gson.Gson
import com.intellij.openapi.application.invokeLater
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.util.Disposer
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefBrowserBase
import com.intellij.ui.jcef.JBCefJSQuery
import com.intellij.util.ui.UIUtil
import liveplugin.registerProjectToolWindow
import liveplugin.runWithReadLock
import java.awt.Color

data class FileInfo(val path: String, val name: String, val lines: Int, val selected: Boolean)

project?.let { project ->
    val manager = FileEditorManager.getInstance(project)
    val browser = JBCefBrowser()
    Disposer.register(pluginDisposable, browser)

    fun filesAsJson(): String {
        val selectedFile = manager.selectedEditor?.file
        val files = runWithReadLock {
            manager.openFiles.mapNotNull { file ->
                val document = FileDocumentManager.getInstance().getDocument(file) ?: return@mapNotNull null
                FileInfo(file.path, file.name, document.lineCount, file == selectedFile)
            }
        }
        return Gson().toJson(files.sortedByDescending { it.lines })
    }

    // JavaScript calls these. Create them before the browser is shown.
    val getFiles = JBCefJSQuery.create(browser as JBCefBrowserBase)
    getFiles.addHandler { JBCefJSQuery.Response(filesAsJson()) }

    val openFile = JBCefJSQuery.create(browser as JBCefBrowserBase)
    openFile.addHandler { path ->
        invokeLater {
            manager.openFiles.find { it.path == path }?.let { manager.openFile(it, true) }
        }
        null // No response.
    }

    fun css(color: Color) = ColorUtil.toHtmlColor(color)

    browser.loadHTML("""
        <html>
        <style>
            body { background: ${css(UIUtil.getPanelBackground())}; color: ${css(UIUtil.getLabelForeground())};
                   font: ${UIUtil.getLabelFont().size}px sans-serif; }
            div { margin: 4px 0; padding: 3px 6px; border-radius: 4px; white-space: nowrap; cursor: pointer; }
            .selected { font-weight: bold; }
        </style>
        <body></body>
        <script>
            function showFiles(files) {
                const max = Math.max(...files.map(it => it.lines));
                document.body.replaceChildren(...files.map(file => {
                    const bar = document.createElement('div');
                    const percent = 100 * file.lines / max;
                    bar.textContent = file.name + ' – ' + file.lines;
                    bar.className = file.selected ? 'selected' : '';
                    bar.style.background = `linear-gradient(to right, ${css(JBColor.namedColor("List.selectionBackground"))} ${'$'}{percent}%, transparent 0)`;
                    bar.onclick = () => { ${openFile.inject("file.path")} };
                    return bar;
                }));
            }
            ${getFiles.inject("''", "json => showFiles(JSON.parse(json))", "(code, message) => console.error(message)")}
        </script>
        </html>
    """)
    registerProjectToolWindow("Open Files", browser.component)

    project.messageBus.connect(pluginDisposable).subscribe(
        FileEditorManagerListener.FILE_EDITOR_MANAGER,
        object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) {
                browser.runJavaScript("showFiles(${filesAsJson()})")
            }
        }
    )
}
```

How it works:

- `query.inject("file.path")` returns JavaScript code which sends the value of the expression `file.path` to the handler.
  It's always sent as a string, so use `JSON.stringify(...)` for objects.
- To send something back, return `Response(text)` and use `inject()` with two callbacks: for success and for failure.
  `Response(null, 1, "message")` calls the second one.
- The page asks for data itself when it's loaded, so you don't need to know when that happens.
- Use `Gson` to put data into JavaScript. It escapes quotes and `</script>`.
  Use `textContent` and not `innerHTML`, so that names aren't treated as HTML.

### Page in an editor tab

This is the shortest way to show HTML, for example a report. The page can call the IDE with `window.jbCefQuery`.

```kotlin
// example: report
import com.intellij.openapi.fileEditor.impl.HTMLEditorProvider
import com.intellij.openapi.fileEditor.impl.HTMLEditorProvider.JsQueryHandler
import com.intellij.openapi.fileEditor.impl.HTMLEditorProvider.Request
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColorUtil
import com.intellij.util.ui.UIUtil
import liveplugin.document
import liveplugin.registerAction
import liveplugin.show

registerAction(id = "Show Frequent Words") { event ->
    val project = event.project ?: return@registerAction
    val text = event.document?.text ?: return@registerAction show("Please open a file")
    val words = Regex("\\w{4,}").findAll(text).groupingBy { it.value }.eachCount()
        .entries.sortedByDescending { it.value }.take(20)

    val html = """
        <html>
        <body style="color: ${ColorUtil.toHtmlColor(UIUtil.getLabelForeground())}; font-family: sans-serif">
            <h2>Frequent words</h2>
            <table>${words.joinToString("") { "<tr><td>${StringUtil.escapeXmlEntities(it.key)}</td><td>${it.value}</td></tr>" }}</table>
            <p><button onclick="copyWords()">Copy</button> <span id="result"></span></p>
        </body>
        <script>
            function copyWords() {
                window.jbCefQuery({
                    request: 'copy',
                    onSuccess: response => document.getElementById('result').textContent = response,
                    onFailure: (code, message) => document.getElementById('result').textContent = message
                });
            }
        </script>
        </html>
    """
    val handler = object : JsQueryHandler {
        override suspend fun query(id: Long, request: String): String {
            CopyPasteManager.copyTextToClipboard(words.joinToString("\n") { it.key })
            return "Copied ${words.size} words"
        }
    }
    HTMLEditorProvider.openEditor(project, "Frequent Words", Request.html(html).withQueryHandler(handler))
}
```

Each call opens a new tab, even if the title is the same. `openEditor()` returns the editor,
so you can close it with `FileEditorManager.getInstance(project).closeFile(editor.file)`.

### Page from files

For bigger pages, keep HTML, CSS and JavaScript in files next to `plugin.kts`.
Links between them work as usual, e.g. `<script src="app.js">`.

```kotlin
// depends-on-plugin com.intellij.modules.jcef
// example: page
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefBrowser
import liveplugin.registerProjectToolWindow
import java.io.File

val browser = JBCefBrowser(File(pluginPath, "web/index.html").toURI().toString())
Disposer.register(pluginDisposable, browser)
registerProjectToolWindow("My Page", browser.component)
```

This works only with a URL. If you use `loadHTML()` with the text of the same file, its CSS and JavaScript files aren't loaded.

### Read a page without showing it

Copies a Markdown link with the title of the page at the selected URL. The page is opened in a hidden browser,
so this also works for pages which are built by JavaScript.

```kotlin
// depends-on-plugin com.intellij.modules.jcef
// example: title
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefClient
import com.intellij.ui.jcef.executeJavaScript
import kotlinx.coroutines.*
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.show
import liveplugin.whenDisposed
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter

val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
pluginDisposable.whenDisposed { scope.cancel() }

suspend fun titleOf(url: String): String? {
    val browser = JBCefBrowser.createBuilder().setUrl(url).build()
    try {
        val loaded = CompletableDeferred<Unit>()
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                if (frame.isMain) loaded.complete(Unit)
            }
            override fun onLoadError(
                cefBrowser: CefBrowser, frame: CefFrame, errorCode: CefLoadHandler.ErrorCode, errorText: String, failedUrl: String
            ) {
                if (frame.isMain) loaded.completeExceptionally(Exception("$errorCode"))
            }
        }, browser.cefBrowser)
        browser.jbCefClient.setProperty(JBCefClient.Properties.JS_QUERY_POOL_SIZE, 10) // Required for executeJavaScript().
        browser.createImmediately()

        return withTimeout(10_000) {
            loaded.await()
            browser.executeJavaScript("document.title")
        }
    } finally {
        Disposer.dispose(browser)
    }
}

registerAction(id = "Copy as Markdown Link") { event ->
    val url = event.editor?.selectionModel?.selectedText?.trim()
    if (url == null || !url.startsWith("http")) return@registerAction show("Please select a URL")
    scope.launch {
        try {
            val link = "[${titleOf(url)}]($url)"
            CopyPasteManager.copyTextToClipboard(link)
            show("Copied $link")
        } catch (e: TimeoutCancellationException) {
            show("The page is too slow: $url")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            show("Couldn't load $url: ${e.message}")
        }
    }
}
```


## Good to know

- **Set `JS_QUERY_POOL_SIZE` before the browser is shown** if you use `executeJavaScript()` or create `JBCefJSQuery` later.
  Without it, `executeJavaScript()` never returns, and the only sign is `cefQuery_... is not a function` in the JavaScript console.
- **Always use `withTimeout` with `executeJavaScript()`.** An error while the code runs is thrown as an exception,
  but code with a syntax error never returns. `await` is a syntax error there too.
- **`executeJavaScript()` returns a string.** An object becomes `[object Object]`, so use `JSON.stringify(...)`.
- **The browser starts when its component is shown.** Before that, `executeJavaScript()` throws an exception.
  Use `browser.createImmediately()` if you don't show it.
- **Handlers aren't called on the UI thread.** Use `invokeLater` to change the UI and a read lock to read code.
  Return quickly, because other handlers can be waiting for the same thread. See [Threads](Threads.md).
- **`JBCefJSQuery.create()` needs `as JBCefBrowserBase`** in Kotlin because the other version of it is deprecated.
- **Pages don't use colors of the IDE.** The background is transparent and the text is black, which is hard to read in a dark theme.
  Set both as in the examples above. `prefers-color-scheme` in CSS also works.
  Colors put into HTML don't change when you switch the theme, so load the page again after that.
- **Don't trust pages from the internet.** If you add `JBCefJSQuery` to a browser, any page opened in it might call your handler.
  Check what it asks for, as `openFile` does above, and don't run commands from it.
- **Links open in the same browser.** Use `browser.setOpenLinksInExternalBrowser(true)` to open them in the usual one,
  or `browser.disableNavigation()` to ignore clicks on them.
- **Failed pages are empty.** Use `browser.setErrorPage(JBCefBrowserBase.ErrorPage.DEFAULT)` to show the error.
- **`JBCefApp.isSupported()`** tells if the browser is available. It's not if the IDE runs on a Java runtime without it.


## See also

- [Tool windows](ToolWindows.md)
- [Graphs and charts](Graphs.md)
- [Embedded browser (JCEF)](https://plugins.jetbrains.com/docs/intellij/embedded-browser-jcef.html) in IntelliJ Platform SDK docs
- `platform/ui.jcef` in the IntelliJ source code, and `platform/platform-impl/internal/jcef` for examples
