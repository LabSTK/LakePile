package dev.labstk.lakepile.buildlogic.modulerules

/** A qualified name that a source file imports or mentions, with the line it starts on. */
data class NameUse(
    val name: String,
    val line: Int,
)

/** The package a source file declares (empty for the default package) and the names its code uses. */
class SourceNames(
    val packageName: String,
    val uses: List<NameUse>,
)

/**
 * Reads the names that the code of a Kotlin (or Java) source file imports or mentions.
 *
 * A name is a chain of identifiers joined by dots that does not hang off another value, so
 * `okio.Path` is one and the `okio` in `registry.okio` is not. Comments and the text of string
 * literals are skipped; the code inside a string template is read. This is a lexer, not a
 * compiler: it sees what is written, so it cannot follow a type alias declared elsewhere.
 */
fun readSourceNames(source: String): SourceNames = SourceLexer(source).read()

private class SourceLexer(
    private val source: String,
) {
    private var position = 0
    private var line = 1

    private val uses = ArrayList<NameUse>()
    private var packageName: String? = null
    private var packageNameIsNext = false

    // The chain of identifiers being read, if any.
    private var chain: MutableList<String>? = null
    private var chainLine = 0
    private var chainIsMember = false
    private var chainAwaitsSegment = false
    private var nextIdentifierIsMember = false

    fun read(): SourceNames {
        readCode(untilClosingBrace = false)
        endChain()
        return SourceNames(packageName.orEmpty(), uses)
    }

    private fun readCode(untilClosingBrace: Boolean) {
        var depth = 0
        while (position < source.length) {
            val char = source[position]
            when {
                char == '\n' -> {
                    line++
                    position++
                }

                char.isWhitespace() -> {
                    position++
                }

                startsWith("//") -> {
                    skipLineComment()
                }

                startsWith("/*") -> {
                    skipBlockComment()
                }

                char == '"' -> {
                    other()
                    readString()
                }

                char == '\'' -> {
                    other()
                    skipCharLiteral()
                }

                char == '`' -> {
                    readBacktickedIdentifier()
                }

                char.isLetter() || char == '_' || char == '$' -> {
                    identifier(readWhile { it.isLetterOrDigit() || it == '_' || it == '$' })
                }

                char.isDigit() -> {
                    other()
                    skipNumber()
                }

                startsWith("..") -> {
                    // A range (`a..b`, `a..<b`) or Java's `...`: an operator, not a member access.
                    other()
                    while (position < source.length && source[position] == '.') position++
                }

                char == '.' -> {
                    dot()
                    position++
                }

                startsWith("::") -> {
                    other()
                    nextIdentifierIsMember = true
                    position += 2
                }

                char == '{' -> {
                    other()
                    depth++
                    position++
                }

                char == '}' -> {
                    other()
                    if (depth == 0 && untilClosingBrace) return
                    depth--
                    position++
                }

                else -> {
                    other()
                    position++
                }
            }
        }
    }

    private fun identifier(text: String) {
        val current = chain
        if (current != null && chainAwaitsSegment) {
            current += text
            chainAwaitsSegment = false
            return
        }
        endChain()
        chain = mutableListOf(text)
        chainLine = line
        chainIsMember = nextIdentifierIsMember
        nextIdentifierIsMember = false
    }

    private fun dot() {
        if (chain != null && !chainAwaitsSegment) {
            chainAwaitsSegment = true
        } else {
            endChain()
            nextIdentifierIsMember = true
        }
    }

    /** Anything that is neither an identifier nor a dot ends the chain being read. */
    private fun other() {
        endChain()
        nextIdentifierIsMember = false
    }

    private fun endChain() {
        val current = chain ?: return
        chain = null
        chainAwaitsSegment = false
        if (chainIsMember) return
        val name = current.joinToString(".")
        when {
            packageNameIsNext -> {
                packageName = name
                packageNameIsNext = false
            }

            name == "package" && packageName == null -> {
                packageNameIsNext = true
            }

            else -> {
                uses += NameUse(name, chainLine)
            }
        }
    }

    private fun readString() {
        val raw = startsWith("\"\"\"")
        position += if (raw) 3 else 1
        while (position < source.length) {
            val char = source[position]
            when {
                char == '\n' -> {
                    line++
                    position++
                    if (!raw) return // an unterminated string: stop at the end of its line
                }

                !raw && char == '\\' -> {
                    position += 2
                }

                startsWith("\${") -> {
                    position += 2
                    readCode(untilClosingBrace = true)
                    endChain()
                    position++ // the closing brace
                }

                raw && startsWith("\"\"\"") -> {
                    position += 3
                    while (position < source.length && source[position] == '"') position++ // quotes that belong to the text
                    return
                }

                !raw && char == '"' -> {
                    position++
                    return
                }

                else -> {
                    position++
                }
            }
        }
    }

    private fun skipCharLiteral() {
        // 'a', '\n', 'A', '"': find the closing quote close by, or treat the quote as punctuation.
        var end = position + 1
        while (end < source.length && end - position <= MAX_CHAR_LITERAL_LENGTH && source[end] != '\n') {
            if (source[end] == '\\') {
                end += 2
                continue
            }
            if (source[end] == '\'') {
                position = end + 1
                return
            }
            end++
        }
        position++
    }

    private fun readBacktickedIdentifier() {
        val end = source.indexOf('`', position + 1)
        if (end < 0 || '\n' in source.substring(position, end)) {
            other()
            position++
            return
        }
        val text = source.substring(position + 1, end)
        position = end + 1
        identifier(text)
    }

    private fun skipNumber() {
        readWhile { it.isLetterOrDigit() || it == '_' }
        if (position + 1 < source.length && source[position] == '.' && source[position + 1].isDigit()) {
            position++
            readWhile { it.isLetterOrDigit() || it == '_' }
        }
    }

    private fun skipLineComment() {
        while (position < source.length && source[position] != '\n') position++
    }

    private fun skipBlockComment() {
        var depth = 0
        while (position < source.length) {
            when {
                startsWith("/*") -> {
                    depth++
                    position += 2
                }

                startsWith("*/") -> {
                    depth--
                    position += 2
                    if (depth == 0) return
                }

                else -> {
                    if (source[position] == '\n') line++
                    position++
                }
            }
        }
    }

    private fun startsWith(text: String): Boolean = source.startsWith(text, position)

    private inline fun readWhile(accept: (Char) -> Boolean): String {
        val start = position
        while (position < source.length && accept(source[position])) position++
        return source.substring(start, position)
    }

    private companion object {
        const val MAX_CHAR_LITERAL_LENGTH = 12
    }
}
