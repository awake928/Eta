package io.github.mangi.eta.ui.markdown

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import java.io.File
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Parsing is pure: cached Markdown retains neither a Context nor a viewer.
internal fun localImagePath(url: String): String? {
    if (!url.startsWith("file:///") || url.length > 4096) return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.rawAuthority != null || uri.rawQuery != null || uri.rawFragment != null) return null
    val path = uri.path.replaceFirst(Regex("^/sdcard/"), "/storage/emulated/0/")
    if (!path.startsWith("/storage/emulated/0/Download/")) return null
    if (path.any { it.isISOControl() || it == '\\' } || path.split('/').any { it == ".." || it == "." }) return null
    return path.takeIf { it.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp") }
}

private fun readableImage(url: String): String? = runCatching {
    val path = localImagePath(url) ?: return null
    val file = File(path).canonicalFile
    if (file.path != path || !file.isFile || !file.canRead()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outMimeType !in setOf("image/png", "image/jpeg", "image/webp")) return null
    path.takeIf { bounds.outWidth > 0 && bounds.outHeight > 0 }
}.getOrNull()

@Composable
internal fun AnnotatedString.bindLocalImages(): AnnotatedString {
    if (!remember(this) { getLinkAnnotations(0, length).any { it.item is LinkAnnotation.Clickable } }) return this
    val viewer = LocalChatImagePreviewer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(this, viewer, context, scope) {
        mapAnnotations { range ->
            val link = range.item as? LinkAnnotation.Clickable ?: return@mapAnnotations range
            if (localImagePath(link.tag) == null) return@mapAnnotations range
            val bound = LinkAnnotation.Clickable(link.tag, link.styles) {
                scope.launch {
                    val path = withContext(Dispatchers.IO) { readableImage(link.tag) }
                    when {
                        viewer == null -> Toast.makeText(context, "请在主聊天窗口查看图片", Toast.LENGTH_SHORT).show()
                        path == null -> Toast.makeText(context, "图片不存在、无权限或格式不支持", Toast.LENGTH_SHORT).show()
                        else -> viewer.open(listOf(path))
                    }
                }
            }
            AnnotatedString.Range(bound, range.start, range.end, range.tag)
        }
    }
}
