// AI content: slop
package liveplugin.implementation.mcp

import com.intellij.mcpserver.mcpFail
import liveplugin.implementation.KotlinExamples
import java.io.File
import java.nio.file.FileSystemNotFoundException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

private const val skillResourcePath = "liveplugin"
private const val guidesFolder = "guides"
private const val examplesFolder = "examples"
private const val apiSourcePackage = "liveplugin"

/**
 * Returns files of LivePlugin skill for AI agents by their path relative to SKILL.md:
 *  - SKILL.md, in which placeholders are replaced with the path of live plugins and the list of guides,
 *  - guides from the "guides" folder next to SKILL.md
 *    (if there are no guides, the "Guides" section is removed from SKILL.md),
 *  - Kotlin examples, because guides link to them,
 *  - source code of LivePlugin Kotlin API from the "liveplugin" package (it's bundled in the plugin jar for navigation in the IDE).
 */
fun livePluginSkillFiles(livePluginsPath: String): Map<String, String> {
    val guides = readResourceFolder("$skillResourcePath/$guidesFolder")
        .filterKeys { it.endsWith(".md") }
        .toSortedMap()
        .mapValues { (_, text) -> text.replace("](../../../plugin-examples/kotlin/", "](../$examplesFolder/") }

    val guideList = guides.entries.joinToString("\n") { (fileName, text) ->
        val title = text.lineSequence().first().removePrefix("#").trim()
        "- [$title]($guidesFolder/$fileName)"
    }
    val apiFiles = readResourceFolder(apiSourcePackage, recursive = true)
        .filterKeys { it.endsWith(".kt") }
        .toSortedMap()
        .mapKeys { (filePath, _) -> "$apiSourcePackage/$filePath" }

    val skillText = readResource("$skillResourcePath/SKILL.md")
        .replace("{{livePluginsPath}}", livePluginsPath)
        .replace("{{apiFiles}}", apiFiles.keys.joinToString(", ") { "`$it`" })
        .let { if (guides.isEmpty()) it.substringBefore("\n## Guides\n") + "\n" else it.replace("{{guides}}", guideList) }

    val examples = KotlinExamples.all.flatMap { example ->
        example.filePaths.map { filePath ->
            "$examplesFolder/${example.pluginId}/$filePath" to readResource("${example.path}${example.pluginId}/$filePath")
        }
    }
    return linkedMapOf("SKILL.md" to skillText) +
        guides.mapKeys { (fileName, _) -> "$guidesFolder/$fileName" } +
        examples +
        apiFiles
}

/**
 * Returns file of LivePlugin skill by path.
 * The placeholder for IntelliJ source code is replaced on each read because the path can be changed in the settings at any time.
 */
internal fun readSkillFile(path: String, files: Map<String, String>, intellijSourceCodePath: String): String {
    val normalisedPath = path.trim().removePrefix("./").removePrefix("/")
    val text =
        if (normalisedPath.isEmpty()) files.getValue("SKILL.md").withoutFrontMatter()
        else files[normalisedPath]
            ?: files["$guidesFolder/$normalisedPath"]
            ?: files["$guidesFolder/$normalisedPath.md"]
            ?: mcpFail("No LivePlugin skill file at '$path'. Available paths:\n" + files.keys.joinToString("\n"))
    return text.replace("{{intellijSourceCode}}", intellijSourceCodeText(intellijSourceCodePath))
}

private fun intellijSourceCodeText(path: String): String {
    val sourceCodeAction = "'IntelliJ Source Code Path for MCP…' in the settings of the 'Live Plugins' tool window"
    return when {
        path.isNotBlank() && File(path).isDirectory ->
            "The source is in `$path` (a clone of https://github.com/JetBrains/intellij-community), so search it with grep or find, " +
                "e.g. for an interface name or an extension point in `plugin.xml` files."
        else ->
            (if (path.isBlank()) "" else "The source code path `$path` set with $sourceCodeAction doesn't exist. ") +
                "The source is on GitHub (https://github.com/JetBrains/intellij-community). " +
                "To search it locally, ask the user whether to clone it, e.g. `git clone --depth 1 https://github.com/JetBrains/intellij-community.git <path>`, " +
                "and to set its path with $sourceCodeAction."
    }
}

private fun String.withoutFrontMatter(): String =
    if (!startsWith("---\n")) this
    else substringAfter("\n---\n").trimStart()

private fun readResource(path: String): String =
    KotlinExamples::class.java.classLoader.getResourceAsStream(path)?.use { it.readBytes().decodeToString() }
        ?: error("Couldn't find resource '$path'")

/**
 * Returns text of files in the resource folder by path relative to the folder.
 * Files from all classpath entries with the folder are included, e.g. from a jar or from several output folders in tests.
 */
private fun readResourceFolder(path: String, recursive: Boolean = false): Map<String, String> =
    KotlinExamples::class.java.classLoader.getResources(path).toList().fold(emptyMap()) { result, url ->
        val uri = url.toURI()
        val folder = if (uri.scheme == "jar") {
            val fileSystem = try {
                FileSystems.getFileSystem(uri)
            } catch (_: FileSystemNotFoundException) {
                FileSystems.newFileSystem(uri, emptyMap<String, Any>())
            }
            fileSystem.getPath("/$path")
        } else {
            Path.of(uri)
        }
        result + readFolder(folder, recursive)
    }

private fun readFolder(folder: Path, recursive: Boolean): Map<String, String> =
    (if (recursive) Files.walk(folder) else Files.list(folder)).use { paths ->
        paths.filter { it.isRegularFile() }.toList().associate { folder.relativize(it).joinToString("/") to it.readText() }
    }
