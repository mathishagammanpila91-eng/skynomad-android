package com.skydive.assistant.service

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.skydive.assistant.agent.SkillParser
import com.skydive.assistant.data.FileQuery
import java.time.Instant
import java.time.ZoneId

/** Finds, reads and saves files through Android's own file index. */
class PhoneFiles(private val context: Context) {
    data class Found(val uri: Uri, val name: String, val mime: String, val addedMs: Long)

    /** Newest first. */
    fun find(q: FileQuery): List<Found> {
        val out = ArrayList<Found>()
        val c = MediaStore.Files.FileColumns.DISPLAY_NAME
        context.contentResolver.query(
            ALL, arrayOf(MediaStore.Files.FileColumns._ID, c, MediaStore.Files.FileColumns.MIME_TYPE, MediaStore.Files.FileColumns.DATE_ADDED),
            null, null, "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
        )?.use { rows ->
            while (rows.moveToNext()) {
                val name = rows.getString(1) ?: continue
                val mime = rows.getString(2) ?: continue // folders have none
                val added = rows.getLong(3) * 1000
                val day = Instant.ofEpochMilli(added).atZone(ZoneId.systemDefault()).toLocalDate()
                if (SkillParser.matches(q, name, day)) out.add(Found(ContentUris.withAppendedId(ALL, rows.getLong(0)), name, mime, added))
            }
        }
        return out
    }

    fun latestImage(screenshot: Boolean): Found? {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        context.contentResolver.query(
            images, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.BUCKET_DISPLAY_NAME),
            null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { rows ->
            while (rows.moveToNext()) {
                val isShot = "${rows.getString(1)} ${rows.getString(4)}".contains("screenshot", true)
                if (isShot == screenshot) {
                    return Found(ContentUris.withAppendedId(images, rows.getLong(0)), rows.getString(1).orEmpty(), rows.getString(2) ?: "image/*", rows.getLong(3) * 1000)
                }
            }
        }
        return null
    }

    fun read(uri: Uri): ByteArray = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    fun overwrite(uri: Uri, data: ByteArray) = context.contentResolver.openOutputStream(uri, "rwt")!!.use { it.write(data) }

    /** Saves into Download/Skynomad; Android adds " (1)" when the name is taken. */
    fun create(name: String, mime: String, data: ByteArray): Found {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
        }
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Skynomad")
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).resolve("Skynomad").apply { mkdirs() }
            val file = generateSequence(0) { it + 1 }.map { n -> dir.resolve(if (n == 0) name else "${name.substringBeforeLast('.')} ($n).${name.substringAfterLast('.')}") }.first { !it.exists() }
            @Suppress("DEPRECATION")
            values.put(MediaStore.MediaColumns.DATA, file.path)
            context.contentResolver.insert(ALL, values)
        } ?: error("Android didn't let me create the file.")
        overwrite(uri, data)
        return Found(uri, nameOf(uri) ?: name, mime, System.currentTimeMillis())
    }

    fun nameOf(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** False when no app on the phone can open it. */
    fun open(f: Found): Boolean = runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(f.uri, f.mime)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        )
    }.isSuccess

    private companion object {
        val ALL: Uri = MediaStore.Files.getContentUri("external")
    }
}
