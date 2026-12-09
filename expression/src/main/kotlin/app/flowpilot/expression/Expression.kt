package app.flowpilot.expression

/**
 * A parsed expression, ready to be evaluated many times.
 *
 * ```
 * val e = Expression.parse("valActivity = 1")
 * e.evaluate(MapEnvironment(mapOf("valActivity" to Value.of(1)))).truthy // true
 * ```
 */
class Expression private constructor(
    val source: String,
    private val root: Node,
    private val functions: FunctionRegistry,
) {
    fun evaluate(environment: Environment): Value = Evaluator(environment, functions).eval(root)

    /** True if the expression only consists of literals (no variables, functions or Now). */
    val isConstant: Boolean by lazy { constant(root) }

    /** Names of all user variables the expression reads (for editor hints). */
    val variables: Set<String> by lazy { LinkedHashSet<String>().also { collect(root, it) } }

    override fun toString(): String = "Expression($source)"

    companion object {
        /** Parses an expression typed with fx on. Blank source evaluates to null. */
        fun parse(source: String, functions: FunctionRegistry = FunctionRegistry.DEFAULT): Expression =
            Expression(source, Parser.parse(source, functions), functions)

        /**
         * Parses a fixed text value typed with fx off: the text is literal except for `{expr}`
         * interpolations (escape a brace with `\{`).
         */
        fun parseTemplate(text: String, functions: FunctionRegistry = FunctionRegistry.DEFAULT): Expression =
            Expression(text, Parser.parseTemplate(text, functions), functions)

        /** Evaluates [source] once; convenience for tests and previews. */
        fun eval(source: String, environment: Environment = MapEnvironment()): Value =
            parse(source).evaluate(environment)

        private fun constant(node: Node): Boolean = when (node) {
            is Node.Literal -> true
            is Node.Template -> node.parts.all { it is TemplatePart.Literal }
            is Node.ArrayLiteral -> node.items.all(::constant)
            is Node.DictLiteral -> node.entries.all { constant(it.key) && constant(it.value) }
            is Node.Unary -> constant(node.operand)
            is Node.Binary -> constant(node.left) && constant(node.right)
            is Node.And -> constant(node.left) && constant(node.right)
            is Node.Or -> constant(node.left) && constant(node.right)
            is Node.Conditional -> constant(node.condition) && constant(node.ifTrue) && constant(node.ifFalse)
            is Node.Subscript -> constant(node.target) && constant(node.index)
            is Node.Variable, is Node.Call -> false
        }

        private fun collect(node: Node, out: MutableSet<String>) {
            when (node) {
                is Node.Variable -> if (node.name != "Now" && node.name != "NaN") out += node.name
                is Node.Literal -> Unit
                is Node.Template -> node.parts.forEach { if (it is TemplatePart.Interpolation) collect(it.expr, out) }
                is Node.ArrayLiteral -> node.items.forEach { collect(it, out) }
                is Node.DictLiteral -> node.entries.forEach { collect(it.key, out); collect(it.value, out) }
                is Node.Unary -> collect(node.operand, out)
                is Node.Binary -> { collect(node.left, out); collect(node.right, out) }
                is Node.And -> { collect(node.left, out); collect(node.right, out) }
                is Node.Or -> { collect(node.left, out); collect(node.right, out) }
                is Node.Conditional -> { collect(node.condition, out); collect(node.ifTrue, out); collect(node.ifFalse, out) }
                is Node.Subscript -> { collect(node.target, out); collect(node.index, out) }
                is Node.Call -> node.args.forEach { collect(it, out) }
            }
        }
    }
}
