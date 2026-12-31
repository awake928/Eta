package io.github.mangi.eta.ui.markdown

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import io.github.mangi.eta.ui.components.EtaMonospace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 行内渲染的聊天场景宽松规则：模型常写 `**加粗。**接下文`，按 CommonMark flanking
 * 规则不构成强调（解析器留下落单分隔符），渲染层按书写意图宽松配对。
 */
class MarkdownInlineTest {
    @Test
    fun downloadPreviewIsClickableButNotAnExternalUrl() {
        val url = "file:///sdcard/Download/预览%201.PNG"
        val text = paragraphOf("[查看]($url)").text
        val link = text.getLinkAnnotations(0, text.length).single().item
        assertTrue(link is androidx.compose.ui.text.LinkAnnotation.Clickable)
        assertEquals("/storage/emulated/0/Download/预览 1.PNG", downloadLink(url)?.path)
    }

    @Test
    fun localFileLabelsFollowActualExtension() {
        for (ext in listOf("pdf", "TXT", "zip", "apk", "7z", "docx", "xlsx", "pptx", "mp4", "flac")) {
            val text = paragraphOf("[预览](file:///sdcard/Download/awake/sample.$ext)").text
            assertEquals("【${ext.uppercase()}】预览", text.text)
            assertTrue(text.getLinkAnnotations(0, text.length).single().item is androidx.compose.ui.text.LinkAnnotation.Clickable)
        }
    }

    @Test
    fun downloadsOnly() {
        listOf("Download2/a.pdf", "Download/awake/%2e%2e/a.txt", "Download/.hidden/a.zip",
            "Pictures/a.png", "Download/%E2%80%AEa.apk", "Download/a.apk.exe").forEach {
            assertEquals(null, downloadLink("file:///sdcard/$it"))
        }
    }

