package dev.labstk.lakepile.buildlogic.modulerules

/** A mistake in the rules file. The message names the line and says what is wrong with it. */
class ModuleRulesException(
    message: String,
) : RuntimeException(message)

/**
 * A package of a module, with the names its main code must not import or mention.
 *
 * [forbidden] and [exceptions] are name prefixes: `dev.example.storage` covers that package and
 * everything in it. An exception excuses one name that a forbidden prefix would catch.
 */
data class PackageRule(
    val name: String,
    val forbidden: List<String>,
    val exceptions: List<String>,
)

/** A whole module, or one package of it (with its subpackages). */
data class Place(
    val module: String,
    val packageName: String?,
) {
    override fun toString(): String = if (packageName == null) module else "$module/$packageName"
}

/** A name prefix that may be imported or mentioned only in [allowedPlaces]. */
data class RestrictedName(
    val name: String,
    val allowedPlaces: List<Place>,
)

/**
 * The rules between modules and between packages, as read from `gradle/module-rules.txt`.
 * The format is described at the top of that file.
 */
class ModuleRules private constructor(
    private val dependencies: Map<String, Set<String>>,
    private val packages: Map<String, List<PackageRule>>,
    val restrictedNames: List<RestrictedName>,
) {
    val moduleNames: Set<String> get() = dependencies.keys

    /** The modules that the main code of [module] may depend on. */
    fun allowedDependencies(module: String): Set<String> = dependencies.getValue(module)

    /** The declared packages of [module], the root package (the shortest name) first. */
    fun packagesOf(module: String): List<PackageRule> = packages[module].orEmpty()

    /**
     * The declared package that a file in [packageName] belongs to, or null when there is none.
     *
     * The root package of a module owns only the files directly in it, so that every package
     * below it needs a line of its own. Any other declared package owns its subpackages too.
     */
    fun ownerOf(
        module: String,
        packageName: String,
    ): PackageRule? {
        val declared = packagesOf(module)
        val root = declared.firstOrNull() ?: return null
        val owner = declared.filter { covers(it.name, packageName) }.maxByOrNull { it.name.length } ?: return null
        return if (owner == root && packageName != root.name) null else owner
    }

    companion object {
        /** True when [name] is [prefix] itself or lies below it: `a.b` covers `a.b` and `a.b.C`, not `a.bc`. */
        fun covers(
            prefix: String,
            name: String,
        ): Boolean = name == prefix || name.startsWith("$prefix.")

        fun parse(text: String): ModuleRules = Parser().parse(text)
    }

    private class Parser {
        private val dependencies = LinkedHashMap<String, Set<String>>()
        private val dependencyLines = HashMap<String, Int>()
        private val packages = LinkedHashMap<String, MutableList<PackageRule>>()
        private val packageLines = HashMap<Pair<String, String>, Int>()
        private val restricted = ArrayList<RestrictedName>()

        fun parse(text: String): ModuleRules {
            val lines = text.lines().mapIndexed { index, line -> index + 1 to line.substringBefore('#').trim() }
            val statements = lines.filter { it.second.isNotEmpty() }.map { (number, line) -> split(number, line) }

            // Modules first, so that the other lines may come in any order.
            statements.filter { it.keyword == "module" }.forEach(::module)
            for ((module, allowed) in dependencies) {
                val unknown = allowed.firstOrNull { it !in dependencies }
                if (unknown !=
                    null
                ) {
                    fail(
                        dependencyLines.getValue(module),
                        "module '$module' may depend on '$unknown', but there is no 'module $unknown:' line",
                    )
                }
            }
            statements.filter { it.keyword == "package" }.forEach(::packageRule)
            checkRootPackages()
            statements.filter { it.keyword == "except" }.forEach(::exception)
            statements.filter { it.keyword == "only" }.forEach(::restrictedName)

            val sorted = packages.mapValues { (_, rules) -> rules.sortedBy { it.name.length } }
            return ModuleRules(dependencies, sorted, restricted)
        }

        private class Statement(
            val line: Int,
            val keyword: String,
            val subject: List<String>,
            val items: List<String>,
        )

        private fun split(
            number: Int,
            line: String,
        ): Statement {
            if (':' !in line) fail(number, "expected '<kind> <subject>: <items>', but there is no ':' in '$line'")
            val head = line.substringBefore(':').trim().split(Regex("\\s+"))
            val items =
                line
                    .substringAfter(':')
                    .trim()
                    .split(Regex("\\s+"))
                    .filter { it.isNotEmpty() }
            val keyword = head.first()
            if (keyword !in KEYWORDS) fail(number, "unknown kind of line '$keyword' (expected one of: ${KEYWORDS.joinToString()})")
            return Statement(number, keyword, head.drop(1), items)
        }

        private fun module(statement: Statement) {
            val name = statement.subject.singleOrNull() ?: fail(statement.line, "expected 'module <module>: <module> ...'")
            if (name in dependencies) fail(statement.line, "module '$name' already has a rule")
            dependencies[name] = statement.items.toSet()
            dependencyLines[name] = statement.line
        }

        private fun packageRule(statement: Statement) {
            val (module, name) = moduleAndPackage(statement)
            val declared = packages.getOrPut(module) { ArrayList() }
            if (declared.any { it.name == name }) fail(statement.line, "package '$name' of module '$module' already has a rule")
            declared += PackageRule(name, statement.items, emptyList())
            packageLines[module to name] = statement.line
        }

        /** The shortest package of a module is its root package; the others must lie below it. */
        private fun checkRootPackages() {
            for ((module, declared) in packages) {
                val root = declared.minBy { it.name.length }
                val outside = declared.firstOrNull { !covers(root.name, it.name) } ?: continue
                fail(
                    packageLines.getValue(module to outside.name),
                    "package '${outside.name}' is outside '${root.name}', the root package of module '$module'",
                )
            }
        }

        private fun exception(statement: Statement) {
            val (module, name) = moduleAndPackage(statement)
            val declared = packages[module].orEmpty()
            val index = declared.indexOfFirst { it.name == name }
            if (index < 0) fail(statement.line, "there is no 'package $module $name:' line for this exception")
            val rule = declared[index]
            val pointless = statement.items.firstOrNull { item -> rule.forbidden.none { covers(it, item) } }
            if (pointless !=
                null
            ) {
                fail(statement.line, "'$pointless' is not forbidden for package '$name', so the exception excuses nothing")
            }
            if (statement.items.isEmpty()) fail(statement.line, "an exception needs at least one name")
            packages.getValue(module)[index] = rule.copy(exceptions = rule.exceptions + statement.items)
        }

        private fun restrictedName(statement: Statement) {
            val name = statement.subject.singleOrNull() ?: fail(statement.line, "expected 'only <name>: <module>[/<package>] ...'")
            if (statement.items.isEmpty()) fail(statement.line, "'only $name:' needs at least one place where the name may be used")
            val places =
                statement.items.map { item ->
                    val module = item.substringBefore('/')
                    if (module !in dependencies) fail(statement.line, "there is no 'module $module:' line")
                    Place(module, item.substringAfter('/', "").ifEmpty { null })
                }
            restricted += RestrictedName(name, places)
        }

        private fun moduleAndPackage(statement: Statement): Pair<String, String> {
            if (statement.subject.size != 2) fail(statement.line, "expected '${statement.keyword} <module> <package>: <name> ...'")
            val (module, name) = statement.subject
            if (module !in dependencies) fail(statement.line, "there is no 'module $module:' line")
            return module to name
        }

        private fun fail(
            line: Int,
            message: String,
        ): Nothing = throw ModuleRulesException("module rules, line $line: $message")

        private companion object {
            val KEYWORDS = listOf("module", "package", "except", "only")
        }
    }
}
