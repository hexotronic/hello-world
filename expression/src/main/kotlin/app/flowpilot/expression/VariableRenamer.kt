package app.flowpilot.expression

/**
 * Renames a variable inside expression sources without touching texts, function names,
 * dictionary conversion types or other identifiers (used by the editor's "Variables" rename).
 * Sources that do not parse are left unchanged.
 */
object VariableRenamer {
    private val NAME = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /** Renames in an expression typed with fx on. */
    fun inExpression(source: String, from: String, to: String): String {
        checkNames(from, to)
        return try {
            apply(source, rangesInExpression(source, 0, from), to)
        } catch (e: ExpressionSyntaxException) {
            source
        }
    }

    /** Renames inside the `{…}` interpolations of a fixed text value (fx off). */
    fun inTemplate(text: String, from: String, to: String): String {
        checkNames(from, to)
        return try {
            val segments = TextScanner(text, 0, 0, quoted = false).scan()
            apply(text, rangesInSegments(segments, from), to)
        } catch (e: ExpressionSyntaxException) {
            text
        }
    }

    private fun checkNames(from: String, to: String) {
        require(NAME.matches(from)) { "Invalid variable name '$from'" }
        require(NAME.matches(to)) { "Invalid variable name '$to'" }
    }

    private fun apply(source: String, ranges: List<IntRange>, to: String): String {
        if (ranges.isEmpty()) return source
        val sb = StringBuilder(source)
        for (r in ranges.sortedByDescending { it.first }) sb.replace(r.first, r.last + 1, to)
        return sb.toString()
    }

    private fun rangesInExpression(source: String, baseOffset: Int, name: String): List<IntRange> {
        if (source.isBlank()) return emptyList()
        val tokens = Lexer(source, baseOffset).tokenize()
        val ranges = ArrayList<IntRange>()
        for ((i, token) in tokens.withIndex()) {
            when (token.type) {
                TokenType.IDENT -> {
                    val isCall = tokens.getOrNull(i + 1)?.type == TokenType.LPAREN
                    val previous = tokens.getOrNull(i - 1)
                    val isConvType = previous?.type == TokenType.IDENT && previous.text == "as"
                    if (token.text == name && !isCall && !isConvType) {
                        ranges += token.position until token.position + name.length
                    }
                }
                TokenType.TEXT -> ranges += rangesInSegments(token.segments, name)
                else -> Unit
            }
        }
        return ranges
    }

    private fun rangesInSegments(segments: List<RawSegment>, name: String): List<IntRange> =
        segments.filterIsInstance<RawSegment.Interpolation>().flatMap { segment ->
            val (exprSource, exprOffset) = TextScanner.splitTopLevel(segment.source)[0]
            rangesInExpression(exprSource, segment.offset + exprOffset, name)
        }
}
