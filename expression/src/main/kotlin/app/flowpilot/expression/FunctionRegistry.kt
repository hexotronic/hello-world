package app.flowpilot.expression

/** A built-in function. [maxArgs] = -1 means any number of arguments. */
class FunctionSpec(
    val name: String,
    val minArgs: Int,
    val maxArgs: Int,
    val description: String,
    val impl: (args: List<Value>, call: CallContext) -> Value,
) {
    fun arityText(): String = when {
        maxArgs < 0 -> "at least $minArgs argument${if (minArgs == 1) "" else "s"}"
        minArgs == maxArgs -> "$minArgs argument${if (minArgs == 1) "" else "s"}"
        else -> "$minArgs to $maxArgs arguments"
    }
}

/** Passed to function implementations: the environment plus the call position for errors. */
class CallContext(val environment: Environment, val position: Int?) {
    fun fail(message: String): Nothing = throw EvaluationException(message, position)
}

/** Lookup of functions by name. Function names are case-sensitive, as in Automate. */
class FunctionRegistry(specs: Collection<FunctionSpec>) {
    private val byName: Map<String, FunctionSpec> = specs.associateBy { it.name }

    init {
        require(byName.size == specs.size) { "Duplicate function names" }
    }

    operator fun get(name: String): FunctionSpec? = byName[name]

    val names: Set<String> get() = byName.keys

    fun plus(more: Collection<FunctionSpec>) = FunctionRegistry(byName.values + more)

    companion object {
        val DEFAULT: FunctionRegistry by lazy { FunctionRegistry(Builtins.all + MoreBuiltins.all) }
    }
}
