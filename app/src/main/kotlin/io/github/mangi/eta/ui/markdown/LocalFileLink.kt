package io.github.mangi.eta.ui.markdown

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.core.content.FileProvider
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val types = mapOf(
    "png" to "image/png", "jpeg" to "image/jpeg", "jpg" to "image/jpeg", "webp" to "image/webp",
    "pdf" to "application/pdf", "txt" to "text/plain", "md" to "text/markdown", "csv" to "text/csv",
    "doc" to "application/msword", "xls" to "application/vnd.ms-excel", "ppt" to "application/vnd.ms-powerpoint",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "zip" to "application/zip", "7z" to "application/x-7z-compressed", "rar" to "application/vnd.rar",
    "tar" to "application/x-tar", "gz" to "application/gzip",
    "mp4" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm",
    "mp3" to "audio/mpeg", "wav" to "audio/wav", "flac" to "audio/flac", "m4a" to "audio/mp4",
    "apk" to "application/vnd.android.package-archive",
)

private val textExtensions = setOf("txt", "md", "csv")

internal data class DownloadLink(val path: String, val extension: String, val mime: String) {
    val image get() = mime.startsWith("image/")
    val text get() = extension in textExtensions
}

// Pure parsing only. Never retain a Context or touch storage in cached Markdown.
internal fun downloadLink(url: String): DownloadLink? {
    if (!url.startsWith("file:///") || url.length > 4096) return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.rawAuthority != null || uri.rawQuery != null || uri.rawFragment != null) return null
    val raw = uri.path ?: return null
    val path = if (raw.startsWith("/sdcard/")) "/storage/emulated/0/" + raw.removePrefix("/sdcard/") else raw
    if (!path.startsWith("/storage/emulated/0/Download/")) return null
    if (path.any { it.isISOControl() || it == '\\' || it.category == CharCategory.FORMAT }) return null
    if (path.drop(1).split('/').any { it.isBlank() || it == ".." || it.startsWith('.') }) return null
    val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    return DownloadLink(path, ext, types[ext] ?: return null)
}

// Content sniffing: a renamed text file must not be handed to a PDF reader.
internal fun headerMatches(extension: String, h: ByteArray): Boolean {
    fun at(i: Int, vararg b: Int) = i + b.size <= h.size && b.withIndex().all { (k, v) -> (h[i + k].toInt() and 0xFF) == v }
    fun asciiAt(i: Int, s: String) = i + s.length <= h.size && s.indices.all { (h[i + it].toInt() and 0xFF) == s[it].code }
    return when (extension) {
        "pdf" -> asciiAt(0, "%PDF-")
        "zip", "docx", "xlsx", "pptx", "apk" -> at(0, 0x50, 0x4B, 0x03, 0x04) || at(0, 0x50, 0x4B, 0x05, 0x06)
        "7z" -> at(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)
        "rar" -> at(0, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)
        "gz" -> at(0, 0x1F, 0x8B)
        "tar" -> asciiAt(257, "ustar")
        "mp4", "m4a" -> asciiAt(4, "ftyp")
        "mkv", "webm" -> at(0, 0x1A, 0x45, 0xDF, 0xA3)
        "mp3" -> asciiAt(0, "ID3") || (h.size >= 2 && (h[0].toInt() and 0xFF) == 0xFF && (h[1].toInt() and 0xE0) == 0xE0)
        "wav" -> asciiAt(0, "RIFF") && asciiAt(8, "WAVE")
        "flac" -> asciiAt(0, "fLaC")
        else -> false
    }
}

// Legacy Office containers are real OLE compound files, not ZIP.
private fun oleMatches(extension: String, h: ByteArray): Boolean {
    val magic = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
    return (extension == "doc" || extension == "xls" || extension == "ppt") && h.size >= magic.size && magic.indices.all { h[it] == magic[it] }
}

private fun zipMatches(extension: String, file: File): Boolean = runCatching {
    ZipFile(file).use { zip ->
        when (extension) {
            "docx" -> zip.getEntry("word/document.xml") != null
            "xlsx" -> zip.getEntry("xl/workbook.xml") != null
            "pptx" -> zip.getEntry("ppt/presentation.xml") != null
            "apk" -> zip.getEntry("AndroidManifest.xml") != null
            else -> true
        }
    }
}.getOrDefault(false)

// Text must decode as UTF-8 and contain no binary control noise.
private fun textMatches(file: File): Boolean = runCatching {
    val sample = file.inputStream().use { it.readNBytes(64 * 1024) }
    if (sample.isEmpty()) return@runCatching true // empty .txt is still text
    val decoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    val text = decoder.decode(ByteBuffer.wrap(sample)).toString()
    text.none { it == '\u0000' || (it.code < 0x20 && it != '\n' && it != '\r' && it != '\t' && it.code != 0x0C) }
}.getOrDefault(false)

private fun DownloadLink.readableFile(): File? = runCatching {
    val file = File(path).canonicalFile
    if (file.path != path || !file.isFile || !file.canRead()) return null
    if (image) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        return file.takeIf { bounds.outMimeType == mime && bounds.outWidth > 0 && bounds.outHeight > 0 }
    }
    val header = file.inputStream().use { it.readNBytes(512) }
    val ok = when {
        text -> textMatches(file)
        extension in setOf("doc", "xls", "ppt") -> oleMatches(extension, header)
        extension in setOf("zip", "docx", "xlsx", "pptx", "apk") -> headerMatches(extension, header) && zipMatches(extension, file)
        else -> headerMatches(extension, header)
    }
    file.takeIf { ok }
}.getOrNull()

private fun Context.notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

private fun Context.openDownload(file: File, link: DownloadLink) {
    if (link.extension == "apk" && !runCatching { packageManager.canRequestPackageInstalls() }.getOrDefault(false)) {
        notice("Eta 无安装权限，请在文件管理器中打开 ${file.name}")
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        // Plain ACTION_VIEW: the system uses the default app when one is set, and only
        // shows a chooser when there is no default handler.
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, link.mime)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(view)
    }.onFailure { error ->
        if (error is ActivityNotFoundException) notice("没有可打开该文件的应用")
        else notice("无法打开文件，请使用文件管理器")
    }
}

@Composable
internal fun AnnotatedString.bindLocalFiles(): AnnotatedString {
    if (!remember(this) { getLinkAnnotations(0, length).any { it.item is LinkAnnotation.Clickable } }) return this
    val viewer = LocalChatImagePreviewer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(this, viewer, context, scope) {
        mapAnnotations { range ->
            val link = range.item as? LinkAnnotation.Clickable ?: return@mapAnnotations range
            val target = downloadLink(link.tag) ?: return@mapAnnotations range
            val bound = LinkAnnotation.Clickable(link.tag, link.styles) {
                scope.launch {
                    val file = withContext(Dispatchers.IO) { target.readableFile() }
                    when {
                        file == null -> context.notice("文件不存在、无权限或格式不支持")
                        !target.image -> context.openDownload(file, target)
                        viewer == null -> context.notice("请在主聊天窗口查看图片")
                        else -> viewer.open(listOf(file.path))
                    }
                }
            }
            AnnotatedString.Range(bound, range.start, range.end, range.tag)
        }
    }
}
