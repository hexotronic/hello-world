package app.flowpilot.expression

/** Tree-walking interpreter. One instance per evaluation; not thread-safe. */
internal class Evaluator(
    private val env: Environment,
    private val functions: FunctionRegistry,
) {
    fun eval(node: Node): Value = when (node) {
        is Node.Literal -> node.value.let { if (it is Value.Arr || it is Value.Dict) it.deepCopy() else it }
        is Node.Template -> template(node)
        is Node.ArrayLiteral -> Value.Arr(node.items.mapTo(ArrayList(node.items.size)) { eval(it) })
        is Node.DictLiteral -> {
            val dict = Value.Dict()
            for (entry in node.entries) {
                val key = eval(entry.key).toText()
                dict.entries[key] = eval(entry.value)
                if (entry.convType != null) dict.convTypes[key] = entry.convType else dict.convTypes.remove(key)
            }
            dict
        }
        is Node.Variable -> variable(node.name)
        is Node.Unary -> unary(node)
        is Node.Binary -> binary(node)
        is Node.And -> eval(node.left).let { if (!it.truthy) it else eval(node.right) }
        is Node.Or -> eval(node.left).let { if (it.truthy) it else eval(node.right) }
        is Node.Conditional -> if (eval(node.condition).truthy) eval(node.ifTrue) else eval(node.ifFalse)
        is Node.Subscript -> Operators.subscript(eval(node.target), eval(node.index))
        is Node.Call -> call(node.name, node.args.map { eval(it) }, node.position)
    }

    private fun variable(name: String): Value = when (name) {
        "Now" -> Value.Num(env.now)
        "NaN" -> Value.Num(Double.NaN)
        else -> env.variable(name)
    }

    private fun call(name: String, args: List<Value>, position: Int): Value {
        val spec = functions[name] ?: throw EvaluationException("Unknown function '$name'", position)
        return spec.impl(args, CallContext(env, position))
    }

    private fun template(node: Node.Template): Value {
        val sb = StringBuilder()
        for (part in node.parts) {
            when (part) {
                is TemplatePart.Literal -> sb.append(part.text)
                is TemplatePart.Interpolation -> {
                    val value = eval(part.expr)
                    val formatted = if (part.function == null) value
                    else call(part.function, listOf(value) + part.args.map { Value.Text(it) }, part.position)
                    sb.append(formatted.toText())
                }
            }
        }
        return Value.Text(sb.toString())
    }

    private fun unary(node: Node.Unary): Value {
        val v = eval(node.operand)
        return when (node.op) {
            TokenType.MINUS -> Operators.negate(v)
            TokenType.PLUS -> Operators.toNumberValue(v)
            TokenType.PLUS_PLUS -> Value.Text(v.toText())
            TokenType.BANG -> Value.of(!v.truthy)
            TokenType.TILDE -> Operators.bitNot(v)
            TokenType.HASH -> Operators.length(v)
            else -> throw EvaluationException("Unsupported unary operator ${node.op.text}", node.position)
        }
    }

    private fun binary(node: Node.Binary): Value {
        val a = eval(node.left)
        val b = eval(node.right)
        val p = node.position
        // Automate: comparing different value types (e.g. number with text) always gives 0
        if (node.op in COMPARISONS && Operators.differentKinds(a, b)) return Value.of(false)
        return when (node.op) {
            TokenType.PLUS -> Operators.add(a, b, p)
            TokenType.MINUS -> Operators.subtract(a, b, p)
            TokenType.STAR -> Operators.multiply(a, b, p)
            TokenType.SLASH -> Operators.divide(a, b, p)
            TokenType.SLASH_SLASH -> Operators.integerDivide(a, b, p)
            TokenType.PERCENT -> Operators.remainder(a, b, p)
            TokenType.PLUS_PLUS -> Operators.concat(a, b)
            TokenType.EQ -> Value.of(Operators.compare(a, b) == 0)
            TokenType.NE -> Value.of(Operators.compare(a, b) != 0)
            TokenType.LT -> Value.of(Operators.compare(a, b)?.let { it < 0 } ?: false)
            TokenType.LE -> Value.of(Operators.compare(a, b)?.let { it <= 0 } ?: false)
            TokenType.GT -> Value.of(Operators.compare(a, b)?.let { it > 0 } ?: false)
            TokenType.GE -> Value.of(Operators.compare(a, b)?.let { it >= 0 } ?: false)
            TokenType.AMP -> Operators.bitAnd(a, b, p)
            TokenType.PIPE -> Operators.bitOr(a, b, p)
            TokenType.CARET -> Operators.bitXor(a, b, p)
            TokenType.SHL -> Operators.shiftLeft(a, b, p)
            TokenType.SHR -> Operators.shiftRight(a, b, p)
            TokenType.USHR -> Operators.unsignedShiftRight(a, b, p)
            else -> throw EvaluationException("Unsupported operator ${node.op.text}", p)
        }
    }
}

private val COMPARISONS = setOf(TokenType.EQ, TokenType.NE, TokenType.LT, TokenType.LE, TokenType.GT, TokenType.GE)
