package com.skydive.assistant.voice

/**
 * Turns a sentence into the sounds the built-in voice was trained on. Most words come from a list
 * inside the app; numbers are written out, and a name nobody listed is sounded out by its letters.
 */
class PiperWords(private val known: Map<String, String>) {
    fun sounds(text: String): IntArray {
        val out = StringBuilder()
        for (token in Regex("[\\p{L}']+|\\d+(?:[.:,]\\d+)*|[.,!?;:%&@+]").findAll(plain(text)).map { it.value }) {
            if (token.length == 1 && token[0] in ".,!?;:") {
                if (out.isNotEmpty()) out.append(token)
                continue
            }
            val words = when {
                token[0].isDigit() -> Numbers.words(token)
                token == "%" -> listOf("percent")
                token == "&" -> listOf("and")
                token == "@" -> listOf("at")
                token == "+" -> listOf("plus")
                else -> listOf(token)
            }
            for (word in words) {
                val sound = sound(word.lowercase().trim('\''))
                if (sound.isEmpty()) continue
                if (out.isNotEmpty()) out.append(' ')
                out.append(sound)
            }
        }
        return out.toString().codePoints().toArray()
    }

    fun sound(word: String): String {
        if (word.isEmpty()) return ""
        known[word]?.let { return it }
        // "Kasun's": the name, then the s.
        if (word.endsWith("'s")) return sound(word.dropLast(2)) + "z"
        // Two words run together, such as "screenrecorder".
        for (cut in word.length - 3 downTo 3) {
            val first = known[word.take(cut)] ?: continue
            val second = known[word.drop(cut)] ?: continue
            return first + second.replace("ˈ", "ˌ")
        }
        return spell(word)
    }

    /** Vowels as in Sinhala and most romanised names: a as in father, i as in bit. */
    private fun spell(word: String): String {
        val out = StringBuilder()
        var i = 0
        var stressed = false
        while (i < word.length) {
            val two = word.substring(i, minOf(i + 2, word.length))
            val pair = PAIRS[two]
            val sound = pair ?: LETTERS[word[i]] ?: ""
            if (!stressed && word[i] in "aeiou") {
                out.append('ˈ')
                stressed = true
            }
            out.append(sound)
            i += when {
                pair != null -> 2
                // A doubled consonant is said once.
                two.length == 2 && two[0] == two[1] && two[0] !in "aeiou" -> 2
                else -> 1
            }
        }
        return out.toString()
    }

    private fun plain(text: String) = java.text.Normalizer.normalize(text.replace('’', '\''), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

    companion object {
        private val PAIRS = mapOf(
            "sh" to "ʃ", "ch" to "tʃ", "th" to "t", "ph" to "f", "ng" to "ŋ", "kh" to "k", "gh" to "ɡ", "dh" to "d", "bh" to "b",
            "aa" to "ɑː", "ee" to "iː", "oo" to "uː", "ii" to "iː", "uu" to "uː", "ai" to "aɪ", "ei" to "eɪ", "ou" to "aʊ", "au" to "aʊ", "ck" to "k"
        )
        private val LETTERS = mapOf(
            'a' to "ɑ", 'b' to "b", 'c' to "k", 'd' to "d", 'e' to "ɛ", 'f' to "f", 'g' to "ɡ", 'h' to "h", 'i' to "ɪ", 'j' to "dʒ",
            'k' to "k", 'l' to "l", 'm' to "m", 'n' to "n", 'o' to "oʊ", 'p' to "p", 'q' to "k", 'r' to "ɹ", 's' to "s", 't' to "t",
            'u' to "ʊ", 'v' to "v", 'w' to "w", 'x' to "ks", 'y' to "j", 'z' to "z"
        )
    }
}

/** Numbers as they are said aloud. */
object Numbers {
    private val small = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen " +
        "sixteen seventeen eighteen nineteen").split(" ")
    private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(" ")

    fun words(token: String): List<String> {
        if (':' in token) {
            val parts = token.split(':')
            return parts.flatMapIndexed { i, part ->
                val n = part.toLongOrNull() ?: 0
                when {
                    i > 0 && n == 0L -> emptyList()
                    i > 0 && n < 10 -> listOf("oh", small[n.toInt()])
                    else -> whole(part)
                }
            }
        }
        val clean = token.replace(",", "")
        val parts = clean.split('.')
        return whole(parts[0]) + parts.drop(1).flatMap { after -> listOf("point") + after.map { small[it.digitToInt()] } }
    }

    private fun whole(digits: String): List<String> {
        val n = digits.toLongOrNull()
        // A code or phone number is said digit by digit.
        if (n == null || n >= 1_000_000_000 || (digits.length > 1 && digits[0] == '0')) return digits.map { small[it.digitToInt()] }
        return count(n)
    }

    private fun count(n: Long): List<String> = when {
        n < 20 -> listOf(small[n.toInt()])
        n < 100 -> listOf(tens[(n / 10 - 2).toInt()]) + if (n % 10 == 0L) emptyList() else listOf(small[(n % 10).toInt()])
        n < 1000 -> listOf(small[(n / 100).toInt()], "hundred") + if (n % 100 == 0L) emptyList() else count(n % 100)
        n < 1_000_000 -> count(n / 1000) + "thousand" + if (n % 1000 == 0L) emptyList() else count(n % 1000)
        else -> count(n / 1_000_000) + "million" + if (n % 1_000_000 == 0L) emptyList() else count(n % 1_000_000)
    }
}
