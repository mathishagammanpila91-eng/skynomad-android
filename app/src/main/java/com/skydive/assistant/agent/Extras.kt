package com.skydive.assistant.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** Skills that need no AI: starter code, box-and-arrow sketches and encyclopedia lookups. */
object Extras {
    /** File name and contents of a starter file. */
    fun code(language: String, name: String): Pair<String, String> {
        val base = name.replace(Regex("[^A-Za-z0-9_ -]"), "").trim().replace(' ', '_').ifBlank { "main" }
        val type = base.split('_', '-').joinToString("") { it.replaceFirstChar(Char::uppercase) }
        return when (language) {
            "python" -> "$base.py" to "def main():\n    print(\"Hello\")\n\n\nif __name__ == \"__main__\":\n    main()\n"
            "kotlin" -> "$base.kt" to "fun main() {\n    println(\"Hello\")\n}\n"
            "java" -> "$type.java" to "public class $type {\n    public static void main(String[] args) {\n        System.out.println(\"Hello\");\n    }\n}\n"
            "javascript" -> "$base.js" to "function main() {\n  console.log(\"Hello\");\n}\n\nmain();\n"
            "html" -> "$base.html" to "<!doctype html>\n<html lang=\"en\">\n<head>\n  <meta charset=\"utf-8\">\n  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n  <title>$base</title>\n</head>\n<body>\n  <h1>Hello</h1>\n</body>\n</html>\n"
            else -> "$base.sh" to "#!/usr/bin/env bash\nset -euo pipefail\n\necho \"Hello\"\n"
        }
    }

    /** A top-to-bottom flow chart as a PNG. */
    fun sketch(title: String, steps: List<String>): ByteArray {
        val width = 900
        val box = 130
        val gap = 70
        val top = if (title.isBlank()) 40 else 130
        val bitmap = Bitmap.createBitmap(width, top + steps.size * (box + gap), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { drawColor(Color.WHITE) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 34f; textAlign = Paint.Align.CENTER }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(2, 132, 199); style = Paint.Style.STROKE; strokeWidth = 5f }
        val mid = width / 2f
        fun fit(s: String) = text.breakText(s, true, width - 180f, null).let { if (it < s.length) s.take(it - 1) + "…" else s }
        if (title.isNotBlank()) canvas.drawText(fit(title), mid, 80f, text)
        steps.forEachIndexed { i, step ->
            val y = (top + i * (box + gap)).toFloat()
            canvas.drawRoundRect(RectF(60f, y, width - 60f, y + box), 24f, 24f, line)
            canvas.drawText(fit(step.replaceFirstChar(Char::uppercase)), mid, y + box / 2f + 12f, text)
            if (i < steps.lastIndex) {
                val end = y + box + gap
                canvas.drawLine(mid, y + box, mid, end, line)
                canvas.drawLine(mid, end, mid - 16f, end - 22f, line)
                canvas.drawLine(mid, end, mid + 16f, end - 22f, line)
            }
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); bitmap.recycle() }.toByteArray()
    }

    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    /** The first few sentences of Wikipedia's best match, or null. Only the search words are sent. */
    suspend fun lookUp(query: String): String? = withContext(Dispatchers.IO) {
        fun get(url: String) = http.newCall(Request.Builder().url(url).header("User-Agent", "Skynomad").build()).execute()
            .use { if (it.isSuccessful) JSONObject(it.body!!.string()) else null }
        runCatching {
            val title = get("https://en.wikipedia.org/w/api.php?action=query&list=search&srlimit=1&format=json&srsearch=${Uri.encode(query)}")
                ?.getJSONObject("query")?.getJSONArray("search")?.optJSONObject(0)?.getString("title") ?: return@runCatching null
            val summary = get("https://en.wikipedia.org/api/rest_v1/page/summary/${Uri.encode(title.replace(' ', '_'))}")?.optString("extract").orEmpty()
            summary.split(Regex("(?<=[.!?])\\s+")).take(3).joinToString(" ").take(500).takeIf { it.isNotBlank() }?.let { "$it (Wikipedia: $title)" }
        }.getOrNull()
    }
}
