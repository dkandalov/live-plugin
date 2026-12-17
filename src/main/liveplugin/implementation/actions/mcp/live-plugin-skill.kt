// AI content: slop
package liveplugin.implementation.actions.mcp

import com.intellij.mcpserver.mcpFail
import liveplugin.implementation.KotlinExamples
import java.nio.file.FileSystemNotFoundException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText

private const val skillResourcePath = "liveplugin"
private const val guidesFolder = "guides"
private const val examplesFolder = "examples"

/**
 * Returns files of LivePlugin skill for AI agents by their path relative to SKILL.md:
 *  - SKILL.md, in which placeholders are replaced with the path of live plugins and the list of guides,
 *  - guides from the "guides" folder next to SKILL.md
 *    (if there are no guides, the "Guides" section is removed from SKILL.md),
 *  - Kotlin examples, because guides link to them.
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
    val skillText = readResource("$skillResourcePath/SKILL.md")
        .replace("{{livePluginsPath}}", livePluginsPath)
        .let { if (guides.isEmpty()) it.substringBefore("\n## Guides\n") + "\n" else it.replace("{{guides}}", guideList) }

    val examples = KotlinExamples.all.flatMap { example ->
        example.filePaths.map { filePath ->
            "$examplesFolder/${example.pluginId}/$filePath" to readResource("${example.path}${example.pluginId}/$filePath")
        }
    }
    return linkedMapOf("SKILL.md" to skillText) +
        guides.mapKeys { (fileName, _) -> "$guidesFolder/$fileName" } +
        examples
}

internal fun readSkillFile(path: String, files: Map<String, String>): String {
    val normalisedPath = path.trim().removePrefix("./").removePrefix("/")
    if (normalisedPath.isEmpty()) return files.getValue("SKILL.md").withoutFrontMatter()
    return files[normalisedPath]
        ?: files["$guidesFolder/$normalisedPath"]
        ?: files["$guidesFolder/$normalisedPath.md"]
        ?: mcpFail("No LivePlugin skill file at '$path'. Available paths:\n" + files.keys.joinToString("\n"))
}

private fun String.withoutFrontMatter(): String =
    if (!startsWith("---\n")) this
    else substringAfter("\n---\n").trimStart()

private fun readResource(path: String): String =
    KotlinExamples::class.java.classLoader.getResourceAsStream(path)?.use { it.readBytes().decodeToString() }
        ?: error("Couldn't find resource '$path'")

/**
 * Returns text of files in the resource folder (not recursively) by file name.
 * Works with resources in a jar and in a folder (e.g. in tests).
 */
private fun readResourceFolder(path: String): Map<String, String> {
    val uri = KotlinExamples::class.java.classLoader.getResource(path)?.toURI() ?: return emptyMap()
    return if (uri.scheme == "jar") {
        val fileSystem = try {
            FileSystems.getFileSystem(uri)
        } catch (_: FileSystemNotFoundException) {
            FileSystems.newFileSystem(uri, emptyMap<String, Any>())
        }
        readFolder(fileSystem.getPath("/$path"))
    } else {
        readFolder(Path.of(uri))
    }
}

private fun readFolder(folder: Path): Map<String, String> =
    Files.list(folder).use { paths ->
        paths.filter { it.isRegularFile() }.toList().associate { it.name to it.readText() }
    }
