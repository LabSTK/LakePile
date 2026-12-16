package dev.labstk.lakepile.buildlogic.guide

/** A guide page or an example source that the snippet tasks cannot use as it is. */
class GuideSnippetException(
    message: String,
) : RuntimeException(message)

/**
 * How the guide gets its Kotlin snippets from tested example sources.
 *
 * An example source marks a region with two comment lines:
 *
 *     // snippet:start open-a-lake
 *     ...code...
 *     // snippet:end open-a-lake
 *
 * A guide page names the region between two HTML comments. Whatever stands between them is
 * replaced by the region's code in a `kotlin` block:
 *
 *     <!-- snippet: QuickStartExample.kt#open-a-lake -->
 *     <!-- /snippet -->
 *
 * Kotlin anywhere else in a guide page is refused: it would be code nobody ran. So that Kotlin
 * can be recognised, every other code block has to be a fenced block that names its language
 * (`text` when it has none). A fenced block without a language and an indented code block are
 * refused, because either could hold Kotlin.
 *
 * This reads Markdown line by line and is not a full Markdown parser. Where it is unsure whether
 * indented lines are a code block, it refuses them: the page is then written with a fence.
 */
object GuideSnippets {
    private val startMarker = Regex("""^\s*// snippet:start (\S+)\s*$""")
    private val endMarker = Regex("""^\s*// snippet:end (\S+)\s*$""")
    private val includeMarker = Regex("""^\s*<!-- snippet: ([^#\s]+)#(\S+) -->\s*$""")
    private val closingMarker = Regex("""^\s*<!-- /snippet -->\s*$""")
    private val fence = Regex("""^\s*(```+|~~~+)(.*)$""")
    private val privateFunction =
        Regex("""^\s*private\s+(?:\w+\s+)*fun\s+(?:<[^>]*>\s*)?(?:[\w.<>?, ]+\.)?(\w+)\s*\(""")
    private val languageName = Regex("""[A-Za-z0-9_+#-]+""")
    private val kotlinLanguages = setOf("kotlin", "kt", "kts")
    private val listItem = Regex("""^(\s*(?:[-*+]|\d{1,9}[.)])\s+)\S.*$""")
    private const val CODE_BLOCK_INDENTATION = 4
    private const val TAB_WIDTH = 4

    /**
     * The marked regions of one example source: region name to code, without the common indentation.
     *
     * A region that calls a private function of the source is refused: whoever copies the snippet
     * from the guide does not have that function. One that shows the function itself may call it.
     */
    fun regionsOf(
        fileName: String,
        source: String,
    ): Map<String, String> {
        val finished = LinkedHashMap<String, String>()
        val open = LinkedHashMap<String, MutableList<String>>()
        for ((index, line) in lines(source).withIndex()) {
            val start = startMarker.matchEntire(line)
            val end = endMarker.matchEntire(line)
            when {
                start != null -> {
                    val name = start.groupValues[1]
                    if (name in open || name in finished) fail("$fileName:${index + 1}: region '$name' is marked twice in this file")
                    open[name] = ArrayList()
                }

                end != null -> {
                    val name = end.groupValues[1]
                    val code = open.remove(name) ?: fail("$fileName:${index + 1}: region '$name' ends here but was never started")
                    finished[name] = withoutCommonIndentation(code)
                }

                else -> {
                    open.values.forEach { it += line }
                }
            }
        }
        open.keys.firstOrNull()?.let { fail("$fileName: region '$it' is started with '// snippet:start $it' and never ended") }
        val helpers = helpersIn(source)
        for ((name, code) in finished) {
            val called = (helpers - helpersIn(code)).firstOrNull { Regex("""\b$it\s*[({]""").containsMatchIn(code) } ?: continue
            fail("$fileName: region '$name' calls '$called', a private function of the example that a reader of the guide does not have")
        }
        return finished
    }

