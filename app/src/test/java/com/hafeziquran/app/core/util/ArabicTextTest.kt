package com.hafeziquran.app.core.util

import com.hafeziquran.app.TestAssets
import com.hafeziquran.app.recognizerStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicTextTest {

    @Test
    fun normalizeStripsHarakatAndDaggerAlefLikeTheRecognizer() {
        val expected = mapOf(
            "ٱلصَّلَوٰةَ" to "الصلوه",
            "ٱلْكِتَٰبَ" to "الكتب",
            "ٱلرَّحْمَٰنِ" to "الرحمن",
            "ذَٰلِكَ" to "ذلك",
            "هَٰذَا" to "هذا",
            "أُو۟لَٰٓئِكَ" to "اوليك",
            "إِلَٰه" to "اله",
            "وَلَٰكِن" to "ولكن",
            "عَلَىٰ" to "علي",
            "يَٰٓأَيُّهَا" to "يايها",
            "الٓمٓ" to "الم",
            "ٱلصِّرَٰطَ" to "الصرط",
            "ٱلْحَيَوٰةِ" to "الحيوه",
            "ٱلزَّكَوٰةَ" to "الزكوه",
            "إِبْرَٰهِيمَ" to "ابرهيم",
            "ٱلْمَلَٰٓئِكَةِ" to "المليكه",
            "إِسْرَٰٓءِيلَ" to "اسريل",
            "ٱلْمُسْتَهْزِءِينَ" to "المستهزين",
            "مُوسَىٰ" to "موسي",
            "عِيسَىٰ" to "عيسي",
            "ٱلرُّءْيَا" to "الريا",
            "رَءَا" to "را",
            "وَبَآءُو" to "وباو",
            "جَآءُو" to "جاو",
            "وَيَبْصُطُ" to "ويبصط",
            "بِمُصَيْطِرٍ" to "بمصيطر",
            "يَعْلَمُونَ" to "يعلمون",
            "تَعْلَمُونَ" to "تعلمون",
            "ٱلْعَٰلَمِينَ" to "العلمين",
            "بِسْمِ" to "بسم",
            "ٱللَّهِ" to "الله",
            "ٱلرَّحِيمِ" to "الرحيم",
        )
        for ((input, output) in expected) {
            assertEquals("normalize($input)", output, normalizeArabicWord(input))
        }
    }

    @Test
    fun uthmaniMushafWordAndRecognizerSpellingNormalizeEqual() {
        // Uthmani rasm (mushaf) vs the unvocalised spelling in the model's labels.
        val pairs = listOf(
            "ٱلصَّلَوٰةَ" to "الصلوه",
            "ٱلزَّكَوٰةَ" to "الزكوه",
            "ٱلْحَيَوٰةِ" to "الحيوه",
            "ٱلْكِتَٰبَ" to "الكتب",
            "ٱلرَّحْمَٰنِ" to "الرحمن",
            "ذَٰلِكَ" to "ذلك",
            "هَٰذَا" to "هذا",
            "أُو۟لَٰٓئِكَ" to "اولئك",
            "إِلَٰه" to "اله",
            "وَلَٰكِن" to "ولكن",
            "عَلَىٰ" to "علي",
            "الٓمٓ" to "الم",
            "ٱلصِّرَٰطَ" to "الصرط",
            "إِبْرَٰهِيمَ" to "ابرهيم",
            "إِسْرَٰٓءِيلَ" to "اسرءيل",
            "مُسْتَهْزِءُونَ" to "مستهزءون",
            "وَيَبْصُطُ" to "ويبصط",
            "بِمُصَيْطِرٍ" to "بمصيطر",
            "مُوسَىٰ" to "موسي",
            "عِيسَىٰ" to "عيسي",
        )
        for ((uthmani, recognizerSpelling) in pairs) {
            assertEquals(
                "Uthmani '$uthmani' vs recognizer '$recognizerSpelling'",
                normalizeArabicWord(uthmani),
                normalizeArabicWord(recognizerSpelling),
            )
        }
    }

    @Test
    fun recognizerStyleStrip_reproducesModelLabelsForEveryAyah() {
        // The recognizer output (harakat/dagger/waqf stripped) must normalise
        // identically to the Uthmani reference for all 6236 ayahs, otherwise
        // exact recitation would be painted DOUBTFUL.
        assertEquals(6236, TestAssets.uthmani.size)
        for ((ref, uthmaniText) in TestAssets.uthmani) {
            val referenceWords = uthmaniText.trim().split(Regex("\\s+"))
                .map(::normalizeArabicWord).filter { it.isNotEmpty() }
            val spokenWords = recognizerStyle(uthmaniText).split(Regex("\\s+"))
                .map(::normalizeArabicWord).filter { it.isNotEmpty() }
            assertEquals("recognizer spelling of $ref", referenceWords, spokenWords)
        }
    }

    @Test
    fun alignAyahExactRecitationIsAllCorrect() {
        val result = alignAyah(TestAssets.text("1:2"), TestAssets.text("1:2"))
        assertEquals(4, result.words.size)
        assertTrue(result.words.all { it.status == WordStatus.CORRECT })
        assertEquals(4, result.correctWords)
        assertEquals(4, result.scoredWords)
        assertEquals(1f, result.accuracy, 1e-4f)
        assertTrue(result.extraWords.isEmpty())
    }

    @Test
    fun alignAyahUthmaniWordAgainstRecognizerSpellingIsCorrect() {
        val result = alignAyah("ٱلصَّلَوٰةَ", "الصلوه")
        assertEquals(WordStatus.CORRECT, result.words.single().status)
        assertEquals(1f, result.accuracy, 1e-4f)
    }

    @Test
    fun alignAyahYaalamoonVsTaalamoonIsDoubtfulAndNotCountedCorrect() {
        val result = alignAyah("وَلَٰكِن لَّا يَعْلَمُونَ", "ولكن لا تعلمون")
        assertEquals(3, result.words.size)
        assertEquals(WordStatus.CORRECT, result.words[0].status)
        assertEquals(WordStatus.CORRECT, result.words[1].status)
        assertEquals(WordStatus.DOUBTFUL, result.words[2].status)
        assertEquals(2, result.correctWords)
        assertEquals(3, result.scoredWords)
        assertEquals(2f / 3f, result.accuracy, 1e-4f)
        assertEquals(5f / 6f, normalizedWordSimilarity("يعلمون", "تعلمون"), 1e-4f)
    }

    @Test
    fun alignAyahWrongLastWordIsIncorrect() {
        val result = alignAyah(TestAssets.text("1:2"), "الحمد لله رب السماء")
        assertEquals(4, result.words.size)
        assertEquals(WordStatus.CORRECT, result.words[0].status)
        assertEquals(WordStatus.CORRECT, result.words[1].status)
        assertEquals(WordStatus.CORRECT, result.words[2].status)
        assertEquals(WordStatus.INCORRECT, result.words[3].status)
        assertTrue(result.words.none { it.status == WordStatus.DOUBTFUL })
        assertEquals(3, result.correctWords)
        assertEquals(4, result.scoredWords)
        assertEquals(0.75f, result.accuracy, 1e-4f)
    }

    @Test
    fun alignAyahExtraWordIsReportedSeparately() {
        val result = alignAyah(TestAssets.text("1:2"), TestAssets.text("1:2") + " زيادة")
        assertEquals(4, result.words.size)
        assertTrue(result.words.all { it.status == WordStatus.CORRECT })
        assertEquals(listOf("زيادة"), result.extraWords)
        assertEquals(4, result.correctWords)
        assertEquals(4, result.scoredWords)
        assertEquals(1f, result.accuracy, 1e-4f)
    }

    @Test
    fun alignAyahWaqfMarkIsNeutral() {
        val result = alignAyah("قُلْ هُوَ ٱللَّهُ أَحَدٌ ۝", "قل هو الله احد")
        assertEquals(5, result.words.size)
        assertEquals(WordStatus.NEUTRAL, result.words.last().status)
        assertTrue(result.words.dropLast(1).all { it.status == WordStatus.CORRECT })
        assertEquals(4, result.correctWords)
        assertEquals(4, result.scoredWords)
        assertEquals(1f, result.accuracy, 1e-4f)
        assertTrue(result.extraWords.isEmpty())
    }

    @Test
    fun alignAyahCanIgnoreLeadingBismillah() {
        val result = alignAyah(
            "الٓمٓ",
            "بسم الله الرحمن الرحيم الم",
            ignoreLeadingBismillah = true,
        )
        val word = result.words.single()
        assertNotNull(word)
        assertEquals(WordStatus.CORRECT, word.status)
        assertEquals(1f, result.accuracy, 1e-4f)
        assertTrue(result.extraWords.isEmpty())
    }
}
