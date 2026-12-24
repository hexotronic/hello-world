package app.flowpilot.blocks

import java.util.Locale

/** Languages as recognition services want them: a tag with region such as de-DE. */
object SpeechLanguages {
    /**
     * The tag for [text], which may also be a name such as "German" or "Deutsch". [region] tells
     * the usual region of a bare language ("de" → "DE"), null if unknown.
     */
    fun tag(text: String, region: (String) -> String? = { null }): String {
        val typed = text.trim().replace('_', '-')
        val known = Locale.forLanguageTag(typed).takeIf { it.language.length in 2..3 && Locale.getISOLanguages().any { iso -> Locale.forLanguageTag(iso).language == it.language } }
        val locale = known ?: Locale.getISOLanguages().map { Locale.forLanguageTag(it) }.firstOrNull { l ->
            listOf(Locale.ENGLISH, Locale.GERMAN, l, Locale.getDefault()).any { l.getDisplayLanguage(it).equals(typed, ignoreCase = true) }
        } ?: return typed
        val tag = locale.toLanguageTag()
        return if (locale.country.isEmpty() && '-' !in tag) region(tag)?.takeIf { it.isNotEmpty() }?.let { "$tag-$it" } ?: tag else tag
    }
}
