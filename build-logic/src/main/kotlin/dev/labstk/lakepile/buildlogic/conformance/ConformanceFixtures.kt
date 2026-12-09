package dev.labstk.lakepile.buildlogic.conformance

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * The conformance fixtures as a Kotlin source.
 *
 * The fixtures are data files under `api/conformance`, written so that a program in any language
 * can read them. The Kotlin tests run on every target, and a test on the iOS simulator or on an
 * Android device cannot open a file of the repository. So the build turns the files into one
 * source that holds each of them as text. The files stay the truth: the source is made again
 * whenever one of them changes, and is never committed.
 */
internal object ConformanceFixtures {
    /**
     * How many characters one piece of a file's text holds. A class file cannot hold a string
     * constant of more than 65535 bytes, and a character takes up to three.
     */
    const val PIECE_LENGTH = 8000

    private const val HEX = "0123456789abcdef"

    /** The source that declares, in [packageName], the map of [files]: the path of each, with `/` between its parts, to its text. */
    fun source(
        packageName: String,
        files: Map<String, String>,
    ): String {
        val source = StringBuilder()
        source.append("// Generated from api/conformance by the task generateConformanceFixtures. Do not edit.\n")
        source.append("package ").append(packageName).append("\n\n")
        source.append("/** The files of `api/conformance`, each by its path below that directory, with `/` between the parts. */\n")
        source.append("internal val conformanceFixtureFiles: Map<String, String> =\n")
        if (files.isEmpty()) {
            source.append("    emptyMap()\n")
            return source.toString()
        }
        source.append("    mapOf(\n")
        for ((path, text) in files.toSortedMap()) {
            source.append("        \"").append(escaped(path)).append("\" to\n")
            source.append("            listOf(\n")
            for (piece in pieces(text)) source.append("                \"").append(escaped(piece)).append("\",\n")
            source.append("            ).joinToString(\"\"),\n")
        }
        source.append("    )\n")
        return source.toString()
    }

    /** [text] in pieces of at most [PIECE_LENGTH] characters, none of which ends between the two halves of a pair of surrogates. */
    private fun pieces(text: String): List<String> {
        // An empty file is one empty piece, so that the list in the source always has an item to take its type from.
        if (text.isEmpty()) return listOf("")
        val pieces = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + PIECE_LENGTH, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            pieces += text.substring(start, end)
            start = end
        }
        return pieces
    }

    /** [text] as it stands between the quotes of a Kotlin string: in plain ASCII, with nothing Kotlin would read as anything else. */
    private fun escaped(text: String): String {
        val literal = StringBuilder(text.length + 16)
        for (character in text) {
            when {
                character == '\\' || character == '"' || character == '$' -> {
                    literal.append('\\').append(character)
                }

                character == '\n' -> {
                    literal.append("\\n")
                }

                character == '\r' -> {
                    literal.append("\\r")
                }

                character == '\t' -> {
                    literal.append("\\t")
                }

                character.code in 0x20..0x7E -> {
                    literal.append(character)
                }

                else -> {
                    val code = character.code
                    literal.append("\\u")
                    literal.append(HEX[code shr 12 and 0xF])
                    literal.append(HEX[code shr 8 and 0xF])
                    literal.append(HEX[code shr 4 and 0xF])
                    literal.append(HEX[code and 0xF])
                }
            }
        }
        return literal.toString()
    }
}

/** Writes the fixture files below [fixtureDirectory] into one Kotlin source, for the tests of every target to read. */
@CacheableTask
abstract class GenerateConformanceFixturesTask : DefaultTask() {
    /** The fixture files to put into the source. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val fixtureFiles: ConfigurableFileCollection

    /** The directory the paths of the files are counted from: `api/conformance`. */
    @get:Internal
    abstract val fixtureDirectory: DirectoryProperty

    /** The package the source declares. */
    @get:Input
    abstract val packageName: Property<String>

    /** Where the source goes: a source directory of its own, with nothing else in it. */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val root = fixtureDirectory.get().asFile
        // A line break is a line feed, however the file was checked out.
        val files = fixtureFiles.files.associate { it.relativeTo(root).invariantSeparatorsPath to it.readText().replace("\r\n", "\n") }
        val directory = outputDirectory.get().asFile
        directory.deleteRecursively()
        val packageDirectory = packageName.get().split('.').fold(directory) { parent, part -> parent.resolve(part) }
        val target = packageDirectory.resolve("ConformanceFixtureFiles.kt")
        target.parentFile.mkdirs()
        target.writeText(ConformanceFixtures.source(packageName.get(), files))
    }
}
