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
 * A `kotlin` block anywhere else in a guide page is refused: it would be code nobody ran.
 */
object GuideSnippets {
    private val startMarker = Regex("""^\s*// snippet:start (\S+)\s*$""")
    private val endMarker = Regex("""^\s*// snippet:end (\S+)\s*$""")
    private val includeMarker = Regex("""^\s*<!-- snippet: ([^#\s]+)#(\S+) -->\s*$""")
    private val closingMarker = Regex("""^\s*<!-- /snippet -->\s*$""")
    private val fence = Regex("""^\s*(```+|~~~+)\s*(\S*).*$""")

    /** The marked regions of one example source: region name to code, without the common indentation. */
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
        var index = 0
        while (index < input.size) {
            val line = input[index]
            val include = includeMarker.matchEntire(line)
            val fenceStart = fence.matchEntire(line)
            when {
                include != null -> {
                    val (file, region) = include.destructured
                    val closing = (index + 1 until input.size).firstOrNull { closingMarker.matches(input[it]) }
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
                }

                fenceStart != null -> {
                    val (marker, language) = fenceStart.destructured
                    if (language.equals("kotlin", ignoreCase = true) || language.equals("kt", ignoreCase = true)) {
                        fail(
                            "$pagePath:${index + 1}: Kotlin code in the guide must come from a tested example. " +
                                "Put it in an example source and include it with '<!-- snippet: File.kt#region -->'",
                        )
                    }
                    // Copy the block as it is, up to the line that closes it.
                    val closing = (index + 1 until input.size).firstOrNull { input[it].trim() == marker } ?: (input.size - 1)
                    output += input.subList(index, closing + 1)
                    index = closing + 1
                }

                else -> {
                    output += line
                    index++
                }
            }
        }
        return output.joinToString("\n")
    }

    private fun lines(text: String): List<String> = text.replace("\r\n", "\n").split("\n")

    private fun withoutCommonIndentation(code: List<String>): String {
        val kept = code.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        val indentation = kept.filter { it.isNotBlank() }.minOfOrNull { line -> line.length - line.trimStart().length } ?: 0
        return kept.joinToString("\n") { if (it.isBlank()) "" else it.drop(indentation) }
    }

    private fun fail(message: String): Nothing = throw GuideSnippetException(message)
}
