package com.hafeziquran.app.data.recitation

import com.hafeziquran.app.TestAssets
import com.hafeziquran.app.recognizerTranscript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuranRecitationCheckerTest {

    @Test
    fun everyAyahOfEveryPageRecitedExactlyStaysOnThatAyah() {
        var checked = 0
        TestAssets.pages.forEachIndexed { pageIndex, refs ->
            val pageAyahs = TestAssets.pageAyahs(pageIndex)
            val checker = QuranRecitationChecker(pageAyahs)
            pageAyahs.forEachIndexed { ayahIndex, ayah ->
                val ref = refs[ayahIndex]
                val results = checker.check(checked.toLong(), ayah.text)
                assertEquals("$ref produced ${results.size} results", 1, results.size)
                val result = results.single()
                assertEquals(ref, "${result.surahNumber}:${result.ayahNumber}")
                assertTrue("$ref was not complete", result.complete)
                assertEquals("$ref cursor", ayahIndex + 1, checker.nextAyahIndex)
                for (word in result.words) {
                    assertEquals(
                        "$ref '${word.expectedWord}' heard '${word.spokenWord}'",
                        WordMatchStatus.CORRECT,
                        word.status,
                    )
                }
                assertEquals("$ref accuracy", 1f, result.accuracy, 1e-4f)
                checked++
            }
            assertTrue("page ${pageIndex + 1} not finished", checker.isPageFinished)
        }
        assertEquals(6236, checked)
    }

    @Test
    fun recognizerSpellingOfEveryAyahStaysCorrectWithNoDoubtful() {
        var checked = 0
        TestAssets.pages.forEachIndexed { pageIndex, refs ->
            val pageAyahs = TestAssets.pageAyahs(pageIndex)
            val checker = QuranRecitationChecker(pageAyahs)
            pageAyahs.forEachIndexed { ayahIndex, ayah ->
                val ref = refs[ayahIndex]
                val results = checker.check(checked.toLong(), recognizerTranscript(ayah))
                assertEquals("$ref produced ${results.size} results", 1, results.size)
                val result = results.single()
                assertEquals(ref, "${result.surahNumber}:${result.ayahNumber}")
                assertTrue("$ref was not complete", result.complete)
                assertEquals("$ref cursor", ayahIndex + 1, checker.nextAyahIndex)
                for (word in result.words) {
                    assertEquals(
                        "$ref '${word.expectedWord}' heard '${word.spokenWord}'",
                        WordMatchStatus.CORRECT,
                        word.status,
                    )
                }
                assertEquals("$ref accuracy", 1f, result.accuracy, 1e-4f)
                checked++
            }
        }
        assertEquals(6236, checked)
    }

    @Test
    fun halfRecitedAyahStaysOnThatAyahThenCompletes() {
        val full = TestAssets.ayah(2, 255)
        val next = TestAssets.ayah(2, 256)
        val words = full.words
        val half = words.size / 2
        val checker = QuranRecitationChecker(listOf(full, next))

        val partial = checker.check(1L, words.take(half).joinToString(" "))
        assertEquals(1, partial.size)
        val first = partial.single()
        assertEquals(255, first.ayahNumber)
        assertFalse("half-recited ayah should not be complete", first.complete)
        assertEquals("cursor must stay on the half-recited ayah", 0, checker.nextAyahIndex)
        val uncovered = first.words.filter { !it.covered }
        assertTrue("expected an unread tail", uncovered.isNotEmpty())
        assertTrue("unread tail must be MISSING", uncovered.all { it.status == WordMatchStatus.MISSING })
        assertTrue(
            "opening words should already be CORRECT",
            first.words.any { it.covered && it.status == WordMatchStatus.CORRECT },
        )

        val done = checker.check(2L, words.drop(half).joinToString(" "))
        assertEquals(1, done.size)
        val completed = done.single()
        assertEquals(255, completed.ayahNumber)
        assertTrue("second half should complete the ayah", completed.complete)
        assertTrue(completed.words.all { it.status == WordMatchStatus.CORRECT })
        assertEquals(1f, completed.accuracy, 1e-4f)
        assertEquals(1, checker.nextAyahIndex)
    }

    @Test
    fun skippedAyahIsMarkedMissingAndCheckerMovesOn() {
        val page = listOf(
            TestAssets.ayah(103, 1),
            TestAssets.ayah(103, 2),
            TestAssets.ayah(103, 3),
        )
        val checker = QuranRecitationChecker(page)

        val first = checker.check(1L, page[0].text)
        assertEquals(1, first.size)
        assertEquals(103, first.single().surahNumber)
        assertEquals(1, first.single().ayahNumber)
        assertEquals(1, checker.nextAyahIndex)

        // Recite ayah 3 straight after ayah 1, skipping ayah 2.
        val results = checker.check(2L, page[2].text)
        assertEquals(2, results.size)
        val skipped = results[0]
        assertEquals(2, skipped.ayahNumber)
        assertTrue(skipped.complete)
        assertTrue(skipped.words.all { it.status == WordMatchStatus.MISSING })
        assertEquals(0, skipped.correctCount)

        val recited = results[1]
        assertEquals(3, recited.ayahNumber)
        assertTrue(recited.complete)
        assertTrue(recited.words.all { it.status == WordMatchStatus.CORRECT })
        assertEquals(1f, recited.accuracy, 1e-4f)

        assertEquals(3, checker.nextAyahIndex)
        assertTrue(checker.isPageFinished)
    }

    @Test
    fun wrongLastWordIsIncorrectAndAccuracyReflectsIt() {
        val ayah = TestAssets.ayah(1, 2)
        val spoken = ayah.words.dropLast(1).joinToString(" ") + " السماء"
        val checker = QuranRecitationChecker(listOf(ayah))

        val result = checker.check(1L, spoken).single()
        assertEquals(2, result.ayahNumber)
        assertTrue(result.complete)
        assertEquals(4, result.words.size)
        assertEquals(WordMatchStatus.CORRECT, result.words[0].status)
        assertEquals(WordMatchStatus.CORRECT, result.words[1].status)
        assertEquals(WordMatchStatus.CORRECT, result.words[2].status)
        assertEquals(WordMatchStatus.WRONG, result.words[3].status)
        assertEquals(3, result.correctCount)
        assertEquals(0.75f, result.accuracy, 1e-4f)
        assertEquals(1, checker.nextAyahIndex)
    }

    @Test
    fun extraWordIsReportedAsExtra() {
        val ayah = TestAssets.ayah(1, 2)
        val checker = QuranRecitationChecker(listOf(ayah))

        val result = checker.check(1L, ayah.text + " زيادة").single()
        assertTrue(result.complete)
        assertEquals(5, result.words.size)
        assertTrue(result.words.take(4).all { it.status == WordMatchStatus.CORRECT })
        val extra = result.words.last()
        assertEquals(WordMatchStatus.EXTRA, extra.status)
        assertEquals("زيادة", extra.spokenWord)
        assertEquals(4, result.correctCount)
        assertEquals(1f, result.accuracy, 1e-4f)
        assertEquals(1, checker.nextAyahIndex)
    }

    @Test
    fun yaalamoonRecitedAsTaalamoonIsDoubtfulNotCorrect() {
        val ayah = PageAyah(2, 13, "وَلَٰكِن لَّا يَعْلَمُونَ")
        val checker = QuranRecitationChecker(listOf(ayah))

        val result = checker.check(1L, "ولكن لا تعلمون").single()
        assertTrue(result.complete)
        assertEquals(3, result.words.size)
        assertEquals(WordMatchStatus.CORRECT, result.words[0].status)
        assertEquals(WordMatchStatus.CORRECT, result.words[1].status)
        assertEquals(WordMatchStatus.DOUBTFUL, result.words[2].status)
        assertEquals(2, result.correctCount)
        assertEquals(2f / 3f, result.accuracy, 1e-4f)
        assertEquals(1, checker.nextAyahIndex)
    }

    @Test
    fun leadingBismillahBeforeFirstAyahIsIgnored() {
        val first = TestAssets.ayah(2, 1)
        val second = TestAssets.ayah(2, 2)
        val checker = QuranRecitationChecker(listOf(first, second))

        val spoken = TestAssets.text("1:1") + " " + first.text
        val results = checker.check(1L, spoken)
        assertEquals(1, results.size)
        val result = results.single()
        assertEquals(2, result.surahNumber)
        assertEquals(1, result.ayahNumber)
        assertTrue(result.complete)
        assertTrue(result.words.all { it.status == WordMatchStatus.CORRECT })
        assertEquals(1, checker.nextAyahIndex)
    }

    @Test
    fun lastWordRepeatedInNextAyahDoesNotJumpCursor() {
        val first = PageAyah(1, 1, "قُلْ هُوَ ٱللَّهُ أَحَدٌ")
        val second = PageAyah(1, 2, "أَحَدٌ ٱللَّهُ ٱلصَّمَدُ")
        val checker = QuranRecitationChecker(listOf(first, second))

        val results = checker.check(1L, first.text)
        assertEquals(1, results.size)
        val result = results.single()
        assertEquals(1, result.ayahNumber)
        assertTrue(result.complete)
        assertTrue(result.words.all { it.status == WordMatchStatus.CORRECT })
        assertEquals("cursor must stay on ayah 1, not pair with identical words in ayah 2", 1, checker.nextAyahIndex)
    }
}
