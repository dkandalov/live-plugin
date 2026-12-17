# Graphs and charts in live plugins

How to draw nodes connected with arrows, choose a layout, react to clicks, update the graph, and draw charts of numbers.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Opens a graph in a new editor tab. You can zoom, move nodes, change the layout and export it as an image
using the toolbar which is already there.

```kotlin
// depends-on-plugin com.intellij.diagram
// example: quick
import com.intellij.diagram.v2.GraphChartFactory
import com.intellij.util.graph.GraphFactory
import liveplugin.registerAction

registerAction(id = "Show Pipeline") { event ->
    val project = event.project ?: return@registerAction

    val graph = GraphFactory.getInstance().directedNetwork().build<String, Pair<String, String>>()
    listOf("Build" to "Test", "Build" to "Lint", "Test" to "Deploy", "Lint" to "Deploy").forEach { edge ->
        graph.addEdge(edge.first, edge.second, edge) // Adds the nodes too.
    }

    val factory = GraphChartFactory.getInstance()
    factory.instantiateAndShowInEditor(factory.graphChart(project, graph) { chartTitle = "Pipeline" }, true) {}
}
```

Nodes and edges can be any objects with `equals()` and `hashCode()`, e.g. strings, files or data classes.
Each edge must be a different object. Use `addNode()` for nodes without edges.


## What to use

