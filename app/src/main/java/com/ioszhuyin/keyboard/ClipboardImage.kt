package com.ioszhuyin.keyboard

import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import java.io.File

/**
 * Hands a copied picture to the app being typed in. The clipboard's own address is readable
 * by the keyboard only, so the app gets a temporary copy, replaced by the next paste.
 */
internal object ClipboardImage {
    private const val MAX_BYTES = 30L * 1024 * 1024

    fun isImage(description: ClipDescription?): Boolean = description?.hasMimeType("image/*") == true

    /** The picture's type when [info]'s editor says it takes such pictures from a keyboard. */
    fun acceptedType(context: Context, uri: Uri, description: ClipDescription, info: EditorInfo?): String? {
        if (info == null) return null
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.takeIf { it.startsWith("image/") }
            ?: (0 until description.mimeTypeCount).map(description::getMimeType).firstOrNull { it.startsWith("image/") }
            ?: return null
        return type.takeIf {
            EditorInfoCompat.getContentMimeTypes(info).any { ClipDescription.compareMimeTypes(type, it) }
        }
    }

    /** Call off the main thread. Null when the picture cannot be read or is too large. */
    fun copy(context: Context, uri: Uri, type: String): File? = runCatching {
        clear(context)
        val file = File(folder(context).apply { mkdirs() }, "${System.nanoTime()}.${type.substringAfter('/').filter(Char::isLetterOrDigit)}")
        context.contentResolver.openInputStream(uri)!!.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    check(total <= MAX_BYTES) { "Picture too large" }
                    output.write(buffer, 0, count)
                }
            }
        }
        file.takeIf { it.length() > 0 }
    }.getOrNull().also { if (it == null) clear(context) }

    fun commit(context: Context, connection: InputConnection, info: EditorInfo, file: File, type: String): Boolean {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.clipboard", file)
        val content = InputContentInfoCompat(uri, ClipDescription("圖片", arrayOf(type)), null)
        return InputConnectionCompat.commitContent(connection, info, content,
            InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
    }

    /**
     * Presses the app's own 貼上. A plain text box then types the picture's address, which is
     * taken out again. False when nothing useful happened.
     */
    fun pasteThroughApp(connection: InputConnection, uri: Uri): Boolean {
        val address = uri.toString()
        if (!connection.performContextMenuAction(android.R.id.paste)) return false
        if (connection.getTextBeforeCursor(address.length, 0)?.toString() != address) return true
        connection.deleteSurroundingText(address.length, 0)
        return false
    }

    fun clear(context: Context) { folder(context).deleteRecursively() }

    private fun folder(context: Context) = File(context.cacheDir, "clipboard_image")
}