    /**
     * Returns [page] with every snippet filled in from [regions] (file name, then region name).
     * A page that is up to date comes back unchanged.
     */
    fun render(
        pagePath: String,
        page: String,
        regions: Map<String, Map<String, String>>,
    ): String {
        val input = lines(page)
        val output = ArrayList<String>()
        // Where the text of each open list item starts, the innermost last. A code block inside
        // a list item is indented from there, not from the margin.
        val listItems = ArrayList<Int>()
        var afterBlankLine = true
        var index = 0
        while (index < input.size) {
            val line = input[index]
            val include = includeMarker.matchEntire(line)
            val fenceStart = fence.matchEntire(line)
            when {
                include != null -> {
                    val (file, region) = include.destructured
                    val next =
                        (index + 1 until input.size).firstOrNull {
                            closingMarker.matches(input[it]) ||
                                includeMarker.matches(input[it])
                        }
                    val closing = next?.takeIf { closingMarker.matches(input[it]) }
                    if (closing == null) fail("$pagePath:${index + 1}: this snippet is never closed with '<!-- /snippet -->'")
                    val fileRegions = regions[file] ?: fail("$pagePath:${index + 1}: there is no example source named '$file'")
                    val code =
                        fileRegions[region]
                            ?: fail("$pagePath:${index + 1}: '$file' has no region '$region' (mark it with '// snippet:start $region')")
                    output += line
                    output += "```kotlin"
                    output += code.split("\n")
                    output += "```"
                    output += input[closing]
                    index = closing + 1
                    afterBlankLine = false
                }

                closingMarker.matches(line) -> {
                    fail(
                        "$pagePath:${index + 1}: this '<!-- /snippet -->' closes nothing: " +
                            "there is no '<!-- snippet: File.kt#region -->' before it",
                    )
                }

                fenceStart != null -> {
                    val (marker, information) = fenceStart.destructured
                    val language = languageName.find(information)?.value?.lowercase()
                    if (language == null) {
                        fail(
                            "$pagePath:${index + 1}: this code block does not name its language, " +
                                "so it could hold Kotlin that nobody ran. " +
                                "Name the language after the fence; for plain text write '```text'",
                        )
                    }
                    if (language in kotlinLanguages) {
                        fail(
                            "$pagePath:${index + 1}: Kotlin code in the guide must come from a tested example. " +
                                "Put it in an example source and include it with '<!-- snippet: File.kt#region -->'",
                        )
                    }
                    // Copy the block as it is, up to the line that closes it.
                    val closing = (index + 1 until input.size).firstOrNull { input[it].trim() == marker } ?: (input.size - 1)
                    output += input.subList(index, closing + 1)
                    index = closing + 1
                    afterBlankLine = false
                }

                line.isBlank() -> {
                    output += line
                    index++
                    afterBlankLine = true
                }

                else -> {
                    val indentation = indentationOf(line)
                    while (listItems.isNotEmpty() && indentation < listItems.last()) listItems.removeLast()
                    if (afterBlankLine && indentation >= (listItems.lastOrNull() ?: 0) + CODE_BLOCK_INDENTATION) {
                        fail(
                            "$pagePath:${index + 1}: this is an indented code block, which could hold Kotlin that nobody ran. " +
                                "Write it as a fenced block that names its language; for plain text write '```text'",
                        )
                    }
                    listItem.matchEntire(line)?.let { listItems += indentationOf(it.groupValues[1] + "x") }
                    output += line
                    index++
                    afterBlankLine = false
                }
            }
        }
        return output.joinToString("\n")
    }

    /** The names of the private functions that [source] declares. */
    private fun helpersIn(source: String): Set<String> =
        lines(source).mapNotNullTo(LinkedHashSet()) { line ->
            privateFunction.find(line)?.groupValues?.get(1)
        }

    /** The column the text of [line] starts in, with a tab reaching to the next multiple of four. */
    private fun indentationOf(line: String): Int {
        var column = 0
        for (char in line) {
            when (char) {
                ' ' -> column++
                '\t' -> column += TAB_WIDTH - column % TAB_WIDTH
                else -> return column
            }
        }
        return column
    }

    private fun lines(text: String): List<String> = text.replace("\r\n", "\n").split("\n")

    private fun withoutCommonIndentation(code: List<String>): String {
        val kept = code.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        val indentation = kept.filter { it.isNotBlank() }.minOfOrNull { line -> line.length - line.trimStart().length } ?: 0
        return kept.joinToString("\n") { if (it.isBlank()) "" else it.drop(indentation) }
    }

    private fun fail(message: String): Nothing = throw GuideSnippetException(message)
}
