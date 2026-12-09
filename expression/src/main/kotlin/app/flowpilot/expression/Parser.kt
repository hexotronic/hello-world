package app.flowpilot.expression

/**
 * Pratt parser for the FlowPilot expression language (Automate-compatible syntax).
 *
 * Binding powers, lowest first (Automate does not publish its precedence table; this order
 * follows the C/Java family and is documented in RESEARCH.md §10, use parentheses when unsure):
 *
 * | level | operators                      | associativity |
 * |-------|--------------------------------|---------------|
 * | 1     | `? :`                          | right         |
 * | 2     | `\|\|`                         | left          |
 * | 3     | `&&`                           | left          |
 * | 4     | `\|`                           | left          |
 * | 5     | `^`                            | left          |
 * | 6     | `&`                            | left          |
 * | 7     | `=` `!=`                       | left          |
 * | 8     | `<` `<=` `>` `>=`              | left          |
 * | 9     | `<<` `>>` `>>>`                | left          |
 * | 10    | `++` (concatenation)           | left          |
 * | 11    | `+` `-`                        | left          |
 * | 12    | `*` `/` `//` `%`               | left          |
 * | 13    | prefix `-` `+` `++` `!` `~` `#`| right         |
 * | 14    | `[ ]` subscript, `f( )` call   | left          |
 */
