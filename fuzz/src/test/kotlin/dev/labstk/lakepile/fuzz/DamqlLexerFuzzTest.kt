package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.damql.TokenKind
import dev.labstk.lakepile.damql.tokens
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Protects the cutting of a query text into tokens against hostile text: whatever the text is,
 * it ends in the `End` token or in one fault, and every token and the fault lie inside the text,
 * one after the other. An exception, a hang or an exhausted stack is a finding.
 *
 * One target per class: in fuzzing mode Jazzer fuzzes one target in each JVM.
 */
class DamqlLexerFuzzTest {
    @FuzzTest
    fun cutsATextIntoTokensOrRefusesIt(data: ByteArray) {
        val text = textOf(data)

        val (tokens, fault) = tokens(text)

        var position = 0
        for (token in tokens) {
            assertTrue(token.start >= position && token.end >= token.start && token.end <= text.length, "a token lies outside its place")
            position = token.end
        }
        if (fault == null) {
            assertEquals(TokenKind.End, tokens.last().kind, "a text without a fault ends in the End token")
            assertEquals(text.length, tokens.last().start)
        } else {
            assertTrue(fault.start >= position && fault.end >= fault.start && fault.end <= text.length, "the fault lies outside its place")
        }
    }
}
