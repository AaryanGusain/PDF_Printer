package com.widgetpreneur.pdfprinter

import android.graphics.Color
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/** Formats Excel ships without writing their codes to the file. Short dates follow the device in Excel, so they stay ISO here. */
internal val excelBuiltInFormats = mapOf(
    1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%", 11 to "0.00E+00",
    14 to "yyyy-mm-dd", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM",
    20 to "h:mm", 21 to "h:mm:ss", 22 to "yyyy-mm-dd hh:mm", 37 to "#,##0_);(#,##0)", 38 to "#,##0_);[Red](#,##0)",
    39 to "#,##0.00_);(#,##0.00)", 40 to "#,##0.00_);[Red](#,##0.00)", 41 to "#,##0_);(#,##0);\"-\"_)", 42 to "$#,##0_);($#,##0);\"-\"_)",
    43 to "#,##0.00_);(#,##0.00);\"-\"_)", 44 to "$#,##0.00_);($#,##0.00);\"-\"_)", 45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss.0",
)

/** Applies one Excel number format code to a stored cell value. */
internal class ExcelNumberFormat(code: String, private val date1904: Boolean = false) {
    private class Token(val kind: Char, val text: String)
    private class Condition(val negativeOnly: Boolean = false, val fromZero: Boolean = false, val accepts: (BigDecimal) -> Boolean = { true })
    private class Section(val tokens: List<Token>, val condition: Condition?, val foreground: Int?)

    // A last section with @ is for text and never applies to a number.
    private val sections = split(code).map(::section)
        .let { all -> if (all.size > 1 && all.last().tokens.any { it.kind == '@' }) all.dropLast(1) else all }.take(3)

    /** Sections without a condition of their own are for positive numbers, negative numbers and zero, in that order. */
    private val conditions = sections.mapIndexed { index, section ->
        section.condition ?: when {
            sections.size == 1 || index == 2 -> Condition()
            index == 0 -> condition(if (sections.size == 2) ">=" else ">", BigDecimal.ZERO)
            sections.size == 3 -> condition("<", BigDecimal.ZERO)
            else -> Condition(negativeOnly = sections[0].condition?.fromZero != false)
        } ?: Condition()
    }

    // Excel works with 15 significant digits, but files keep 17: 19.99 is stored as 19.989999999999998.
    private fun value(raw: String) = raw.toBigDecimalOrNull()?.round(MathContext(15, RoundingMode.HALF_UP))

    private fun sectionFor(value: BigDecimal) = conditions.indexOfFirst { it.accepts(value) }

    /** The text colour the format asks for. In some formats red is the only sign of a negative amount. */
    fun foreground(raw: String): Int? = value(raw)?.let { sections.getOrNull(sectionFor(it))?.foreground }

    fun format(raw: String): String {
        val value = value(raw) ?: return raw
        val index = sectionFor(value)
        val section = sections.getOrNull(index) ?: return general(value)
        val tokens = section.tokens
        val unsigned = value.abs()
        val text = when {
            tokens.any { it.kind == 'D' } -> return date(tokens, value) ?: general(value)
            tokens.any { it.kind == '@' } || tokens.any { it.kind == '?' } && tokens.any { it.text == "/" } -> general(unsigned)
            tokens.any { it.kind == 'G' } -> tokens.joinToString("") { if (it.kind == 'G') general(unsigned) else if (it.kind == 'L') it.text else "" }
            else -> number(tokens, unsigned)
        }.trim()
        // A section for negative numbers says itself how they look.
        val ownSign = conditions[index].negativeOnly || section.condition != null &&
            tokens.takeWhile { it.kind !in "0#?G@" }.any { it.kind == 'L' && it.text.firstOrNull() in listOf('-', '(') }
        val signed = value.signum() < 0 && !ownSign && text.any { it in '1'..'9' }
        return if (signed) "-$text" else text
    }

