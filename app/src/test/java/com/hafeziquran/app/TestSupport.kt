package com.hafeziquran.app

import com.hafeziquran.app.data.recitation.PageAyah
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Loads the bundled Quran JSON straight from `src/main/assets` so unit tests run
 * against the exact data the app ships.
 */
object TestAssets {
    private val json = Json { ignoreUnknownKeys = true }

    private fun assetFile(name: String): File {
        val candidates = listOf(File("src/main/assets/$name"), File("app/src/main/assets/$name"))
        return candidates.firstOrNull { it.exists() }
            ?: error("Asset $name not found in ${candidates.map { it.absolutePath }}")
    }

    private fun parse(name: String) = json.parseToJsonElement(assetFile(name).readText())

    /** "surah:ayah" -> Uthmani ayah text. */
    val uthmani: Map<String, String> by lazy {
        val map = HashMap<String, String>(7000)
        val surahs = parse("quran_uthmani.json").jsonObject.getValue("surahs").jsonArray
        for (surah in surahs) {
            val number = surah.jsonObject.getValue("number").jsonPrimitive.content
            surah.jsonObject.getValue("ayahs").jsonArray.forEachIndexed { index, ayah ->
                map["$number:${index + 1}"] = ayah.jsonPrimitive.content
            }
        }
        map
    }

    /** Madani page map: 604 pages of "surah:ayah" refs. */
    val pages: List<List<String>> by lazy {
        parse("quran_pages.json").jsonObject.getValue("pages").jsonArray.map { page ->
            page.jsonArray.map { it.jsonPrimitive.content }
        }
    }

    fun text(ref: String): String = uthmani[ref] ?: error("No ayah $ref")

    fun ayah(surah: Int, ayah: Int): PageAyah = PageAyah(surah, ayah, text("$surah:$ayah"))

    fun pageAyahs(page: Int): List<PageAyah> = pages[page].map { ref ->
        val (surah, ayah) = ref.split(":").map { it.toInt() }
        PageAyah(surah, ayah, text(ref))
    }
}

private val QURAN_MARKS = Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")
private val SPACES = Regex("\\s+")

/**
 * Emulates the recognizer's training-label spelling: the mushaf's Uthmani rasm
 * with harakat, dagger alefs, waqf signs and tatweel removed. Verified to match
 * the model's own `text_clean` labels after [com.hafeziquran.app.core.util.normalizeArabicWord]
 * on all 6236 ayahs.
 */
fun recognizerStyle(text: String): String =
    text.replace(QURAN_MARKS, "").replace(SPACES, " ").trim()

/**
 * Transcript the model was trained to emit for [ayah]: the bismillah precedes
 * ayah 1 of every surah except 1 (it is ayah 1:1 itself) and 9 (At-Tawbah has
 * none).
 */
fun recognizerTranscript(ayah: PageAyah): String {
    val body = recognizerStyle(ayah.text)
    return if (ayah.ayahNumber == 1 && ayah.surahNumber != 1 && ayah.surahNumber != 9) {
        recognizerStyle(TestAssets.text("1:1")) + " " + body
    } else {
        body
    }
}
