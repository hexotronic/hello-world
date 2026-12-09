package app.flowpilot.expression

import java.math.BigInteger

/**
 * Converts expression source text into tokens. Text literals are split into literal parts and
 * raw interpolation sources (`"a {x} b"`); the parser parses the interpolation sources.
 *
 * [baseOffset] is added to all positions so that errors inside interpolations point into the
 * enclosing source.
 */
internal class Lexer(private val src: String, private val baseOffset: Int = 0) {
    private var pos = 0

    fun tokenize(): List<Token> {
        val tokens = ArrayList<Token>()
        while (true) {
            val token = next()
            tokens += token
            if (token.type == TokenType.EOF) return tokens
        }
    }

    private fun error(message: String, at: Int = pos): Nothing =
        throw ExpressionSyntaxException(message, baseOffset + at)

    private fun peek(ahead: Int = 0): Char = if (pos + ahead < src.length) src[pos + ahead] else '\u0000'

    private fun next(): Token {
        while (pos < src.length && src[pos].isWhitespace()) pos++
        if (pos >= src.length) return Token(TokenType.EOF, baseOffset + pos)
        val start = pos
        val c = src[pos]
        return when {
            c.isDigit() || (c == '.' && peek(1).isDigit()) -> number()
            c == '"' -> text()
            c.isLetter() || c == '_' -> identifier()
            else -> operator(start)
        }
    }

    private fun identifier(): Token {
        val start = pos
        while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
        return Token(TokenType.IDENT, baseOffset + start, src.substring(start, pos))
    }

    private fun number(): Token {
        val start = pos
        val value: Value
        if (peek() == '0' && (peek(1) == 'x' || peek(1) == 'X' || peek(1) == 'b' || peek(1) == 'B')) {
            val radix = if (peek(1) == 'x' || peek(1) == 'X') 16 else 2
            pos += 2
            val digitsStart = pos
            while (pos < src.length && Character.digit(src[pos], radix) >= 0) pos++
            if (pos == digitsStart) error("Missing digits in number literal", start)
            val digits = BigInteger(src.substring(digitsStart, pos), radix)
            value = if (peek() == 'n') {
                pos++
                Value.Big(digits)
            } else {
                Value.Num(digits.toDouble())
            }
        } else {
            while (peek().isDigit()) pos++
            var integral = true
            if (peek() == '.' && peek(1).isDigit()) {
                integral = false
                pos++
                while (peek().isDigit()) pos++
            } else if (peek() == '.' && !peek(1).isLetter() && peek(1) != '.') {
                // "1." is accepted as 1
                integral = false
                pos++
            }
            if ((peek() == 'e' || peek() == 'E') &&
                (peek(1).isDigit() || ((peek(1) == '+' || peek(1) == '-') && peek(2).isDigit()))
            ) {
                integral = false
                pos += 2
                while (peek().isDigit()) pos++
            }
            val text = src.substring(start, pos)
            value = if (peek() == 'n') {
                if (!integral) error("A bigint literal must be an integer", start)
                pos++
                Value.Big(BigInteger(text))
            } else {
                Value.Num(text.toDouble())
            }
        }
        if (peek().isLetterOrDigit() || peek() == '_') error("Invalid character '${peek()}' after number")
        return Token(TokenType.NUMBER, baseOffset + start, src.substring(start, pos), number = value)
    }

    private fun text(): Token {
        val start = pos
        pos++ // opening quote
        val scan = TextScanner(src, pos, baseOffset, quoted = true)
        val segments = scan.scan()
        pos = scan.end
        return Token(TokenType.TEXT, baseOffset + start, src.substring(start, pos), segments = segments)
    }

    private fun operator(start: Int): Token {
        fun tok(type: TokenType, length: Int): Token {
            pos += length
            return Token(type, baseOffset + start)
        }
        val c = src[pos]
        val n = peek(1)
        return when (c) {
            '(' -> tok(TokenType.LPAREN, 1)
            ')' -> tok(TokenType.RPAREN, 1)
            '[' -> tok(TokenType.LBRACKET, 1)
            ']' -> tok(TokenType.RBRACKET, 1)
            '{' -> tok(TokenType.LBRACE, 1)
            '}' -> tok(TokenType.RBRACE, 1)
            ',' -> tok(TokenType.COMMA, 1)
            ':' -> tok(TokenType.COLON, 1)
            '?' -> tok(TokenType.QUESTION, 1)
            '+' -> if (n == '+') tok(TokenType.PLUS_PLUS, 2) else tok(TokenType.PLUS, 1)
            '-' -> tok(TokenType.MINUS, 1)
            '*' -> tok(TokenType.STAR, 1)
            '/' -> if (n == '/') tok(TokenType.SLASH_SLASH, 2) else tok(TokenType.SLASH, 1)
            '%' -> tok(TokenType.PERCENT, 1)
            '=' -> if (n == '=') tok(TokenType.EQ_EQ, 2) else tok(TokenType.EQ, 1)
            '!' -> if (n == '=') tok(TokenType.NE, 2) else tok(TokenType.BANG, 1)
            '<' -> when (n) {
                '=' -> tok(TokenType.LE, 2)
                '<' -> tok(TokenType.SHL, 2)
                else -> tok(TokenType.LT, 1)
            }
            '>' -> when {
                n == '=' -> tok(TokenType.GE, 2)
                n == '>' && peek(2) == '>' -> tok(TokenType.USHR, 3)
                n == '>' -> tok(TokenType.SHR, 2)
                else -> tok(TokenType.GT, 1)
            }
            '&' -> if (n == '&') tok(TokenType.AND_AND, 2) else tok(TokenType.AMP, 1)
            '|' -> if (n == '|') tok(TokenType.OR_OR, 2) else tok(TokenType.PIPE, 1)
            '^' -> tok(TokenType.CARET, 1)
            '~' -> tok(TokenType.TILDE, 1)
            '#' -> tok(TokenType.HASH, 1)
            '\'' -> error("Text must be enclosed in double quotes")
            else -> error("Unexpected character '$c'")
        }
    }
}

