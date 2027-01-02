package com.modlab.sandbox.core.designsystem.components

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModLabMarkdownParserTest {
    @Test
    fun `parseBlocks handles changelog headings, alerts, blockquotes, lists, dividers, and paragraphs`() {
        val sample = """
            ## [1.5.1] - 2027-01-01

            > [!IMPORTANT]
            > 升级后建议清理旧沙盒缓存。

            ### 修复与改进
            - 修复 **API 100–102** 范围重叠
              - 支持子级缩进 `libxposed`
            1. 第一步操作
            2. 第二步确认

            > 普通引用行

            ---

            查看 [发布页](https://github.com/laoxinH/modlab-sandbox) 了解更多。
        """.trimIndent()

        val blocks = ModLabMarkdownParser.parseBlocks(sample)
        assertEquals(
            listOf(
                MarkdownBlock.Heading(2, "[1.5.1] - 2027-01-01"),
                MarkdownBlock.Alert(MarkdownAlertType.IMPORTANT, listOf("升级后建议清理旧沙盒缓存。")),
                MarkdownBlock.Heading(3, "修复与改进"),
                MarkdownBlock.BulletItem(0, "修复 **API 100–102** 范围重叠"),
                MarkdownBlock.BulletItem(1, "支持子级缩进 `libxposed`"),
                MarkdownBlock.OrderedItem("1", 0, "第一步操作"),
                MarkdownBlock.OrderedItem("2", 0, "第二步确认"),
                MarkdownBlock.BlockQuote(listOf("普通引用行")),
                MarkdownBlock.Divider,
                MarkdownBlock.Paragraph("查看 [发布页](https://github.com/laoxinH/modlab-sandbox) 了解更多。"),
            ),
            blocks,
        )
    }

    @Test
    fun `parseInline extracts bold, italic, code, and links and keeps unclosed tokens literal`() {
        val tokens = ModLabMarkdownParser.parseInline(
            "支持 **加粗**、*斜体*、`code_val` 和 [GitHub](https://example.com)!",
        )
        assertEquals(
            listOf(
                MarkdownInlineToken.Plain("支持 "),
                MarkdownInlineToken.Bold("加粗"),
                MarkdownInlineToken.Plain("、"),
                MarkdownInlineToken.Italic("斜体"),
                MarkdownInlineToken.Plain("、"),
                MarkdownInlineToken.Code("code_val"),
                MarkdownInlineToken.Plain(" 和 "),
                MarkdownInlineToken.Link("GitHub", "https://example.com"),
                MarkdownInlineToken.Plain("!"),
            ),
            tokens,
        )

        val unclosed = ModLabMarkdownParser.parseInline("未闭合 **bold 和 `code")
        assertTrue(unclosed.all { it is MarkdownInlineToken.Plain })
    }

    @Test
    fun `isSafeMarkdownLinkUrl allows only http and https urls`() {
        assertTrue(isSafeMarkdownLinkUrl("https://github.com/laoxinH/modlab-sandbox"))
        assertTrue(isSafeMarkdownLinkUrl("  HTTP://example.com/path  "))
        assertFalse(isSafeMarkdownLinkUrl("javascript:alert(1)"))
        assertFalse(isSafeMarkdownLinkUrl("file:///etc/passwd"))
        assertFalse(isSafeMarkdownLinkUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(isSafeMarkdownLinkUrl("mailto:test@example.com"))
        assertFalse(isSafeMarkdownLinkUrl("   "))
    }
}
