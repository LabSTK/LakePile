package dev.labstk.lakepile

/**
 * Not product code. The build foundation needs one `internal` function to prove its harnesses
 * with: the fast test, the iOS simulator test and the fuzz target (which has to reach internals)
 * all call this one. The first phase that adds a real internal reader points them at that
 * reader and deletes this file.
 *
 * Returns how many of [bytes] have their highest bit set.
 */
internal fun countHighBitBytes(bytes: ByteArray): Int = bytes.count { it < 0 }