internal class Parser private constructor(
    private val tokens: List<Token>,
    private val functions: FunctionRegistry,
) {
    private var index = 0

    private fun peek(): Token = tokens[index]
    private fun advance(): Token = tokens[index++]
    private fun error(message: String, token: Token = peek()): Nothing =
        throw ExpressionSyntaxException(message, token.position)

    private fun expect(type: TokenType, what: String): Token {
        val token = peek()
        if (token.type != type) error("Expected '${type.text}' $what but found ${describe(token)}")
        return advance()
    }

    private fun describe(token: Token): String = when (token.type) {
        TokenType.EOF -> "end of expression"
        TokenType.NUMBER, TokenType.IDENT, TokenType.TEXT -> "'${token.text}'"
        else -> "'${token.type.text}'"
    }

    private fun parseAll(): Node {
        val node = expression(0)
        val rest = peek()
        if (rest.type != TokenType.EOF) {
            if (rest.type == TokenType.EQ_EQ) error("Unexpected '=='; use '=' to compare values", rest)
            error("Unexpected ${describe(rest)}", rest)
        }
        return node
    }

    private fun expression(rbp: Int): Node {
        var left = prefix()
        while (rbp < leftBindingPower(peek().type)) {
            left = infix(left, advance())
        }
        return left
    }

    private fun leftBindingPower(type: TokenType): Int = when (type) {
        TokenType.QUESTION -> 1
        TokenType.OR_OR -> 2
        TokenType.AND_AND -> 3
        TokenType.PIPE -> 4
        TokenType.CARET -> 5
        TokenType.AMP -> 6
        TokenType.EQ, TokenType.NE -> 7
        TokenType.LT, TokenType.LE, TokenType.GT, TokenType.GE -> 8
        TokenType.SHL, TokenType.SHR, TokenType.USHR -> 9
        TokenType.PLUS_PLUS -> 10
        TokenType.PLUS, TokenType.MINUS -> 11
        TokenType.STAR, TokenType.SLASH, TokenType.SLASH_SLASH, TokenType.PERCENT -> 12
        TokenType.LBRACKET -> 14
        else -> 0
    }

    private fun prefix(): Node {
        val token = advance()
        return when (token.type) {
            TokenType.NUMBER -> Node.Literal(token.number!!, token.position)
            TokenType.TEXT -> template(token.segments, token.position)
            TokenType.IDENT -> identifier(token)
            TokenType.LPAREN -> {
                val inner = expression(0)
                expect(TokenType.RPAREN, "to close '('")
                inner
            }
            TokenType.LBRACKET -> arrayLiteral(token)
            TokenType.LBRACE -> dictLiteral(token)
            TokenType.MINUS, TokenType.PLUS, TokenType.PLUS_PLUS, TokenType.BANG, TokenType.TILDE, TokenType.HASH ->
                Node.Unary(token.type, expression(13), token.position)
            TokenType.EOF -> error("Unexpected end of expression", token)
            TokenType.EQ_EQ -> error("Unexpected '=='; use '=' to compare values", token)
            else -> error("Unexpected ${describe(token)}", token)
        }
    }

    private fun identifier(token: Token): Node {
        val name = token.text
        if (peek().type != TokenType.LPAREN) {
            return if (name == "null") Node.Literal(Value.Null, token.position) else Node.Variable(name, token.position)
        }
        advance() // (
        val args = ArrayList<Node>()
        if (peek().type != TokenType.RPAREN) {
            do {
                args += expression(0)
            } while (match(TokenType.COMMA))
        }
        expect(TokenType.RPAREN, "to close the argument list of $name")
        val function = functions[name] ?: error("Unknown function '$name'", token)
        if (args.size < function.minArgs || (function.maxArgs >= 0 && args.size > function.maxArgs)) {
            error("${function.name} expects ${function.arityText()}, got ${args.size}", token)
        }
        return Node.Call(name, args, token.position)
    }

    private fun match(type: TokenType): Boolean {
        if (peek().type != type) return false
        advance()
        return true
    }

    private fun arrayLiteral(open: Token): Node {
        val items = ArrayList<Node>()
        while (peek().type != TokenType.RBRACKET) {
            items += expression(0)
            if (!match(TokenType.COMMA)) break
        }
        expect(TokenType.RBRACKET, "to close the array")
        return Node.ArrayLiteral(items, open.position)
    }

    private fun dictLiteral(open: Token): Node {
        val entries = ArrayList<DictEntry>()
        while (peek().type != TokenType.RBRACE) {
            val key = expression(0)
            var convType: String? = null
            if (peek().type == TokenType.IDENT && peek().text == "as") {
                advance()
                convType = expect(TokenType.IDENT, "as conversion type").text
            }
            expect(TokenType.COLON, "after dictionary key")
            entries += DictEntry(key, convType, expression(0))
            if (!match(TokenType.COMMA)) break
        }
        expect(TokenType.RBRACE, "to close the dictionary")
        return Node.DictLiteral(entries, open.position)
    }

    private fun infix(left: Node, token: Token): Node = when (token.type) {
        TokenType.QUESTION -> {
            val ifTrue = expression(0)
            expect(TokenType.COLON, "in conditional expression")
            Node.Conditional(left, ifTrue, expression(0), token.position)
        }
        TokenType.OR_OR -> Node.Or(left, expression(2), token.position)
        TokenType.AND_AND -> Node.And(left, expression(3), token.position)
        TokenType.LBRACKET -> {
            val idx = expression(0)
            expect(TokenType.RBRACKET, "to close the subscript")
            Node.Subscript(left, idx, token.position)
        }
        else -> Node.Binary(token.type, left, expression(leftBindingPower(token.type)), token.position)
    }

    private fun template(segments: List<RawSegment>, position: Int): Node =
        buildTemplate(segments, position, functions)

    companion object {
        fun parse(source: String, functions: FunctionRegistry, baseOffset: Int = 0): Node {
            if (source.isBlank()) return Node.Literal(Value.Null, baseOffset)
            val tokens = Lexer(source, baseOffset).tokenize()
            return Parser(tokens, functions).parseAll()
        }

        /** Parses a fixed-value template: plain text in which `{expr}` is substituted. */
        fun parseTemplate(text: String, functions: FunctionRegistry): Node {
            val segments = TextScanner(text, 0, 0, quoted = false).scan()
            return buildTemplate(segments, 0, functions)
        }

        private fun buildTemplate(segments: List<RawSegment>, position: Int, functions: FunctionRegistry): Node {
            if (segments.isEmpty()) return Node.Literal(Value.Text(""), position)
            if (segments.size == 1 && segments[0] is RawSegment.Literal) {
                return Node.Literal(Value.Text((segments[0] as RawSegment.Literal).text), position)
            }
            val parts = segments.map { segment ->
                when (segment) {
                    is RawSegment.Literal -> TemplatePart.Literal(segment.text)
                    is RawSegment.Interpolation -> interpolation(segment, functions)
                }
            }
            return Node.Template(parts, position)
        }

        private fun interpolation(segment: RawSegment.Interpolation, functions: FunctionRegistry): TemplatePart {
            val pieces = TextScanner.splitTopLevel(segment.source)
            val (exprSource, exprOffset) = pieces[0]
            if (exprSource.isBlank()) {
                throw ExpressionSyntaxException("Empty interpolation '{}'", segment.offset)
            }
            val expr = parse(exprSource, functions, segment.offset + exprOffset)
            var function: String? = null
            if (pieces.size > 1) {
                val (name, nameOffset) = pieces[1]
                function = name.trim()
                val spec = functions[function]
                    ?: throw ExpressionSyntaxException("Unknown format function '$function'", segment.offset + nameOffset)
                val argCount = pieces.size - 1
                if (argCount < spec.minArgs || (spec.maxArgs >= 0 && argCount > spec.maxArgs)) {
                    throw ExpressionSyntaxException(
                        "${spec.name} expects ${spec.arityText()}, got $argCount",
                        segment.offset + nameOffset,
                    )
                }
            }
            val args = pieces.drop(2).map { it.first }
            return TemplatePart.Interpolation(expr, function, args, segment.offset)
        }
    }
}
