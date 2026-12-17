# Language support in live plugins

How to support a programming language or a file format which the IDE doesn't know:
errors, navigation, completion, colours, folding, etc.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## What to use

| You want to support                                 | Use                                                                        |
|-----------------------------------------------------|----------------------------------------------------------------------------|
| A language which has a language server              | [Language server](#language-server), about 20 lines of code                |
| Only colours, and there is a TextMate/VS Code bundle| `Settings \| Editor \| TextMate Bundles`, no plugin needed                 |
| Your own small language or file format              | [Your own language](#your-own-language)                                    |
| Find usages, documentation, formatting, etc.        | [More features](#more-features) of your own language                      |
| More features for a language the IDE already knows  | [Inspections](Inspections.md), [annotators](Highlighting.md), [completion](Completion.md) |


## Language server

Many languages have a server which finds errors, completes code, etc. in any editor.
The plugin only needs to start it. This example uses `clangd` for C and C++:

```kotlin
// example: lsp
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.ProjectWideLspClientDescriptor

class ClangdProvider : LspIntegrationProvider {
    override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) {
        if (file.isCFile()) clientStarter.ensureClientStarted(ClangdDescriptor(project))
    }
}

class ClangdDescriptor(project: Project) : ProjectWideLspClientDescriptor(project, "clangd") {
    override fun isSupportedFile(file: VirtualFile) = file.isCFile()
    override fun createCommandLine() = GeneralCommandLine("/usr/bin/clangd")
}

fun VirtualFile.isCFile() = extension in setOf("c", "h", "cpp", "hpp")

LspIntegrationProvider.EP_NAME.point.registerExtension(ClangdProvider(), pluginDisposable)
```

- **The server starts when you open a supported file** and stops when the plugin is unloaded.
- **Only files inside the project are supported.**
- The available features depend on the server. With `clangd` there are errors, parameter hints and "Go to Declaration".
- The server must be installed. Use the full path to it because the IDE might not have the same `PATH` as your terminal.
- If it doesn't work, search for `LspClientImpl` in the IDE log. It has the output of the server.
- Use different names for provider classes in different plugins. The IDE finds servers by the class name,
  so unloading one plugin could also stop the server of another.
- In older IDEs, the classes are called `LspServerSupportProvider` and `ProjectWideLspServerDescriptor`.
  Some IDEs don't have this API at all.


## Your own language

A language is made of several small classes. Start with the first three rows, the rest can be added later.

| Class                          | What it does                                                        |
|--------------------------------|---------------------------------------------------------------------|
| `Language`, `LanguageFileType` | Name, icon and file extension                                       |
| `Lexer`, `ParserDefinition`    | Splits text into tokens and makes a tree of elements (PSI) from them|
| `SyntaxHighlighter`            | Colours of tokens                                                   |
| `Commenter`                    | "Comment with Line Comment" action                                  |
| `FoldingBuilder`               | Parts of the file which can be collapsed                            |
| `PsiStructureViewFactory`      | "File Structure" popup and "Structure" tool window                  |
| `PsiReference`                 | "Go to Declaration", highlighting of usages, completion of names    |
| `PsiNameIdentifierOwner`       | "Rename"                                                            |

The example is a task list in `.tasks` files:

```
// Things to do before a release
# Prepare
[x] Update version
[ ] Write change notes

# Publish
[ ] Upload the zip after <Prepare>
```

`<Prepare>` is a link to the section with this name.

```kotlin
// example: tasks
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.icons.AllIcons
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.*
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.lang.folding.LanguageFolding
import com.intellij.lexer.LexerBase
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileTypes.*
import com.intellij.openapi.fileTypes.impl.FileTypeBean
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.Navigatable
import com.intellij.psi.*
import com.intellij.psi.impl.smartPointers.SmartPointerManagerImpl
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.PsiTreeUtil
import liveplugin.newDisposable
import liveplugin.runOnEdtWithWriteLock
import liveplugin.whenDisposed

object TasksLanguage : Language("Tasks")

object TasksFileType : LanguageFileType(TasksLanguage) {
    override fun getName() = "Tasks"
    override fun getDescription() = "Task list"
    override fun getDefaultExtension() = "tasks"
    override fun getIcon() = AllIcons.Actions.Checked
}

object Types {
    val file = IFileElementType(TasksLanguage)
    val section = IElementType("SECTION", TasksLanguage)
    val heading = IElementType("HEADING", TasksLanguage)
    val done = IElementType("DONE", TasksLanguage)
    val open = IElementType("OPEN", TasksLanguage)
    val comment = IElementType("COMMENT", TasksLanguage)
    val text = IElementType("TEXT", TasksLanguage)
    val linkText = IElementType("LINK_TEXT", TasksLanguage)
    val link = IElementType("LINK", TasksLanguage)
}

// Splits text into tokens. Uses the first rule which matches at the current position.
class TasksLexer : LexerBase() {
    private val rules = listOf(
        Regex("\\s+") to TokenType.WHITE_SPACE,
        Regex("//.*") to Types.comment,
        Regex("#.*") to Types.heading,
        Regex("\\[x]") to Types.done,
        Regex("\\[ ]") to Types.open,
        Regex("<[^<>\n]*>?") to Types.linkText,
        Regex("[^<\n]*[^<\\s]") to Types.text,
    )
    private var buffer: CharSequence = ""
    private var bufferEnd = 0
    private var tokenStart = 0
    private var tokenEnd = 0
    private var type: IElementType? = null

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        this.buffer = buffer
        bufferEnd = endOffset
        tokenEnd = startOffset
        advance()
    }

    override fun advance() {
        tokenStart = tokenEnd
        type = null
        if (tokenStart >= bufferEnd) return
        val (match, matchType) = rules.firstNotNullOf { (regex, type) -> regex.matchAt(buffer, tokenStart)?.let { it to type } }
        tokenEnd = (match.range.last + 1).coerceAtMost(bufferEnd)
        type = matchType
    }

    override fun getState() = 0
    override fun getTokenType() = type
    override fun getTokenStart() = tokenStart
    override fun getTokenEnd() = tokenEnd
    override fun getBufferSequence() = buffer
    override fun getBufferEnd() = bufferEnd
}

// Groups tokens into a tree. Here, a section is a heading and everything until the next heading.
class TasksParser : PsiParser {
    override fun parse(root: IElementType, builder: PsiBuilder): ASTNode {
        val file = builder.mark()
        var section: PsiBuilder.Marker? = null
        while (!builder.eof()) {
            if (builder.tokenType == Types.heading) {
                section?.done(Types.section)
                section = builder.mark()
            }
            val link = if (builder.tokenType == Types.linkText) builder.mark() else null
            builder.advanceLexer()
            link?.done(Types.link)
        }
        section?.done(Types.section)
        file.done(root)
        return builder.treeBuilt
    }
}

class TasksFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, TasksLanguage) {
    override fun getFileType() = TasksFileType
}

// PsiNameIdentifierOwner is something with a name which can be found and renamed.
class Section(node: ASTNode) : ASTWrapperPsiElement(node), PsiNameIdentifierOwner {
    override fun getNameIdentifier(): PsiElement = firstChild
    override fun getName() = nameIdentifier.text.trimStart('#', ' ').trimEnd()
    override fun setName(name: String) = also {
        val prefix = nameIdentifier.text.takeWhile { it == '#' || it == ' ' }
        (nameIdentifier.node as LeafElement).replaceWithText(prefix + name)
    }
    override fun getUseScope() = LocalSearchScope(containingFile) // Links only work inside one file.
}

// The reference is what connects a link to its section.
class Link(node: ASTNode) : ASTWrapperPsiElement(node) {
    override fun getReference() = object : PsiReferenceBase<Link>(this, TextRange(1, text.removeSuffix(">").length)) {
        private val sections get() = PsiTreeUtil.findChildrenOfType(containingFile, Section::class.java)
        override fun resolve() = sections.find { it.name == value }
        override fun getVariants() = sections.map { LookupElementBuilder.create(it) }.toTypedArray<Any>() // for completion
        override fun handleElementRename(newName: String) = element.also {
            (it.firstChild.node as LeafElement).replaceWithText("<$newName>")
        }
    }
}

class TasksParserDefinition : ParserDefinition {
    override fun createLexer(project: Project?) = TasksLexer()
    override fun createParser(project: Project?) = TasksParser()
    override fun getFileNodeType() = Types.file
    override fun getCommentTokens() = TokenSet.create(Types.comment)
    override fun getStringLiteralElements() = TokenSet.EMPTY
    override fun createElement(node: ASTNode) = when (node.elementType) {
        Types.section -> Section(node)
        Types.link -> Link(node)
        else -> ASTWrapperPsiElement(node)
    }
    override fun createFile(viewProvider: FileViewProvider) = TasksFile(viewProvider)
}

class TasksHighlighter : SyntaxHighlighterBase() {
    override fun getHighlightingLexer() = TasksLexer()
    override fun getTokenHighlights(type: IElementType): Array<TextAttributesKey> = pack(
        when (type) {
            Types.heading -> DefaultLanguageHighlighterColors.KEYWORD
            Types.done -> DefaultLanguageHighlighterColors.STRING
            Types.open -> DefaultLanguageHighlighterColors.NUMBER
            Types.linkText -> DefaultLanguageHighlighterColors.METADATA
            Types.comment -> DefaultLanguageHighlighterColors.LINE_COMMENT
            else -> null
        }
    )
}

class TasksHighlighterFactory : SyntaxHighlighterFactory() {
    override fun getSyntaxHighlighter(project: Project?, file: VirtualFile?) = TasksHighlighter()
}

// "Comment with Line Comment" action
class TasksCommenter : Commenter {
    override fun getLineCommentPrefix() = "//"
    override fun getBlockCommentPrefix() = null
    override fun getBlockCommentSuffix() = null
    override fun getCommentedBlockCommentPrefix() = null
    override fun getCommentedBlockCommentSuffix() = null
}

class TasksFolding : FoldingBuilderEx(), DumbAware {
    override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean) =
        PsiTreeUtil.findChildrenOfType(root, Section::class.java)
            .map { TextRange(it.nameIdentifier.textRange.endOffset, it.textRange.endOffset) to it }
            .filter { (range, _) -> !range.isEmpty }
            .map { (range, section) -> FoldingDescriptor(section.node, range) }
            .toTypedArray()

    override fun getPlaceholderText(node: ASTNode) = " ..."
    override fun isCollapsedByDefault(node: ASTNode) = false
}

// "File Structure" popup and "Structure" tool window
class TasksStructureView : PsiStructureViewFactory {
    override fun getStructureViewBuilder(file: PsiFile) = object : TreeBasedStructureViewBuilder() {
        override fun createStructureViewModel(editor: Editor?): StructureViewModel =
            StructureViewModelBase(file, editor, Item(file)).withSuitableClasses(Section::class.java)
    }

    class Item(private val element: NavigatablePsiElement) : StructureViewTreeElement, Navigatable by element {
        override fun getValue() = element
        override fun getPresentation() = PresentationData(element.name, null, AllIcons.Actions.Checked, null)
        override fun getChildren(): Array<TreeElement> =
            if (element is PsiFile) PsiTreeUtil.getChildrenOfTypeAsList(element, Section::class.java).map { Item(it) }.toTypedArray()
            else emptyArray()
    }
}

// The IDE remembers elements of open files. If it finds an element of the unloaded language after the plugin is reloaded,
// changes in the file aren't parsed any more. There is no API to forget them, so this uses a private field.
fun forgetPointersToTasksFiles() {
    val field = SmartPointerManagerImpl::class.java.getDeclaredField("myPhysicalTrackers").also { it.isAccessible = true }
    ProjectManager.getInstance().openProjects.forEach { project ->
        val files = (field.get(SmartPointerManager.getInstance(project)) as MutableMap<*, *>).keys
        files.removeIf { (it as VirtualFile).extension == "tasks" }
    }
}


val descriptor = DefaultPluginDescriptor(PluginId.getId("LivePlugin"), TasksFileType::class.java.classLoader)

// Without this, the plugin can't be run again because there can be only one language with the same id.
pluginDisposable.whenDisposed {
    forgetPointersToTasksFiles()
    TasksLanguage.unregisterLanguage(descriptor)
}

LanguageParserDefinitions.INSTANCE.addExplicitExtension(TasksLanguage, TasksParserDefinition(), pluginDisposable)
SyntaxHighlighterFactory.LANGUAGE_FACTORY.addExplicitExtension(TasksLanguage, TasksHighlighterFactory(), pluginDisposable)
LanguageCommenters.INSTANCE.addExplicitExtension(TasksLanguage, TasksCommenter(), pluginDisposable)
LanguageFolding.INSTANCE.addExplicitExtension(TasksLanguage, TasksFolding(), pluginDisposable)
LanguageStructureViewBuilder.getInstance().addExplicitExtension(TasksLanguage, TasksStructureView(), pluginDisposable)

// Register the file type last so that files are opened when everything else is ready.
val fileType = FileTypeBean().also {
    it.name = "Tasks"
    it.language = "Tasks"
    it.extensions = "tasks"
    it.implementationClass = TasksFileType::class.java.name
    it.fieldName = "INSTANCE"
    it.pluginDescriptor = descriptor
}
val fileTypeDisposable = newDisposable("Tasks file type")
runOnEdtWithWriteLock { FileTypeManagerImpl.EP_NAME.point.registerExtension(fileType, descriptor, fileTypeDisposable) }
pluginDisposable.whenDisposed { runOnEdtWithWriteLock { Disposer.dispose(fileTypeDisposable) } }
```


### Adding and reloading a language

- **The IDE rescans all open projects each time the file type is added or removed**, i.e. when you run or unload the plugin.
  With four open projects (one of them is the IntelliJ source code) it took 25 seconds.
  Until then, features which need indexes don't work. Close big projects while you work on the plugin.
- **Put other features into a separate plugin** because it can be reloaded without a rescan.
  See [More features](#more-features) below.
- **Language ids and file type names must be unique.** If you see `Language with ID 'Tasks' is already registered`,
  the language wasn't removed when the plugin was unloaded. Restart the IDE to fix it.
- **Add and remove the file type with a write lock**, as in the example.
- `name`, `language` and `implementationClass` in `FileTypeBean` must match the name of the file type, the id of the language
  and the class name.
- After the plugin is unloaded, open `.tasks` files become plain text. Folding stays until you reopen them.


### Lexer and parser

- **The lexer must cover all the text**, without gaps, and each token must have at least one character.
  That's why the last two rules in the example match everything else.
- **The lexer must not depend on the previous text.** The IDE can start it in the middle of a file after you change something.
  If the meaning of a token depends on what was before it, e.g. inside a multi-line string, return this from `getState()`.
- **The parser must use all tokens**, even if the text has mistakes. Use `builder.error("message")` to show an error.
- Whitespace and comments are skipped by `PsiBuilder`, so the parser doesn't see them.
- To see the tree, use `DebugUtil.psiToString(psiFile, false)` in code. There is also the `View PSI Structure` action,
  but the IDE only shows it in plugin projects and in [internal mode](https://plugins.jetbrains.com/docs/intellij/enabling-internal.html).

For a bigger language, it's better to generate the lexer and the parser with
[Grammar-Kit](https://github.com/JetBrains/Grammar-Kit) in a normal plugin project.


### Links and names

- **`getReference()` in the `Link` class does most of the work.** "Go to Declaration", highlighting of usages, rename
  and completion after `<` all use it.
- `getReference()` must be in the tree of the language, so it can't be moved to another plugin.
- `TextRange` in the reference is the part of the link with the name, i.e. without `<` and `>`.
- If `resolve()` returns `null`, nothing is highlighted. To show an error, use an [annotator](Highlighting.md).
- Links in the example only work inside one file, so `getUseScope()` returns this file. This makes the search fast.
  To search in all files, you also need `getWordsScanner()` in `FindUsagesProvider`.


## More features

These are in a separate plugin, so you can change and reload it quickly. Run the `tasks` example first.

| Class                   | What it does                                                         |
|-------------------------|----------------------------------------------------------------------|
| `FindUsagesProvider`    | "Find Usages"                                                        |
| `NamesValidator`        | Names which are allowed in the "Rename" dialog                       |
| `DocumentationProvider` | "Quick Documentation" and the popup when you move the mouse over a link|
| `BreadcrumbsProvider`   | Path to the current element above or below the editor, sticky lines  |
| `FormattingModelBuilder`| "Reformat Code"                                                      |

```kotlin
// example: tasks-features
import com.intellij.formatting.*
import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.lang.LanguageDocumentation
import com.intellij.lang.LanguageFormatting
import com.intellij.lang.LanguageNamesValidation
import com.intellij.lang.documentation.DocumentationProvider
import com.intellij.lang.findUsages.FindUsagesProvider
import com.intellij.lang.findUsages.LanguageFindUsages
import com.intellij.lang.refactoring.NamesValidator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.TokenType
import com.intellij.psi.formatter.common.AbstractBlock
import com.intellij.psi.tree.IElementType
import com.intellij.ui.breadcrumbs.BreadcrumbsProvider

val tasks = Language.findLanguageByID("Tasks") ?: error("Run the 'tasks' plugin first")

// Classes of the other plugin can't be used here, so sections are found by the interface they implement.
fun PsiElement.isSection() = this is PsiNameIdentifierOwner && language.id == "Tasks"

// "Find Usages" action
class TasksFindUsages : FindUsagesProvider {
    override fun canFindUsagesFor(element: PsiElement) = element.isSection()
    override fun getHelpId(element: PsiElement) = null
    override fun getType(element: PsiElement) = "section"
    override fun getDescriptiveName(element: PsiElement) = (element as? PsiNameIdentifierOwner)?.name ?: ""
    override fun getNodeText(element: PsiElement, useFullName: Boolean) = getDescriptiveName(element)
}

// Names which are allowed in the "Rename" dialog. By default, it's only names without spaces.
class TasksNames : NamesValidator {
    override fun isKeyword(name: String, project: Project?) = false
    override fun isIdentifier(name: String, project: Project?) = name.isNotBlank() && name.none { it in "<>\n" }
}

// Popup when you move the mouse over a link
class TasksDocumentation : DocumentationProvider {
    override fun generateDoc(element: PsiElement, originalElement: PsiElement?): String? {
        if (!element.isSection()) return null
        val lines = element.text.lines().filter { it.isNotBlank() }
        return HtmlChunk.text(lines.first()).bold().toString() + lines.drop(1).joinToString("") { "<br/>" + HtmlChunk.text(it) }
    }
}

// Path to the current element at the bottom of the editor, and sticky lines at the top
class TasksBreadcrumbs : BreadcrumbsProvider {
    override fun getLanguages() = listOfNotNull(Language.findLanguageByID("Tasks")).toTypedArray() // empty while "tasks" is reloading
    override fun acceptElement(element: PsiElement) = element.isSection()
    override fun getElementInfo(element: PsiElement) = (element as PsiNameIdentifierOwner).name ?: ""
}

// "Reformat Code" action
class TasksFormatter : FormattingModelBuilder {
    override fun createModel(context: FormattingContext): FormattingModel {
        fun type(name: String) = IElementType.enumerate { it.language == context.containingFile.language && it.toString() == name }.single()
        val spacing = SpacingBuilder(context.codeStyleSettings, context.containingFile.language)
            .before(type("SECTION")).blankLines(1)
            .after(type("DONE")).spaces(1)
            .after(type("OPEN")).spaces(1)
        val root = TasksBlock(context.containingFile.node, spacing)
        return FormattingModelProvider.createFormattingModelForPsiFile(context.containingFile, root, context.codeStyleSettings)
    }
}

class TasksBlock(node: ASTNode, private val spacing: SpacingBuilder) : AbstractBlock(node, null, null) {
    override fun buildChildren(): List<Block> =
        node.getChildren(null).filter { it.elementType != TokenType.WHITE_SPACE }.map { TasksBlock(it, spacing) }
    override fun getSpacing(left: Block?, right: Block) = spacing.getSpacing(this, left, right)
    override fun getIndent() = Indent.getNoneIndent()
    override fun isLeaf() = node.firstChildNode == null
}

LanguageFindUsages.INSTANCE.addExplicitExtension(tasks, TasksFindUsages(), pluginDisposable)
LanguageNamesValidation.INSTANCE.addExplicitExtension(tasks, TasksNames(), pluginDisposable)
LanguageDocumentation.INSTANCE.addExplicitExtension(tasks, TasksDocumentation(), pluginDisposable)
LanguageFormatting.INSTANCE.addExplicitExtension(tasks, TasksFormatter(), pluginDisposable)
BreadcrumbsProvider.EP_NAME.point.registerExtension(TasksBreadcrumbs(), pluginDisposable)
```

- **Don't keep the `Language` object in your classes.** After the `tasks` plugin is reloaded, it's a different object.
  If you find the language by id each time, the features keep working.
- **`getLanguages()` in `BreadcrumbsProvider` must not fail**, even if the language isn't there.
  The IDE calls it for all files, so an exception breaks breadcrumbs in all editors.
- If there are no breadcrumbs or sticky lines, check that they are enabled in
  `Settings | Editor | General | Breadcrumbs` and `Sticky Lines`.
- If there is no popup with documentation, check `Show quick documentation on hover` in `Settings | Editor | General | Code Editing`,
  or use the "Quick Documentation" action.
- **Formatting:** each block is an element of the tree. `SpacingBuilder` has rules for spaces and empty lines between blocks.
  Whitespace without a rule doesn't change. Blocks must not include whitespace, and `getIndent()` must not return `null`,
  otherwise the IDE adds its own indent. Use `Indent.getNormalIndent()` for nested code.


### Your language inside other languages

This works without any code. Add a comment before a string in Kotlin or Java:

```kotlin
// language=Tasks
val tasks = """
    # Prepare
    [x] Update version
"""
```

The string has colours, errors, etc. of your language. In Kotlin, it only works for files in source folders.
To do it without a comment, use `Settings | Editor | Language Injections` or `MultiHostInjector`.


### Other features

There are no examples for these, only where to start:

| You want to add                                | Use                                                             |
|------------------------------------------------|-----------------------------------------------------------------|
| Errors, warnings and quick fixes               | [Annotators](Highlighting.md), [inspections](Inspections.md)    |
| Keywords and other completion                  | [Completion](Completion.md) with `CompletionContributorEP("Tasks", ...)`|
| Highlighting of the other bracket              | `PairedBraceMatcher` in `LanguageBraceMatching.INSTANCE`        |
| Closing quote when you type the first one      | `QuoteHandler` in `LanguageQuoteHandling.INSTANCE`              |
| "Go to Symbol" and "Search Everywhere"         | `ChooseByNameContributor` in `ChooseByNameContributor.SYMBOL_EP_NAME`|
| Live templates only for your language          | `TemplateContextType`                                           |
| Your file in the "New" menu                    | `Settings \| Editor \| File and Code Templates`, no plugin needed|


## See also

- [Custom language support](https://plugins.jetbrains.com/docs/intellij/custom-language-support.html) and
  [Language Server Protocol](https://plugins.jetbrains.com/docs/intellij/language-server-protocol.html) in IntelliJ Platform SDK docs
- [Inspections and intentions](Inspections.md), [highlights and icons](Highlighting.md), [completion](Completion.md),
  [listeners and cleanup](Listeners.md) in live plugins