    private fun number(tokens: List<Token>, value: BigDecimal): String {
        val digits = "0#?"
        val last = tokens.indexOfLast { it.kind in digits }
        if (last < 0) return tokens.filter { it.kind == 'L' }.joinToString("") { it.text }
        val exponent = tokens.indexOfFirst { it.kind == 'E' }
        val point = tokens.indexOfFirst { it.kind == '.' }.takeIf { it >= 0 && (exponent < 0 || it < exponent) }
        val whole = tokens.subList(0, point ?: if (exponent >= 0) exponent else tokens.size)
        val rest = if (point == null) emptyList() else tokens.subList(point + 1, if (exponent >= 0) exponent else tokens.size)
        val decimals = rest.count { it.kind in digits }.coerceAtMost(15)
        if (exponent >= 0) return String.format(Locale.ROOT, "%.${decimals}E", value)

        val percent = tokens.count { it.text == "%" }
        val lastWhole = whole.indexOfLast { it.kind in digits }
        val thousands = whole.drop(lastWhole + 1).takeWhile { it.kind == ',' }.size + rest.dropLastWhile { it.kind == 'L' }.takeLastWhile { it.kind == ',' }.size
        val grouped = whole.take(lastWhole.coerceAtLeast(0)).any { it.kind == ',' }
        val scaled = value.movePointRight(percent * 2).movePointLeft(thousands * 3).setScale(decimals, RoundingMode.HALF_UP).toPlainString()

        var pending = scaled.substringBefore('.').trimStart('0')
        val reversed = StringBuilder()
        var written = 0
        fun write(digit: Char) {
            if (grouped && written > 0 && written % 3 == 0) reversed.append(',')
            reversed.append(digit)
            written++
        }
        val first = whole.indexOfFirst { it.kind in digits }
        // Without a placeholder in front of the point, as in .00%, the whole number is still shown.
        if (first < 0) pending.reversed().forEach(::write)
        for (index in whole.indices.reversed()) {
            val token = whole[index]
            when (token.kind) {
                '0', '#', '?' -> {
                    if (pending.isNotEmpty()) { write(pending.last()); pending = pending.dropLast(1) } else if (token.kind == '0') write('0')
                    if (index == first) while (pending.isNotEmpty()) { write(pending.last()); pending = pending.dropLast(1) }
                }
                // Separators written between digits, as in ##\,##\,##0, only appear when there are digits to their left.
                'L' -> if (index < first || index > lastWhole || pending.isNotEmpty() || whole.take(index).any { it.kind == '0' }) reversed.append(token.text.reversed())
            }
        }
        var fraction = scaled.substringAfter('.', "")
        for (token in rest.filter { it.kind in digits }.asReversed()) {
            if (token.kind != '0' && fraction.endsWith('0')) fraction = fraction.dropLast(1) else break
        }
        val suffix = rest.filter { it.kind == 'L' }.joinToString("") { it.text }
        return reversed.reverse().toString() + (if (fraction.isEmpty()) "" else ".$fraction") + suffix
    }

    private fun date(tokens: List<Token>, value: BigDecimal): String? {
        if (value.signum() < 0 || value >= BigDecimal("2958466")) return null
        val subseconds = tokens.indexOfFirst { it.kind == '.' }.let { dot -> if (dot < 0) 0 else tokens.drop(dot + 1).takeWhile { it.kind == '0' }.size }
        val ticks = value.multiply(BigDecimal(86_400)).setScale(subseconds, RoundingMode.HALF_UP)
        val total = ticks.toLong()
        val serial = total / 86_400
        // Excel counts a 29 February 1900 that never happened.
        val day = if (date1904) LocalDate.of(1904, 1, 1).plusDays(serial)
            else LocalDate.of(1899, 12, 31).plusDays(if (serial >= 60) serial - 1 else serial)
        // Durations below one day fall on what Excel calls 0 January 1900.
        val dayZero = !date1904 && serial == 0L
        val month = if (dayZero) Month.JANUARY else day.month
        val year = if (dayZero) 1900 else day.year
        val hour = (total / 3600 % 24).toInt()
        val minute = total / 60 % 60
        val noon = tokens.any { it.text == "am/pm" }
        val parts = tokens.filter { it.kind == 'D' }
        fun padded(number: Long, token: Token) = number.toString().padStart(token.text.count { it.isLetter() }.coerceAtMost(2), '0')
        val text = StringBuilder()
        for ((index, token) in tokens.withIndex()) {
            if (token.kind != 'D') {
                if (token.kind == 'L' || token.kind == ',') text.append(token.text)
                if (token.kind == '.') text.append(if (subseconds > 0) "." + ticks.toPlainString().substringAfter('.') else ".")
                continue
            }
            val position = parts.indexOf(token)
            val minutes = token.text.startsWith('m') && (parts.getOrNull(position - 1)?.text?.contains('h') == true ||
                parts.getOrNull(position + 1)?.text?.contains('s') == true)
            text.append(when {
                token.text == "am/pm" -> if (hour < 12) "AM" else "PM"
                token.text.startsWith("[h") -> padded(total / 3600, token)
                token.text.startsWith("[m") -> padded(total / 60, token)
                token.text.startsWith("[s") -> padded(total, token)
                token.text.startsWith('h') -> padded(if (noon) (hour + 11L) % 12 + 1 else hour.toLong(), token)
                token.text.startsWith('s') -> padded(total % 60, token)
                minutes -> padded(minute, token)
                token.text.startsWith('y') -> if (token.text.length <= 2) (year % 100).toString().padStart(2, '0') else year.toString()
                token.text.startsWith('m') -> when (token.text.length) {
                    1, 2 -> padded(month.value.toLong(), token)
                    3 -> month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
                    4 -> month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                    else -> month.getDisplayName(TextStyle.NARROW, Locale.ENGLISH)
                }
                else -> when (token.text.length) {
                    1, 2 -> padded(if (dayZero) 0 else day.dayOfMonth.toLong(), token)
                    3 -> day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
                    else -> day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                }
            })
        }
        return text.toString().trim()
    }

