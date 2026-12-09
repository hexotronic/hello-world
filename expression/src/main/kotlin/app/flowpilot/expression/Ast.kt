package app.flowpilot.expression

/** Syntax tree of an expression. [position] is the source offset used in error messages. */
internal sealed class Node(val position: Int) {
    class Literal(val value: Value, position: Int) : Node(position)

    /** Text with interpolations: `"Sum: {a+b}"` or a fixed-value template. */
    class Template(val parts: List<TemplatePart>, position: Int) : Node(position)

    class ArrayLiteral(val items: List<Node>, position: Int) : Node(position)

    class DictLiteral(val entries: List<DictEntry>, position: Int) : Node(position)

    class Variable(val name: String, position: Int) : Node(position)

    class Unary(val op: TokenType, val operand: Node, position: Int) : Node(position)

    class Binary(val op: TokenType, val left: Node, val right: Node, position: Int) : Node(position)

    class And(val left: Node, val right: Node, position: Int) : Node(position)

    class Or(val left: Node, val right: Node, position: Int) : Node(position)

    class Conditional(val condition: Node, val ifTrue: Node, val ifFalse: Node, position: Int) : Node(position)

    class Subscript(val target: Node, val index: Node, position: Int) : Node(position)

    class Call(val name: String, val args: List<Node>, position: Int) : Node(position)
}

internal class DictEntry(val key: Node, val convType: String?, val value: Node)

internal sealed interface TemplatePart {
    class Literal(val text: String) : TemplatePart

    /** `{expr;function;arg1;arg2}`: the value is passed to [function] together with the raw text [args]. */
    class Interpolation(val expr: Node, val function: String?, val args: List<String>, val position: Int) : TemplatePart
}
