package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Port

/**
 * AI talk: the user asks questions by voice, about a document if wanted, and hears the answers.
 * FlowPilot's own (⚠ not in Automate, RESEARCH §64).
 */
class AiTalkBlock(private val host: AiHost, private val audio: AudioHost, private val media: MediaHost, private val documents: DocumentReader) : BlockDefinition {
    override val typeId = "general.ai_talk"
    override val displayName = "AI talk"
    override val description = "A conversation by voice: listens to a question, lets the AI answer and speaks the answer, " +
        "again and again. With a file the questions are about its text. It ends when nobody says anything, after " +
        "\"stop\" or \"danke\", or after the given number of questions. The AI model is the one chosen in the Assistant; " +
        "voices that run on the phone are under Assistant → Models → Voices."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.ACTION
    override val permissions = listOf(MediaPermissions.recordAudio)
    override val params = listOf(
        ParamSpec("file", "File", ParamType.TEXT, picker = ParamPicker.FILE,
            help = "Document to ask about: text, Markdown, HTML, PDF, Word (docx), OpenDocument (odt) or EPUB. Default is none."),
        INPUT.copy(help = "Something else to ask about, e.g. the output of another block. Default is none."),
        ParamSpec("say", "Say first", ParamType.TEXT, help = "Spoken before listening, e.g. What do you want to know? Default is nothing."),
        ParamSpec("prompt", "First question", ParamType.TEXT, multiline = true, help = "Answered at once, before listening, e.g. Summarize this. Default is none."),
        ParamSpec("max", "Maximum questions", ParamType.NUMBER, help = "How many questions are answered; default is no limit."),
        ParamSpec("language", "Language", ParamType.TEXT, picker = ParamPicker.LANGUAGE, help = "Language of questions and answers, e.g. de-DE; default is the device language."),
        ParamSpec("engine", "Engine", ParamType.TEXT, picker = ParamPicker.TTS_ENGINE, help = "Speech engine or voice model; default is the system's engine."),
        percentParam("rate", "Rate", "Speed of speech; default is 100 %."),
        INSTRUCTIONS,
        MODEL,
    )
    override val outputs = listOf(
        OutputSpec("answer", "Last answer", "The last answer as text; null if nothing was asked."),
        OutputSpec("conversation", "Conversation", "Array of dictionaries with the keys question and answer."),
    )
    override val notice = "Speech recognition is done by the phone's recognition service, which may use the internet. Of a " +
        "long document, the AI gets the passages that match each question, about 6000 characters. Files need the privilege access all files."

    override fun summary(block: Block) = block.paramText("file")?.let { "Talk about ${it.substringAfterLast('/')}" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val max = ctx.number("max", "Maximum questions")?.toInt() ?: 0
        if (max < 0) invalidArgument("Maximum questions", "must be 0 (no limit) or more")
        val language = ctx.text("language")?.trim()?.ifEmpty { null }
        val engine = ctx.text("engine")?.trim()?.ifEmpty { null }
        val rate = ctx.fraction("rate", "Rate", 1.0, max = 600.0, positive = true)
        val model = ctx.text("model")?.trim()?.ifEmpty { null }
        val first = ctx.text("prompt")?.trim()?.ifEmpty { null }
        val greeting = ctx.text("say")?.trim()?.ifEmpty { null }
        val input = ctx.aiInput()
        val asked = mutableListOf<Pair<String, String>>()
        val key = ctx.fiberUri

        ctx.waitFor {
            val text = listOfNotNull(if (ctx.text("file").isNullOrBlank()) null else documents.read(ctx), input).joinToString("\n\n").ifEmpty { null }
            val instructions = listOfNotNull(
                ctx.text("instructions")?.trim()?.ifEmpty { null },
                RULE,
                if (text != null) "$INPUT_RULE Answer from this text; if it doesn't contain the answer, say so." else null,
            ).joinToString("\n\n")

            suspend fun say(words: String) = DocumentText.chunks(DocumentText.speakable(words)).forEach {
                audio.speak(key, SpeechSpec(it, rate, language, engine, offline = false, stream = AudioStream.MUSIC, focus = AudioFocus.TRANSIENT), wait = true)
            }

            greeting?.let { say(it) }
            var question = first
            while (max == 0 || asked.size < max) {
                val now = question ?: media.recognizeSpeech(SpeechRecognitionSpec(language, webSearch = false, formatting = true, silenceMillis = null, offline = false))
                    .firstOrNull()?.text?.trim().orEmpty()
                question = null
                if (now.isEmpty() || END.matches(now)) break
                // a new, short chat for each question: a long one would need more and more memory
                val answer = host.newChat(instructions, model, asked.takeLast(REMEMBERED).map { (q, a) -> q to a.take(REMEMBERED_CHARS) }).use { chat ->
                    chat.send(withInput(now, text?.let { DocumentText.passages(it, now) })).trim()
                }
                asked += now to answer
                say(answer)
            }
        }
        ctx.setOutput("answer", asked.lastOrNull()?.let { Value.Text(it.second) } ?: Value.Null)
        ctx.setOutput("conversation", Value.Arr(asked.mapTo(ArrayList()) { (q, a) ->
            Value.Dict().apply { entries["question"] = Value.Text(q); entries["answer"] = Value.Text(a) }
        }))
        return Port.OK
    }

    private companion object {
        const val REMEMBERED = 3
        const val REMEMBERED_CHARS = 400
        const val RULE = "Your answers are read aloud: answer in one to four short sentences in the language of the question, without lists, headings or symbols."
        val END = Regex("(?:ok(?:ay)?,? )?(?:stop+|ende|fertig|danke(?: schön)?|das war'?s|no,? thanks|thank you|thanks|quit|exit|that'?s all)[.!]?", RegexOption.IGNORE_CASE)
    }
}