/**
 * Scans the body of a text: either a quoted text literal (starting after the opening quote,
 * ending at the closing quote) or a whole fixed-value template (quoted = false, ends at the end
 * of [src]).
 *
 * Quoted literals support the escapes \n \t \r \b \f \" \\ \{ \} \uXXXX. Templates (fixed values
 * typed with fx off) only treat \{ and \} as escapes so that ordinary backslashes stay literal.
 */
internal class TextScanner(
    private val src: String,
    start: Int,
    private val baseOffset: Int,
    private val quoted: Boolean,
) {
    var end: Int = start
        private set
    private var pos = start

    private fun error(message: String, at: Int): Nothing = throw ExpressionSyntaxException(message, baseOffset + at)

    fun scan(): List<RawSegment> {
        val segments = ArrayList<RawSegment>()
        val literal = StringBuilder()
        fun flush() {
            if (literal.isNotEmpty()) {
                segments += RawSegment.Literal(literal.toString())
                literal.clear()
            }
        }
        val literalStart = pos - 1
        while (true) {
            if (pos >= src.length) {
                if (quoted) error("Unterminated text literal", literalStart)
                break
            }
            val c = src[pos]
            when {
                quoted && c == '"' -> {
                    pos++
                    break
                }
                c == '\\' -> {
                    if (pos + 1 >= src.length) {
                        if (quoted) error("Unterminated text literal", literalStart)
                        literal.append(c)
                        pos++
                    } else if (quoted) {
                        literal.append(escape())
                    } else {
                        val n = src[pos + 1]
                        if (n == '{' || n == '}') {
                            literal.append(n)
                            pos += 2
                        } else {
                            literal.append(c)
                            pos++
                        }
                    }
                }
                c == '{' -> {
                    flush()
                    val close = skipInterpolation(src, pos)
                        ?: error("Unclosed '{' in text", pos)
                    segments += RawSegment.Interpolation(src.substring(pos + 1, close), baseOffset + pos + 1)
                    pos = close + 1
                }
                else -> {
                    literal.append(c)
                    pos++
                }
            }
        }
        flush()
        end = pos
        return segments
    }

    private fun escape(): String {
        val n = src[pos + 1]
        pos += 2
        return when (n) {
            'n' -> "\n"
            't' -> "\t"
            'r' -> "\r"
            'b' -> "\b"
            'f' -> "\u000C"
            'u' -> {
                if (pos + 4 > src.length) error("Invalid \\u escape", pos - 2)
                val hex = src.substring(pos, pos + 4)
                val code = hex.toIntOrNull(16) ?: error("Invalid \\u escape", pos - 2)
                pos += 4
                code.toChar().toString()
            }
            else -> n.toString() // \" \\ \{ \} and unknown escapes yield the character itself
        }
    }

    companion object {
        /** Returns the index of the '}' matching the '{' at [open], skipping nested texts and braces. */
        fun skipInterpolation(src: String, open: Int): Int? {
            var depth = 0
            var i = open
            while (i < src.length) {
                when (src[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                    '"' -> i = skipQuoted(src, i) ?: return null
                }
                i++
            }
            return null
        }

        /** Returns the index of the closing quote of the text literal starting at [open]. */
        fun skipQuoted(src: String, open: Int): Int? {
            var i = open + 1
            while (i < src.length) {
                when (src[i]) {
                    '\\' -> i++
                    '"' -> return i
                    '{' -> i = skipInterpolation(src, i) ?: return null
                }
                i++
            }
            return null
        }

        /** Splits an interpolation source at top-level semicolons (outside texts and brackets). */
        fun splitTopLevel(src: String): List<Pair<String, Int>> {
            val parts = ArrayList<Pair<String, Int>>()
            var depth = 0
            var partStart = 0
            var i = 0
            while (i < src.length) {
                when (src[i]) {
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                    '"' -> i = skipQuoted(src, i) ?: (src.length - 1)
                    ';' -> if (depth == 0) {
                        parts += src.substring(partStart, i) to partStart
                        partStart = i + 1
                    }
                }
                i++
            }
            parts += src.substring(partStart) to partStart
            return parts
        }
    }
}
