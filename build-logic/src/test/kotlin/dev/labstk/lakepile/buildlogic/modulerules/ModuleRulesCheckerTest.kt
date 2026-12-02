package dev.labstk.lakepile.buildlogic.modulerules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Protects the two kinds of rule the module rule check enforces: which modules a module's main
 * code may depend on, and what the main code of a package may import or name.
 */
class ModuleRulesCheckerTest {
    private val rules =
        ModuleRules.parse(
            """
            module core:
            module local: core
            module client: core

            package core dev.example:           dev.example.wire
            package core dev.example.wire:
            package local dev.example:
            package local dev.example.engine:   dev.example.storage dev.example.cache
            package local dev.example.storage:  dev.example.cache
            package local dev.example.cache:    dev.example.engine dev.example.storage
            except  local dev.example.cache:    dev.example.engine.SystemAccess
            package client dev.example.client:

            only okio: local/dev.example.storage
            only javax.crypto: local/dev.example.storage
            only dev.example.wire: core/dev.example.wire client
            """.trimIndent(),
        )
    private val checker = ModuleRulesChecker(rules)

    private fun check(
        module: String,
        source: String,
    ): List<String> = checker.checkSource(module, "Example.kt", source).map { it.message }

    @Test
    fun `an allowed dependency passes`() {
        assertEquals(emptyList(), checker.checkDependencies("local", listOf(DeclaredDependency("commonMainApi", "core"))))
    }

    @Test
    fun `a dependency outside the allowed list fails`() {
        val violations = checker.checkDependencies("client", listOf(DeclaredDependency("commonMainImplementation", "local")))

        val message = violations.single().message
        assertTrue("client" in message && "local" in message && "commonMainImplementation" in message, message)
        assertTrue("core" in message, "the message says what is allowed: $message")
    }

    @Test
    fun `a module without a rule fails`() {
        val message = checker.checkDependencies("benchmarks", emptyList()).single().message

        assertTrue("benchmarks" in message && "module" in message, message)
    }

    @Test
    fun `an import of a forbidden package fails and says where`() {
        val message = check("local", "package dev.example.engine\n\nimport dev.example.storage.Segment\n").single()

        assertTrue("Example.kt:3" in message, message)
        assertTrue("dev.example.engine" in message && "dev.example.storage.Segment" in message, message)
    }

    @Test
    fun `a fully qualified name of a forbidden package fails`() {
        val message = check("local", "package dev.example.engine\nval s = dev.example.storage.Segment()").single()

        assertTrue("Example.kt:2" in message, message)
    }

    @Test
    fun `what the rules allow passes`() {
        val source = "package dev.example.storage\n\nimport dev.example.engine.StorageEngine\nimport okio.Path\n"

        assertEquals(emptyList(), check("local", source))
    }

    @Test
    fun `a subpackage follows the rule of its package`() {
        val message = check("local", "package dev.example.engine.operators\nimport dev.example.cache.Entry").single()

        assertTrue("dev.example.cache.Entry" in message, message)
    }

    @Test
    fun `an exception excuses exactly one name`() {
        assertEquals(emptyList(), check("local", "package dev.example.cache\nimport dev.example.engine.SystemAccess"))
        assertEquals(1, check("local", "package dev.example.cache\nimport dev.example.engine.SystemAccessor").size)
        assertEquals(1, check("local", "package dev.example.cache\nimport dev.example.engine.LocalLake").size)
    }

    @Test
    fun `a restricted name fails outside its places`() {
        val inEngine = check("local", "package dev.example.engine\nimport okio.Path").single()
        assertTrue("okio.Path" in inEngine && "dev.example.storage" in inEngine, inEngine)

        assertEquals(1, check("client", "package dev.example.client\nval c = javax.crypto.Cipher.getInstance(\"AES\")").size)
        assertEquals(emptyList(), check("local", "package dev.example.storage.files\nimport okio.Path"))
    }

    @Test
    fun `a name restricted to whole modules passes anywhere in them`() {
        assertEquals(emptyList(), check("client", "package dev.example.client\nimport dev.example.wire.QueryRequest"))
        assertEquals(1, check("local", "package dev.example.engine\nimport dev.example.wire.QueryRequest").size)
    }

    @Test
    fun `a package without a rule fails and says what to add`() {
        val message = check("local", "package dev.example.replication\nval x = 1").single()

        assertTrue("dev.example.replication" in message && "package local dev.example.replication" in message, message)
    }

    @Test
    fun `a file outside the packages of its module fails`() {
        assertEquals(1, check("client", "package dev.example.storage\nval x = 1").size)
        assertEquals(1, check("client", "val x = 1").size)
    }

    @Test
    fun `a longer name that only starts like a forbidden one passes`() {
        assertEquals(emptyList(), check("local", "package dev.example.engine\nimport dev.example.storageutil.Helper\nimport okiox.Thing"))
    }
}
