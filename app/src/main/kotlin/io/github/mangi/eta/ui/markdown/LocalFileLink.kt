package io.github.mangi.eta.ui.markdown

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

internal data class DownloadLink(val path: String, val extension: String, val mime: String) {
    val image get() = mime.startsWith("image/")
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

private fun DownloadLink.readableFile(): File? = runCatching {
    val file = File(path).canonicalFile
    if (file.path != path || !file.isFile || !file.canRead()) return null
    if (image) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outMimeType != mime || bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    } else {
        file.inputStream().use { /* Check actual read access before granting a URI. */ }
    }
    file
}.getOrNull()

private fun Context.notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

private fun Context.openDownload(file: File, link: DownloadLink) {
    if (link.extension == "apk" && !runCatching { packageManager.canRequestPackageInstalls() }.getOrDefault(false)) {
        notice("Eta 无安装权限，请在文件管理器中打开 ${file.name}")
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, link.mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(view, "打开 ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { notice("无法打开文件，请使用文件管理器") }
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
