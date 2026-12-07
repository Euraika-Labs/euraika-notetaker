package net.euraika.notetaker.kit.language

import java.text.Collator
import java.util.Locale

/**
 * The language people speak in meetings recorded on this phone: the phone's own unless one was picked in Settings.
 * The live transcript listens in it, and the computer is told it with the upload.
 */
object SpokenLanguage {
    /** where the pick is kept (the app's preferences); empty or missing is "Same as phone" */
    const val PREFERENCES_KEY = "spokenLanguage"

    data class Option(
        /** BCP-47, e.g. "de-DE", as it is stored */
        val id: String,
        val name: String,
    )

    /**
     * The locale to listen in. supported: what this phone can transcribe; a pick it no longer has goes back to the
     * phone's language. null or empty means not known yet, so the pick stays.
     */
    fun locale(picked: String?, phone: Locale, supported: List<Locale>? = null): Locale {
        if (picked.isNullOrEmpty()) return phone
        val locale = Locale.forLanguageTag(picked)
        if (!supported.isNullOrEmpty() && supported.none { it.toLanguageTag() == locale.toLanguageTag() }) return phone
        return locale
    }

    /** Settings' list: each locale once, named and sorted in the interface's language. */
    fun options(supported: List<Locale>, inInterface: Locale): List<Option> {
        val unique = supported.map { it.toLanguageTag() }.distinct()
        val named = unique.map { Option(it, Locale.forLanguageTag(it).getDisplayName(inInterface).ifEmpty { it }) }
        val collator = Collator.getInstance(inInterface)
        return named.sortedWith { a, b -> collator.compare(a.name, b.name) }
    }

    /** "English" for en_US, in the interface's language: for "Same as phone (English)". */
    fun name(of: Locale, inInterface: Locale): String {
        val code = of.language.ifEmpty { "en" }
        return Locale(code).getDisplayLanguage(inInterface).ifEmpty { code }
    }

    /** What the computer is told: the language's code ("de"), which is all whisper takes. */
    fun code(locale: Locale): String? = locale.language.ifEmpty { null }
}