| To draw                                   | Use                                                           | Needs                                  |
|-------------------------------------------|---------------------------------------------------------------|----------------------------------------|
| nodes and edges, with clicks and updates  | `GraphChartFactory`                                           | Diagrams plugin, IntelliJ IDEA Ultimate |
| nodes and edges from text                 | a [Mermaid](https://mermaid.js.org) file with preview         | Mermaid plugin                         |
| lines or bars for numbers                 | `com.intellij.ui.charts`                                      | nothing                                |
| anything else in HTML and JavaScript      | `JBCefBrowser`, see [Embedded browser](Browser.md)            | `com.intellij.modules.jcef` plugin     |
| something small and simple                | `JPanel` with your own `paintComponent()`                     | nothing                                |

`GraphChartFactory` is what the IDE uses for its own diagrams, e.g. classes and dependencies.
It's built on the yFiles library in `com.intellij.openapi.graph`, which has much more but is harder to use.

To find cycles or shortest paths without drawing anything, use `GraphAlgorithms.getInstance()` from `com.intellij.util.graph`.


## Examples

### Files which use each other

Shows files in the folder of the current file. There is an arrow if one file mentions the name of another.
The current file has a different color. Right-click on a node to open the file.

```kotlin
// depends-on-plugin com.intellij.diagram
// example: files
import com.intellij.diagram.v2.GraphChartFactory
import com.intellij.diagram.v2.actions.GraphChartNodeRightClickAction
import com.intellij.diagram.v2.dsl.GraphChartEdgeStyleKtBuilderFactory
import com.intellij.diagram.v2.handles.GraphChartHandle
import com.intellij.diagram.v2.layout.GraphChartLayoutOrientation
import com.intellij.diagram.v2.layout.GraphChartLayoutService
import com.intellij.diagram.v2.painting.GraphChartEdgePainter.EdgeArrowType
import com.intellij.diagram.v2.painting.GraphChartPainterService.LabelWithIconNodeStyleProvider.LabelWithIcon
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.util.graph.GraphFactory
import com.intellij.util.graph.Network
import liveplugin.currentFile
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.runWithReadLock
import liveplugin.whenDisposed
import java.awt.Color

data class Usage(val from: VirtualFile, val to: VirtualFile)

val currentFileColor = JBColor(Color(0xD5E6FF), Color(0x2E436E))
val fileColor = JBColor(Color(0xF2F2F2), Color(0x393B40))

registerAction(id = "Show File Graph") { event ->
    val project = event.project ?: return@registerAction
    val file = project.currentFile ?: return@registerAction
    val folder = file.parent ?: return@registerAction
    runBackgroundTask("Reading files") {
        val graph = readGraph(folder)
        ApplicationManager.getApplication().invokeLater { showGraph(project, graph, file) }
    }
}

fun readGraph(folder: VirtualFile): Network<VirtualFile, Usage> {
    val files = runWithReadLock { folder.children.filter { !it.isDirectory && !it.fileType.isBinary } }
    val words = files.associateWith { file ->
        runWithReadLock { VfsUtil.loadText(file) }.split(Regex("\\W+")).toSet()
    }
    val graph = GraphFactory.getInstance().directedNetwork().build<VirtualFile, Usage>()
    files.forEach { graph.addNode(it) }
    for (from in files) for (to in files) {
        if (from != to && to.nameWithoutExtension in words.getValue(from)) graph.addEdge(from, to, Usage(from, to))
    }
    return graph
}

fun showGraph(project: Project, graph: Network<VirtualFile, Usage>, currentFile: VirtualFile) {
    val factory = GraphChartFactory.getInstance()
    val chart = factory.graphChart(project, graph) {
        chartTitle = "Files in ${currentFile.parent.name}"
        nodePainter {
            labelWithIconNodePainter { _, file ->
                LabelWithIcon(file.fileType.icon, file.name, if (file == currentFile) currentFileColor else fileColor)
            }
        }
        edgePainter {
            defaultEdgePainter { _, _ ->
                GraphChartEdgeStyleKtBuilderFactory.getInstance().edgeStyle { targetArrow = arrow(EdgeArrowType.STANDARD) }
            }
        }
        tooltipProvider {
            htmlBasedNodePopup { _, file -> HtmlChunk.text("${file.name}, ${StringUtil.formatFileSize(file.length)}") }
        }
        actionsForNodeRightClick = mutableListOf(object : GraphChartNodeRightClickAction<VirtualFile, Usage> {
            override fun setupTemplatePresentation(presentation: Presentation, chart: GraphChartHandle<VirtualFile, Usage>) {
                presentation.text = "Open File"
            }
            override fun onNodeRightClick(chart: GraphChartHandle<VirtualFile, Usage>, node: VirtualFile) {
                FileEditorManager.getInstance(project).openFile(node, true)
            }
        })
        initialViewSettings {
            currentLayouter = GraphChartLayoutService.getInstance().hierarchicGroupBfsLayeredLayouter
            currentLayoutOrientation = GraphChartLayoutOrientation.LEFT_TO_RIGHT
        }
    }
    factory.instantiateAndShowInEditor(chart, true) {}.thenAccept { result ->
        val editorFile = result.second?.file ?: return@thenAccept // It's null if a graph with this title is already open.
        pluginDisposable.whenDisposed { FileEditorManager.getInstance(project).closeFile(editorFile) }
    }
}
```

### Graph in a tool window, updated as you work

Draws which files you switch between. Each time you go to another file, it's added to the graph.

```kotlin
// depends-on-plugin com.intellij.diagram
// example: live
import com.intellij.diagram.v2.GraphChartFactory
import com.intellij.diagram.v2.handles.GraphChartHandle
import com.intellij.icons.AllIcons
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.util.Disposer
import com.intellij.util.Alarm
import com.intellij.util.graph.GraphFactory
import liveplugin.registerProjectToolWindow
import java.awt.BorderLayout
import java.awt.event.HierarchyEvent
import javax.swing.JPanel

typealias Switch = Pair<String, String>

project?.let { project ->
    val graph = GraphFactory.getInstance().directedNetwork().build<String, Switch>()
    val panel = JPanel(BorderLayout())
    val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, pluginDisposable)
    var chart: GraphChartHandle<String, Switch>? = null
    var isCreated = false

    fun updateChart() {
        if (!panel.isShowing) return
        if (isCreated) {
            chart?.asUpdateHandle()?.reloadDataFromGraph(graph)
            return
        }
        isCreated = true
        val factory = GraphChartFactory.getInstance()
        factory.instantiateAndGetComponent(factory.graphChart(project, graph) { chartTitle = "File Switches" }) {}
            .thenAccept { result ->
                chart = result.first
                Disposer.register(pluginDisposable, result.first)
                panel.add(result.second)
                panel.revalidate()
            }
    }

    fun updateChartLater() {
        alarm.cancelAllRequests()
        alarm.addRequest({ updateChart() }, 500)
    }

    panel.addHierarchyListener { event ->
        if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) updateChartLater()
    }
    registerProjectToolWindow("File Switches", panel, icon = AllIcons.Graph.Layout)

    project.messageBus.connect(pluginDisposable).subscribe(
        FileEditorManagerListener.FILE_EDITOR_MANAGER,
        object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) {
                val switch = Switch(event.oldFile?.name ?: return, event.newFile?.name ?: return)
                if (switch.first == switch.second || switch in graph.edges()) return
                graph.addEdge(switch.first, switch.second, switch)
                updateChartLater()
            }
        }
    )
}
```

- `reloadDataFromGraph()` also updates the layout. Don't call `queryLayout()` after it, because two layouts of the same graph
  running at the same time fail with `Couldn't compute the layout` in the IDE log.
- The graph is created and updated only when the tool window is visible. Otherwise, it has no size, and the IDE logs errors.
- `Alarm` waits until you stop switching files, so the graph isn't updated too often.

### Graph from text

If you don't need clicks or updates, make a text in Mermaid format and show its preview.
It's shorter, works in other IDEs, and you can copy the text to a readme on GitHub.

```kotlin
// depends-on-plugin com.intellij.mermaid
// example: mermaid
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.testFramework.LightVirtualFile
import liveplugin.registerAction

registerAction(id = "Show Mermaid Graph") { event ->
    val project = event.project ?: return@registerAction
    val edges = listOf("Build" to "Test", "Build" to "Lint", "Test" to "Deploy", "Lint" to "Deploy")

    val text = "flowchart LR\n" + edges.joinToString("\n") { (from, to) -> "    $from --> $to" }
    TextEditorWithPreview.openPreviewForFile(project, LightVirtualFile("pipeline.mermaid", text))
}
```

### Line chart

Shows how long the lines of the current file are.

```kotlin
// example: chart
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.JBColor
import com.intellij.ui.charts.*
import liveplugin.currentEditor
import liveplugin.registerAction
import java.awt.Color
import java.awt.Dimension
import javax.swing.SwingConstants

registerAction(id = "Show Line Lengths") { event ->
    val project = event.project ?: return@registerAction
    val lengths = project.currentEditor?.document?.text?.lines()?.map { it.length } ?: return@registerAction
    if (lengths.size < 2) return@registerAction

    val blue = JBColor(Color(0x3574F0), Color(0x548AF7))
    val chart = lineChart<Int, Int> {
        margins { left = 45; right = 15; top = 10; bottom = 25 }
        ranges { xMin = 1; xMax = lengths.size; yMin = 0; yMax = maxOf(10, lengths.max()) }
        grid {
            xLines = generator(maxOf(1, lengths.size / 5))
            yLines = generator(maxOf(1, yMax / 4))
            xPainter { label = value.toString() }
            yPainter { if (value > 0) label = value.toString(); horizontalAlignment = SwingConstants.LEFT }
        }
        dataset {
            lineColor = blue
            values { x = (1..lengths.size).toList(); y = lengths }
        }
    }
    chart.component.preferredSize = Dimension(600, 300)

    JBPopupFactory.getInstance().createComponentPopupBuilder(chart.component, null)
        .setTitle("Line lengths")
        .setResizable(true).setMovable(true)
        .createPopup()
        .showCenteredInCurrentWindow(project)
}
```


## Layouts

Layouts are in `GraphChartLayoutService.getInstance()`. These are useful to start with:

| Layout                                   | Good for                                                    |
|------------------------------------------|-------------------------------------------------------------|
| `hierarchicGroupBfsLayeredLayouter`      | steps and dependencies, where arrows go in one direction    |
| `hierarchicGroupLayouter`                | the same, more compact, but labels of edges can overlap nodes |
| `organicLayouter`                        | networks without a main direction                           |
| `circularLayouter`                       | cycles                                                      |

- Set the direction with `currentLayoutOrientation`.
- **Don't use `hierarchicLayouter` with `LEFT_TO_RIGHT`.** It draws some arrows around the nodes to the wrong side.
- To change the layout of a graph which is already shown, use
  `chart.asUpdateHandle().queryLayout().withLayouter(layouter).animated().run()`.


## Good to know

- **Titles must be different.** If a graph with the same title is open in an editor, the IDE selects the old tab and ignores the new graph.
  So close the tab when the plugin is unloaded, as in the example with files. Otherwise, after running the plugin again you still see the old graph.
- **Some methods aren't implemented** and throw `NotImplementedError`, e.g. `GraphChartFactory.instantiate()`,
  `asViewHandle().canvasComponent`, `GraphChartLayouter.layout()` and `applyLayout()`, and all methods which return positions of nodes.
  To get the component, use `instantiateAndGetComponent()`.
- **Errors in `thenAccept` are lost.** The functions which show graphs return `CompletionStage`, so nothing is logged if your code
  in the callback fails. Add `.exceptionally { show(it); null }` while you are writing the plugin.
- **What you see when the mouse is over a node is `htmlBasedNodePopup`**, not `htmlBasedNodeTooltip`.
  With only the tooltip set, there is an empty box.
- **Read data in background** before showing the graph. Painters shouldn't do slow work because they run on the UI thread.
- **Keep graphs small.** With more than about a hundred nodes it's hard to see anything, so filter or group the data first.
- **Use `JBColor`** for colors, so that text can be read in light and dark themes.
- `// depends-on-plugin` is needed for `com.intellij.diagram`, but not for `com.intellij.util.graph` and `com.intellij.ui.charts`.


## See also

- [Tool windows](ToolWindows.md)
- [Threads and slow work](Threads.md)
- [Listeners and cleanup](Listeners.md)
- `platform/platform-impl/ui/src/com/intellij/ui/charts` in the IntelliJ source code. The Diagrams plugin isn't open source.
