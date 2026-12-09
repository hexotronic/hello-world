package app.flowpilot.expression

/** Base class of all expression errors. [position] is a 0-based offset into the source, if known. */
open class ExpressionException(message: String, val position: Int? = null) : RuntimeException(message)

/** The source text is not a valid expression. */
class ExpressionSyntaxException(message: String, position: Int) :
    ExpressionException("$message (at ${position + 1})", position) {
    val detail: String = message
}

/** Evaluation failed, e.g. mixing bigint and number or dividing a bigint by zero. */
class EvaluationException(message: String, position: Int? = null) : ExpressionException(message, position)