    private fun section(code: String): Section {
        val tokens = mutableListOf<Token>()
        var condition: Condition? = null
        var foreground: Int? = null
        var at = 0
        while (at < code.length) {
            val char = code[at]
            val rest = code.substring(at)
            when {
                char == '"' -> { val end = code.indexOf('"', at + 1).let { if (it < 0) code.length else it }; tokens.add(Token('L', code.substring(at + 1, end))); at = end + 1 }
                char == '\\' -> { tokens.add(Token('L', rest.drop(1).take(1))); at += 2 }
                char == '_' -> at += 2
                char == '*' -> { tokens.add(Token('L', " ")); at += 2 }
                char == '[' -> {
                    val end = code.indexOf(']', at).let { if (it < 0) code.length else it }
                    val inside = code.substring(at + 1, end)
                    if (inside.startsWith('$')) tokens.add(Token('L', inside.drop(1).substringBefore('-')))
                    else if (inside.matches(Regex("(?i)h+|m+|s+"))) tokens.add(Token('D', "[" + inside.lowercase(Locale.ROOT)))
                    else { condition = comparison(inside) ?: condition; foreground = colour(inside) ?: foreground }
                    at = end + 1
                }
                rest.startsWith("General", ignoreCase = true) -> { tokens.add(Token('G', "")); at += 7 }
                rest.startsWith("AM/PM", ignoreCase = true) -> { tokens.add(Token('D', "am/pm")); at += 5 }
                char in "eE" && rest.getOrNull(1) in listOf('+', '-') -> { val run = 2 + rest.drop(2).takeWhile { it in "0#?" }.length; tokens.add(Token('E', rest.take(run))); at += run }
                char.lowercaseChar() in "ymdhs" -> { val run = rest.takeWhile { it.equals(char, ignoreCase = true) }; tokens.add(Token('D', run.lowercase(Locale.ROOT))); at += run.length }
                char in "0#?.,@" -> { tokens.add(Token(char, char.toString())); at++ }
                else -> { tokens.add(Token('L', char.toString())); at++ }
            }
        }
        return Section(tokens, condition, foreground)
    }

    private fun colour(name: String): Int? = when (name.lowercase(Locale.ROOT)) {
        "black" -> Color.BLACK
        "white" -> Color.WHITE
        "red" -> Color.RED
        "green" -> Color.GREEN
        "blue" -> Color.BLUE
        "yellow" -> Color.YELLOW
        "magenta" -> Color.MAGENTA
        "cyan" -> Color.CYAN
        // [Color1] is the ninth entry: the first eight repeat.
        else -> name.drop(5).toIntOrNull()?.takeIf { it in 1..56 && name.startsWith("color", ignoreCase = true) }?.let { officeColor(excelPalette[it + 7]) }
    }

    private fun comparison(text: String): Condition? {
        val sign = text.takeWhile { it in "<>=" }
        return text.drop(sign.length).toBigDecimalOrNull()?.let { condition(sign, it) }
    }

    private fun condition(sign: String, limit: BigDecimal): Condition? {
        val accepts: (BigDecimal) -> Boolean = when (sign) {
            ">=" -> { value -> value >= limit }
            "<=" -> { value -> value <= limit }
            ">" -> { value -> value > limit }
            "<" -> { value -> value < limit }
            "=" -> { value -> value.compareTo(limit) == 0 }
            "<>" -> { value -> value.compareTo(limit) != 0 }
            else -> return null
        }
        return Condition(sign in listOf("<", "<=") && limit.signum() <= 0, sign in listOf(">", ">=") && limit.signum() == 0, accepts)
    }

    private fun split(code: String): List<String> {
        val parts = mutableListOf(StringBuilder())
        var quoted = false
        var at = 0
        while (at < code.length) {
            val char = code[at++]
            if (char == ';' && !quoted) { parts.add(StringBuilder()); continue }
            if (char == '"') quoted = !quoted
            parts.last().append(char)
            if (!quoted && char in "\\_*" && at < code.length) parts.last().append(code[at++])
        }
        return parts.map { it.toString() }
    }

    companion object {
        /** Excel's General format: up to 11 significant digits, but never fewer digits than the whole number has. */
        fun general(value: BigDecimal): String {
            if (value.signum() == 0) return "0"
            val size = value.precision() - value.scale()
            if (size > 15 || size < -8) return String.format(Locale.ROOT, "%.5E", value).replace(Regex("\\.?0+E"), "E")
            return value.round(MathContext(size.coerceIn(11, 15), RoundingMode.HALF_UP)).stripTrailingZeros().toPlainString()
        }
    }
}
