package ai.gravityfield.gravity_sdk.forms

import android.os.Build
import java.util.Locale

internal object FormText {
    private fun whitespace(c: Char) = c in '\u0009'..'\u000d' || c in '\u2000'..'\u200a' || c in charArrayOf('\u0020','\u0085','\u00a0','\u1680','\u2028','\u2029','\u202f','\u205f','\u3000','\ufeff')
    fun trim(text: String) = text.trim(::whitespace)
    fun boundaries(text: String): List<Int> {
        val result = mutableListOf(0)
        if (Build.VERSION.SDK_INT >= 24) {
            val it = android.icu.text.BreakIterator.getCharacterInstance(Locale.ROOT); it.setText(text)
            var n = it.next(); while(n != android.icu.text.BreakIterator.DONE) { result += n; n = it.next() }
        } else {
            val it = java.text.BreakIterator.getCharacterInstance(Locale.ROOT); it.setText(text)
            var n = it.next(); while(n != java.text.BreakIterator.DONE) { result += n; n = it.next() }
        }
        return result
    }
    fun count(text: String) = boundaries(text).size - 1
    fun limit(text: String, max: Int?): String = if(max == null) text else text.substring(0,boundaries(text).let { it[minOf(max,it.lastIndex)] })
    fun minimumHint(n: Int): String {
        val word = when { n % 100 in 11..14 -> "символов"; n % 10 == 1 -> "символ"; n % 10 in 2..4 -> "символа"; else -> "символов" }
        return "Минимум $n $word"
    }
}