    @Test
    fun headerSniffingRejectsRenamedFiles() {
        val fakePdf = "this is text pretending to be a pdf".toByteArray()
        assertFalse(headerMatches("pdf", fakePdf))
        assertTrue(headerMatches("pdf", "%PDF-1.7\n".toByteArray()))
        assertTrue(headerMatches("zip", byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0)))
        assertFalse(headerMatches("zip", fakePdf))
        assertTrue(headerMatches("7z", byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)))
        assertTrue(headerMatches("mp4", byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())))
        assertFalse(headerMatches("mp4", fakePdf))
        assertTrue(headerMatches("flac", "fLaC".toByteArray()))
        assertTrue(headerMatches("wav", "RIFF....WAVE".toByteArray()))
        assertFalse(headerMatches("wav", "RIFFxxxxAVI ".toByteArray()))
        assertTrue(headerMatches("mp3", "ID3\u0003".toByteArray()))
        assertFalse(headerMatches("mp3", fakePdf))
        assertTrue(headerMatches("apk", byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0)))
    }

    fun rejectUnsafePreviewLinks() {
        listOf("file:///sdcard/Download/%2e%2e/a.png", "file:///sdcard/Download/a.sh",
            "file:///sdcard/DCIM/a.png", "file://host/sdcard/Download/a.jpg",
            "file:///sdcard/Download/a.jpg?x", "file:///sdcard/Download/%00.webp"
        ).forEach { assertEquals(null, downloadLink(it)) }
    }


    @Test
    fun boldClosingBetweenCjkPunctuationAndTextIsPairedByIntent() {
        val paragraph = paragraphOf("**这不代表你的真机。**但你研究")

        assertEquals("这不代表你的真机。但你研究", paragraph.text.text)
        assertTrue(paragraph.text.hasSpanCovering("这不代表你的真机。") { it.fontWeight == FontWeight.Bold })
        assertFalse(paragraph.text.hasSpanCovering("但你研究") { it.fontWeight == FontWeight.Bold })
    }

    @Test
    fun boldFollowedImmediatelyByCjkTextIsPairedByIntent() {
        val paragraph = paragraphOf("**我建议你先别把假期变成“大厂题库全背一遍”。**先准备好：")

        assertFalse(paragraph.text.text.contains('*'))
        assertTrue(paragraph.text.hasSpanCovering("我建议你先别把假期变成“大厂题库全背一遍”。") { it.fontWeight == FontWeight.Bold })
        assertFalse(paragraph.text.hasSpanCovering("先准备好") { it.fontWeight == FontWeight.Bold })
    }

    @Test
    fun boldAroundInlineCodeInCjkSentenceIsPairedByIntent() {
        val paragraph = paragraphOf("发现 **Android 17 的 `mmd`（内存管理守护程序）**值得你了解")

        assertFalse(paragraph.text.text.contains('*'))
        assertTrue(paragraph.text.hasSpanCovering("内存管理守护程序") { it.fontWeight == FontWeight.Bold })
        assertTrue(paragraph.text.hasSpanCovering("mmd") { it.fontFamily == EtaMonospace })
    }

    @Test
    fun unmatchedDelimiterStaysLiteral() {
        val paragraph = paragraphOf("未闭合 **标记")

        assertEquals("未闭合 **标记", paragraph.text.text)
        assertFalse(paragraph.text.hasSpanCovering("标记") { it.fontWeight == FontWeight.Bold })
    }

    @Test
    fun spacedAsterisksStayLiteral() {
        val paragraph = paragraphOf("2 * 3 * 4")

        assertEquals("2 * 3 * 4", paragraph.text.text)
        assertTrue(paragraph.text.spanStyles.isEmpty())
    }

    @Test
    fun looseSingleStarPairsAsItalic() {
        val paragraph = paragraphOf("这是 *斜体* 内容")

        assertFalse(paragraph.text.text.contains('*'))
        assertTrue(paragraph.text.hasSpanCovering("斜体") { it.fontStyle == FontStyle.Italic })
    }

    @Test
    fun looseTildePairsAsStrikethrough() {
        val paragraph = paragraphOf("这是 ~~删除线~~ 内容")

        assertFalse(paragraph.text.text.contains('~'))
        assertTrue(paragraph.text.hasSpanCovering("删除线") { it.textDecoration == TextDecoration.LineThrough })
    }

    @Test
    fun parserStrongKeepsWorkingWithoutLoosePairing() {
        val paragraph = paragraphOf("普通 **加粗** 普通")

        assertEquals("普通 加粗 普通", paragraph.text.text)
        assertTrue(paragraph.text.hasSpanCovering("加粗") { it.fontWeight == FontWeight.Bold })
    }

    @Test
    fun nestedLooseEmphasisPairsIndependently() {
        val paragraph = paragraphOf("**加粗 *斜体* 结束**接")

        assertFalse(paragraph.text.text.contains('*'))
        assertTrue(paragraph.text.hasSpanCovering("结束") { it.fontWeight == FontWeight.Bold })
        assertTrue(paragraph.text.hasSpanCovering("斜体") { it.fontStyle == FontStyle.Italic })
    }

    @Test
    fun streamingPrefixAndFinalTextRenderTheSameBold() {
        val partial = paragraphOf("**它。", isComplete = false)
        val complete = paragraphOf("**它。**但", isComplete = true)

        assertTrue(partial.text.hasSpanCovering("它。") { it.fontWeight == FontWeight.Bold })
        assertEquals("它。但", complete.text.text)
        assertTrue(complete.text.hasSpanCovering("它。") { it.fontWeight == FontWeight.Bold })
    }

    @Test
    fun kbdTagRendersContentAsInlineCode() {
        val paragraph = paragraphOf("按 <kbd>Ctrl</kbd> 继续")

        assertFalse(paragraph.text.text.contains('<'))
        assertTrue(paragraph.text.text.contains("Ctrl"))
        assertTrue(paragraph.text.hasSpanCovering("Ctrl") { it.fontFamily == EtaMonospace })
    }

    private fun paragraphOf(source: String, isComplete: Boolean = true): MarkdownParagraph =
        StreamingGfmParserSession().parse(source, isComplete = isComplete)
            .document.blocks.filterIsInstance<MarkdownParagraph>().single()

    private fun AnnotatedString.hasSpanCovering(
        substring: String,
        predicate: (SpanStyle) -> Boolean,
    ): Boolean {
        val start = text.indexOf(substring)
        if (start < 0) return false
        val end = start + substring.length
        return spanStyles.any { range ->
            range.start <= start && range.end >= end && predicate(range.item)
        }
    }
}
