package dev.mediacenter.jf.data

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The app's own words in other languages. The code is written in English; assets/lang/en.txt lists every
 * phrase it shows, one to a line, and es.txt, fr.txt and de.txt have the same phrase on the same line.
 * "{0}" stands for a name or a value and "{n}" for a number. Phrases are looked up as they're drawn (see
 * WText), so a phrase missing from a list simply stays in English, and titles from the server are left alone.
 */
object Lang {
    val Supported = listOf("en", "es", "fr", "de")

    private class Template(val pattern: Regex, val sure: String, val result: String, val slots: List<String>)
    private class Table(val code: String, val phrases: Map<String, String>, val templates: List<Template>) {
        val seen = LruCache<String, String>(2_000)
    }

    /** Compose state, so changing the language redraws everything in it. Null for English. */
    private var table by mutableStateOf<Table?>(null)

    val on get() = table != null
    val code get() = table?.code ?: "en"

    /** The TV's own language, whatever this app has been set to. */
    private val systemLocale: Locale get() = android.content.res.Resources.getSystem().configuration.let {
        @Suppress("DEPRECATION") if (android.os.Build.VERSION.SDK_INT >= 24) it.locales[0] else it.locale
    }

    /** Uses [choice] ("auto" follows the TV) for everything shown, and for dates and the names of languages. */
    fun use(context: Context, choice: String) {
        val wanted = if (choice == "auto") systemLocale.language else choice
        if (choice != "auto" && systemLocale.language != choice) Locale.setDefault(Locale.forLanguageTag(choice)) else Locale.setDefault(systemLocale)
        val code = wanted.takeIf { it in Supported } ?: "en"
        if (code == this.code) return
        table = if (code == "en") null else runCatching { read(context, code) }
            .onFailure { dev.mediacenter.jf.AppLog.w("Lang", "Couldn't read $code: ${it.message}") }.getOrNull()
    }

    private fun read(context: Context, code: String): Table {
        fun lines(name: String) = context.assets.open("lang/$name.txt").bufferedReader().use { it.readLines() }.map { it.replace("\\n", "\n") }
        val english = lines("en")
        val other = lines(code)
        val slot = Regex("""\{(\w)\}""")
        val (templates, phrases) = english.zip(other).partition { (e, _) -> slot.containsMatchIn(e) }
        return Table(code, phrases.toMap(), templates.map { (e, o) ->
            val slots = slot.findAll(e).map { it.groupValues[1] }.toList()
            val fixed = e.split(slot)
            // Built piece by piece: the words exactly as they are, a number for {n}, anything for the rest.
            val pattern = buildString {
                fixed.forEachIndexed { i, words ->
                    append(Regex.escape(words))
                    if (i < slots.size) append(if (slots[i] == "n") """(\d+)""" else "(.+?)")
                }
            }
            Template(Regex(pattern, RegexOption.DOT_MATCHES_ALL), fixed.maxBy { it.length }, o, slots)
        // The most particular first: "“{0}” added to favorites" before "{0} added".
        }.sortedByDescending { it.sure.length })
    }

    private val names = LruCache<String, Boolean>(500)

    /** A title from the server written in small letters, which could pass for one of the app's phrases ("about time"): never translated. */
    fun name(title: String): String { if (on) names.put(title, true); return title }

    /**
     * [text] in the language in use. With [shown] (whatever comes to be drawn, server titles included), a
     * lone capitalised word is left as it is: it's likelier a title than one of the app's phrases.
     */
    fun translate(text: String, shown: Boolean = false): String {
        val table = table ?: return text
        if (text.isBlank() || names.get(text) != null) return text
        val core = text.trim()
        if (shown && core[0].isUpperCase() && ' ' !in core) return text
        val key = if (shown) core else "\u0001$core"
        val found = table.seen.get(key) ?: find(table, core).also { table.seen.put(key, it) }
        return if (core.length == text.length) found else text.replace(core, found)
    }

    private fun find(table: Table, text: String): String {
        table.phrases[text]?.let { return it }
        for (t in table.templates) {
            if (t.sure !in text) continue
            val match = t.pattern.matchEntire(text) ?: continue
            val values = match.groupValues.drop(1)
            var number = 0
            val numbers = t.slots.indices.filter { t.slots[it] == "n" }.map { values[it] }
            return Regex("""\{(\w)\}""").replace(t.result) { m ->
                val slot = m.groupValues[1]
                if (slot == "n") numbers.getOrElse(number++) { "" } else translate(values[t.slots.indexOf(slot)], shown = true)
            }
        }
        // "1927  ·  Movie  ·  95 min": each part by itself.
        for (mark in listOf("  ·  ", "; ")) if (mark in text) return text.split(mark).joinToString(mark) { translate(it, shown = true) }
        // Several of the app's sentences run together, with or without a value between.
        var end = text.lastIndexOf(". ")
        while (end > 0) {
            table.phrases[text.substring(0, end + 1)]?.let { return it + " " + translate(text.substring(end + 2), shown = true) }
            end = text.lastIndexOf(". ", end - 1)
        }
        return text
    }

    /** A date in figures: as the app has always written it in English, in the local way otherwise. */
    fun shortDate(): DateTimeFormatter = if (on) DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT) else DateTimeFormatter.ofPattern("M/d/yyyy")
    fun longDate(): DateTimeFormatter = if (on) DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG) else DateTimeFormatter.ofPattern("MMMM d, yyyy")
    fun dayAndDate(): DateTimeFormatter = DateTimeFormatter.ofPattern(if (on) "EEE d MMM" else "EEE, MMM d")
}

/** One of the app's own phrases, in the language in use. */
fun tr(text: String): String = Lang.translate(text)
