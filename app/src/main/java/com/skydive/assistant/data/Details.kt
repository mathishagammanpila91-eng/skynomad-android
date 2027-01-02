package com.skydive.assistant.data

/**
 * What the user saved for filling in forms. The AI is told which details exist and asks for one by
 * name; the values are typed on the phone and are removed from anything sent out.
 */
object Details {
    val FIELDS = listOf("name", "email", "phone", "address", "postcode")

    /** [saved] maps a field name to its value. */
    fun hide(text: String, saved: Map<String, String>): String =
        saved.entries.sortedByDescending { it.value.length }.fold(text) { out, (field, value) ->
            // Whole words only, so a name like "Sam" leaves "Samsung" alone.
            if (value.trim().length < 3) out
            else out.replace(Regex("(?<![\\p{L}\\p{N}])${Regex.escape(value.trim())}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE), "[my $field]")
        }
}
