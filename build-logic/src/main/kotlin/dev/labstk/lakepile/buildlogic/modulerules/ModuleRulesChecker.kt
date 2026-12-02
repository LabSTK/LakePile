package dev.labstk.lakepile.buildlogic.modulerules

/** A dependency on another module of this build, declared in a main (not test) configuration. */
data class DeclaredDependency(
    val configuration: String,
    val module: String,
)

/** One broken rule. The message says where it is, which rule it breaks and what is allowed. */
data class Violation(
    val message: String,
)

/** Checks one module against [rules]: what it depends on, and what its main sources import or name. */
class ModuleRulesChecker(
    private val rules: ModuleRules,
) {
    fun checkDependencies(
        module: String,
        declared: List<DeclaredDependency>,
    ): List<Violation> {
        if (module !in rules.moduleNames) {
            return listOf(
                Violation("module '$module' has no rule: add a 'module $module: <modules it may depend on>' line to $RULES_FILE"),
            )
        }
        val allowed = rules.allowedDependencies(module)
        return declared.filter { it.module !in allowed }.map {
            val allowedText = if (allowed.isEmpty()) "no module of this build" else allowed.joinToString()
            Violation(
                "module '$module' depends on module '${it.module}' (configuration '${it.configuration}'), " +
                    "which its rule does not allow. Allowed: $allowedText (rule 'module $module' in $RULES_FILE)",
            )
        }
    }

    fun checkSource(
        module: String,
        path: String,
        source: String,
    ): List<Violation> {
        if (module !in rules.moduleNames) return emptyList() // reported once, by checkDependencies
        val names = readSourceNames(source)
        val violations = ArrayList<Violation>()

        val owner = rules.ownerOf(module, names.packageName)
        if (owner == null) {
            val shown = names.packageName.ifEmpty { "(none)" }
            violations +=
                Violation(
                    "$path: package $shown has no rule in module '$module': add a line " +
                        "'package $module ${names.packageName.ifEmpty { "<package>" }}: <names it must not use>' to $RULES_FILE",
                )
        }

        for (use in names.uses) {
            if (owner != null) {
                val forbidden = owner.forbidden.firstOrNull { ModuleRules.covers(it, use.name) }
                if (forbidden != null && owner.exceptions.none { ModuleRules.covers(it, use.name) }) {
                    violations +=
                        Violation(
                            "$path:${use.line}: package ${owner.name} must not use ${use.name} " +
                                "($forbidden is forbidden by rule 'package $module ${owner.name}' in $RULES_FILE)",
                        )
                }
            }
            for (restricted in rules.restrictedNames) {
                if (!ModuleRules.covers(restricted.name, use.name)) continue
                if (restricted.allowedPlaces.any { it.contains(module, names.packageName) }) continue
                violations +=
                    Violation(
                        "$path:${use.line}: ${use.name} may be used only in ${restricted.allowedPlaces.joinToString()} " +
                            "(rule 'only ${restricted.name}' in $RULES_FILE)",
                    )
            }
        }
        return violations
    }

    private fun Place.contains(
        module: String,
        packageName: String,
    ): Boolean = this.module == module && (this.packageName == null || ModuleRules.covers(this.packageName, packageName))

    companion object {
        const val RULES_FILE = "gradle/module-rules.txt"
    }
}
