package app.flowpilot.expression

internal enum class TokenType(val text: String) {
    NUMBER("number"), TEXT("text"), IDENT("identifier"),
    LPAREN("("), RPAREN(")"), LBRACKET("["), RBRACKET("]"), LBRACE("{"), RBRACE("}"),
    COMMA(","), COLON(":"), QUESTION("?"),
    PLUS("+"), PLUS_PLUS("++"), MINUS("-"), STAR("*"), SLASH("/"), SLASH_SLASH("//"), PERCENT("%"),
    EQ("="), EQ_EQ("=="), NE("!="), LT("<"), LE("<="), GT(">"), GE(">="),
    AND_AND("&&"), OR_OR("||"), BANG("!"),
    AMP("&"), PIPE("|"), CARET("^"), TILDE("~"), SHL("<<"), SHR(">>"), USHR(">>>"),
    HASH("#"),
    EOF("end of expression"),
}

/** A raw piece of a text literal: literal characters or the source of an interpolation. */
internal sealed interface RawSegment {
    data class Literal(val text: String) : RawSegment

    /** [source] is the text between the braces; [offset] its position in the whole source. */
    data class Interpolation(val source: String, val offset: Int) : RawSegment
}

internal data class Token(
    val type: TokenType,
    val position: Int,
    val text: String = type.text,
    val number: Value? = null,
    val segments: List<RawSegment> = emptyList(),
)
