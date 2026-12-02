package dev.labstk.lakepile.buildlogic.modulerules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Protects the format of `gradle/module-rules.txt`: a later phase adds a line there, so a line
 * must mean exactly what it says, and a mistake in one must be reported with its line number.
 */
class ModuleRulesParserTest {
    @Test
    fun `every kind of line is read`() {
        val rules =
            ModuleRules.parse(
                """
                # a comment
                module core:
                module local: core   # may depend on core

                package core dev.example:           dev.example.wire
                package core dev.example.wire:
                package local dev.example:
                package local dev.example.engine:   dev.example.storage dev.example.cache
                package local dev.example.storage:
                package local dev.example.cache:    dev.example.engine
                except  local dev.example.cache:    dev.example.engine.SystemAccess

                only okio: local/dev.example.storage
                only dev.example.wire: core/dev.example.wire local
                """.trimIndent(),
            )

        assertEquals(setOf("core", "local"), rules.moduleNames)
        assertEquals(emptySet(), rules.allowedDependencies("core"))
        assertEquals(setOf("core"), rules.allowedDependencies("local"))

        val cache = rules.packagesOf("local").single { it.name == "dev.example.cache" }
        assertEquals(listOf("dev.example.engine"), cache.forbidden)
        assertEquals(listOf("dev.example.engine.SystemAccess"), cache.exceptions)

        val okio = rules.restrictedNames.single { it.name == "okio" }
        assertEquals(listOf(Place("local", "dev.example.storage")), okio.allowedPlaces)
        val wire = rules.restrictedNames.single { it.name == "dev.example.wire" }
        assertEquals(listOf(Place("core", "dev.example.wire"), Place("local", null)), wire.allowedPlaces)
    }

    @Test
    fun `an unknown kind of line is refused with its line number`() {
        val error = assertFailsWith<ModuleRulesException> { ModuleRules.parse("module core:\nmodul local: core") }
        assertTrue("line 2" in error.message!!, error.message)
        assertTrue("modul" in error.message!!, error.message)
    }

    @Test
    fun `a line without a colon is refused`() {
        val error = assertFailsWith<ModuleRulesException> { ModuleRules.parse("module core") }
        assertTrue("line 1" in error.message!!, error.message)
    }

    @Test
    fun `a dependency on a module that has no rule is refused`() {
        val error = assertFailsWith<ModuleRulesException> { ModuleRules.parse("module local: core") }
        assertTrue("core" in error.message!!, error.message)
    }

    @Test
    fun `a module declared twice is refused`() {
        val error = assertFailsWith<ModuleRulesException> { ModuleRules.parse("module core:\nmodule core:") }
        assertTrue("line 2" in error.message!!, error.message)
    }

    @Test
    fun `a package of an unknown module is refused`() {
        val error = assertFailsWith<ModuleRulesException> { ModuleRules.parse("package core dev.example:") }
        assertTrue("line 1" in error.message!!, error.message)
    }

    @Test
    fun `a package outside the root package of its module is refused`() {
        val error =
            assertFailsWith<ModuleRulesException> {
                ModuleRules.parse("module core:\npackage core dev.example:\npackage core org.other:")
            }
        assertTrue("org.other" in error.message!!, error.message)
    }

    @Test
    fun `an exception that excuses nothing is refused`() {
        val error =
            assertFailsWith<ModuleRulesException> {
                ModuleRules.parse(
                    "module core:\npackage core dev.example: dev.example.wire\nexcept core dev.example: dev.example.other.Thing",
                )
            }
        assertTrue("line 3" in error.message!!, error.message)
    }

    @Test
    fun `a restricted name needs at least one place`() {
        val error = assertFailsWith<ModuleRulesException> { ModuleRules.parse("module core:\nonly okio:") }
        assertTrue("line 2" in error.message!!, error.message)
    }
}
