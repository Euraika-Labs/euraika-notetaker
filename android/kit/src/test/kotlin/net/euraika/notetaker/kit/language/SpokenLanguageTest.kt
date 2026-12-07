package net.euraika.notetaker.kit.language

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpokenLanguageTest {
    private val phone = Locale.US
    private val supported = listOf("de-DE", "en-US", "fr-FR", "en-US").map(Locale::forLanguageTag)

    @Test fun nothingPickedFollowsThePhone() {
        assertEquals("en_US", SpokenLanguage.locale(null, phone).toString())
        assertEquals("en_US", SpokenLanguage.locale("", phone).toString())
    }

    @Test fun aPickedLanguageIsUsed() {
        assertEquals("de-DE", SpokenLanguage.locale("de-DE", phone).toLanguageTag())
        assertEquals("de-DE", SpokenLanguage.locale("de-DE", phone, supported).toLanguageTag())
    }

    @Test fun aPickThisPhoneNoLongerHasFallsBackToThePhonesLanguage() {
        assertEquals("en_US", SpokenLanguage.locale("pt-BR", phone, supported).toString())
        // an empty list is "not known yet", not "nothing works": the pick stays
        assertEquals("pt-BR", SpokenLanguage.locale("pt-BR", phone, emptyList()).toLanguageTag())
    }

    @Test fun theListHasEachLanguageOnceSortedByItsNameInTheInterfaceLanguage() {
        val english = SpokenLanguage.options(supported, Locale.ENGLISH)
        assertEquals(listOf("en-US", "fr-FR", "de-DE"), english.map { it.id })
        assertEquals("English (United States)", english.first().name)
        val german = SpokenLanguage.options(supported, Locale.GERMAN)
        assertEquals(listOf("de-DE", "en-US", "fr-FR"), german.map { it.id })
        assertEquals("Deutsch (Deutschland)", german.first().name)
    }

    @Test fun thePhonesLanguageIsNamedInTheInterfaceLanguage() {
        assertEquals("English", SpokenLanguage.name(phone, Locale.ENGLISH))
        assertEquals("Englisch", SpokenLanguage.name(phone, Locale.GERMAN))
        assertEquals("日本語", SpokenLanguage.name(Locale.JAPAN, Locale.JAPANESE))
    }

    @Test fun theComputerIsToldTheLanguageCode() {
        assertEquals("de", SpokenLanguage.code(Locale.forLanguageTag("de-DE")))
        assertEquals("zh", SpokenLanguage.code(Locale.forLanguageTag("zh-Hant-TW")))
        assertEquals("en", SpokenLanguage.code(Locale.forLanguageTag("en-US")))
        assertNull(SpokenLanguage.code(Locale.ROOT))
    }
}
