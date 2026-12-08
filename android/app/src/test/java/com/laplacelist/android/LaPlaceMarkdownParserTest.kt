package com.laplacelist.android

import com.laplace.ui.patterns.LaPlaceInlineSpan
import com.laplace.ui.patterns.LaPlaceMarkdownAlignment
import com.laplace.ui.patterns.LaPlaceMarkdownBlock
import com.laplace.ui.patterns.parseLaPlaceInlineMarkdown
import com.laplace.ui.patterns.parseLaPlaceMarkdown
import com.laplace.ui.patterns.toPlainText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests for shared LDS 3.0 Markdown parsing ([parseLaPlaceMarkdown] &
 * [parseLaPlaceInlineMarkdown]) as consumed by LaPlace-List Android (`AiScreen` & `DailyBriefingSheet`).
 */
class LaPlaceMarkdownParserTest {

    @Test
    fun calendarAssistantResponse_parsesHeadingsCjkBoldAndScheduleTableCleanly() {
        val raw = """
            ## 当前日历 | 2026 年 12 月

            今天是 **12 月 6 日，星期日**。当前有 **3 个可见日历本**：默认日历、中国节假日·传统节日·二十四节气、日本国民祝日·传统节日·振替休日。

            ### 默认日历：每日作息

            以下 4 项日程自 12 月 2 日起每天重复，今天也适用。

            | 时间 | 日程 |
            |---|---|
            | 08:00-09:00 | 晨间整理、阅读、早餐 |
            | 09:00-11:00 | 方案评审（可与文档互换） |
            | 14:00-16:00 | 文档撰写（可与评审互换） |
            | 18:00-19:00 | **体能训练**与拉伸 |
        """.trimIndent()

        val blocks = parseLaPlaceMarkdown(raw)
        assertEquals(5, blocks.size)

        // 1. H2 heading containing pipe character must stay a Heading (never misparsed as table)
        val h2 = blocks[0] as LaPlaceMarkdownBlock.Heading
        assertEquals(2, h2.level)
        assertEquals("当前日历 | 2026 年 12 月", h2.text)

        // 2. Paragraph with CJK punctuation directly adjacent to **bold** delimiters
        val intro = blocks[1] as LaPlaceMarkdownBlock.Paragraph
        assertEquals(
            "今天是 12 月 6 日，星期日。当前有 3 个可见日历本：默认日历、中国节假日·传统节日·二十四节气、日本国民祝日·传统节日·振替休日。",
            intro.spans.toPlainText()
        )
        assertFalse("No raw asterisks should remain", intro.spans.toPlainText().contains('*'))
        val boldTexts = intro.spans.filterIsInstance<LaPlaceInlineSpan.Bold>().map { it.children.toPlainText() }
        assertEquals(listOf("12 月 6 日，星期日", "3 个可见日历本"), boldTexts)

        // 3. H3 heading
        val h3 = blocks[2] as LaPlaceMarkdownBlock.Heading
        assertEquals(3, h3.level)
        assertEquals("默认日历：每日作息", h3.text)

        // 4. Body paragraph
        val note = blocks[3] as LaPlaceMarkdownBlock.Paragraph
        assertEquals("以下 4 项日程自 12 月 2 日起每天重复，今天也适用。", note.spans.toPlainText())

        // 5. GFM 2-column table with inline bold inside cell
        val table = blocks[4] as LaPlaceMarkdownBlock.Table
        assertEquals(listOf("时间", "日程"), table.headers)
        assertEquals(
            listOf(LaPlaceMarkdownAlignment.START, LaPlaceMarkdownAlignment.START),
            table.alignments
        )
        assertEquals(4, table.rows.size)
        assertEquals(listOf("08:00-09:00", "晨间整理、阅读、早餐"), table.rows[0])
        assertEquals(listOf("09:00-11:00", "方案评审（可与文档互换）"), table.rows[1])

        // Inline markdown inside body cell is parsed into spans
        val lastCellSpans = table.rowSpans[3][1]
        assertEquals("体能训练与拉伸", lastCellSpans.toPlainText())
        assertTrue(lastCellSpans.any { it is LaPlaceInlineSpan.Bold && it.children.toPlainText() == "体能训练" })
    }

    @Test
    fun headings_allSixLevelsClosingHashesAndNonHeadingHashtags() {
        val raw = """
            # 一级标题
            ## 二级标题 ##
            ### 三级 **加粗** 标题
            #### 四级标题
            ##### 五级标题
            ###### 六级标题
            ## C#
            #普通标签不是标题
        """.trimIndent()

        val blocks = parseLaPlaceMarkdown(raw)
        assertEquals(8, blocks.size)

        for (level in 1..6) {
            val h = blocks[level - 1] as LaPlaceMarkdownBlock.Heading
            assertEquals(level, h.level)
        }
        assertEquals("二级标题", (blocks[1] as LaPlaceMarkdownBlock.Heading).text)
        assertEquals("三级 加粗 标题", (blocks[2] as LaPlaceMarkdownBlock.Heading).spans.toPlainText())
        assertEquals("C#", (blocks[6] as LaPlaceMarkdownBlock.Heading).text)

        // `#普通标签不是标题` (no space after #) must remain a Paragraph, never silently dropped
        val hashtagPara = blocks[7] as LaPlaceMarkdownBlock.Paragraph
        assertEquals("#普通标签不是标题", hashtagPara.text)
    }

    @Test
    fun inlineMarkdown_cjkPunctuationSnakeCaseMathAndNestedStyles() {
        val cjk = parseLaPlaceInlineMarkdown("（**重要**）、**关键**：「*斜体*」与***粗斜体***，还有~~旧计划~~和`sync_seq`。")
        assertEquals("（重要）、关键：「斜体」与粗斜体，还有旧计划和sync_seq。", cjk.toPlainText())
        assertFalse(cjk.toPlainText().contains('*'))
        assertFalse(cjk.toPlainText().contains('~'))
        assertTrue(cjk.any { it is LaPlaceInlineSpan.Bold && it.children.toPlainText() == "重要" })
        assertTrue(cjk.any { it is LaPlaceInlineSpan.Bold && it.children.toPlainText() == "关键" })
        assertTrue(cjk.any { it is LaPlaceInlineSpan.Italic && it.children.toPlainText() == "斜体" })
        assertTrue(cjk.any { it is LaPlaceInlineSpan.BoldItalic && it.children.toPlainText() == "粗斜体" })
        assertTrue(cjk.any { it is LaPlaceInlineSpan.Strikethrough && it.children.toPlainText() == "旧计划" })
        assertTrue(cjk.any { it is LaPlaceInlineSpan.Code && it.code == "sync_seq" })

        // Underscore bold/italic works while preserving snake_case identifiers
        val underscores = parseLaPlaceInlineMarkdown("字段 calendar_id 和 foo_bar_baz 保持原样，__粗体__ 与 _斜体_ 正常渲染。")
        assertEquals("字段 calendar_id 和 foo_bar_baz 保持原样，粗体 与 斜体 正常渲染。", underscores.toPlainText())
        assertTrue(underscores.any { it is LaPlaceInlineSpan.Bold && it.children.toPlainText() == "粗体" })
        assertTrue(underscores.any { it is LaPlaceInlineSpan.Italic && it.children.toPlainText() == "斜体" })

        // Math multiplication with spaces around `*` must not become italic
        val math = parseLaPlaceInlineMarkdown("面积为 2 * 3 * 4 = 24")
        assertEquals("面积为 2 * 3 * 4 = 24", math.toPlainText())
        assertTrue(math.none { it is LaPlaceInlineSpan.Italic })

        // Escaped delimiters stay literal
        val escaped = parseLaPlaceInlineMarkdown("""\*不是斜体\* 与 \`不是代码\`""")
        assertEquals("*不是斜体* 与 `不是代码`", escaped.toPlainText())
    }

    @Test
    fun linksAndAutolinks_preserveBalancedParensAndFormattedLabels() {
        val spans = parseLaPlaceInlineMarkdown(
            "参考 [**设计规范**](https://example.com/docs/v3_(final)) 以及 https://example.com/status。"
        )
        val links = spans.filterIsInstance<LaPlaceInlineSpan.Link>()
        assertEquals(2, links.size)
        assertEquals("设计规范", links[0].label.toPlainText())
        assertTrue(links[0].label.any { it is LaPlaceInlineSpan.Bold })
        assertEquals("https://example.com/docs/v3_(final)", links[0].url)
        assertEquals("https://example.com/status", links[1].url)
    }

    @Test
    fun lists_unorderedOrderedChecklistsAndNestedIndentation() {
        val raw = """
            - [x] 完成每日简报 Markdown 渲染
            - [ ] 核对表格列对齐
              - 子项 A
              - 子项 B
            1. 第一步：解析块级结构
            2) 第二步：渲染内联样式
        """.trimIndent()

        val blocks = parseLaPlaceMarkdown(raw)
        assertEquals(1, blocks.size)
        val list = blocks[0] as LaPlaceMarkdownBlock.ListBlock
        assertEquals(6, list.items.size)

        assertEquals(true, list.items[0].checked)
        assertEquals(0, list.items[0].indentLevel)
        assertEquals("完成每日简报 Markdown 渲染", list.items[0].spans.toPlainText())

        assertEquals(false, list.items[1].checked)
        assertEquals(0, list.items[1].indentLevel)

        assertNull(list.items[2].checked)
        assertEquals(1, list.items[2].indentLevel)
        assertEquals("子项 A", list.items[2].spans.toPlainText())

        assertEquals(1, list.items[3].indentLevel)
        assertEquals("子项 B", list.items[3].spans.toPlainText())

        assertTrue(list.items[4].ordered)
        assertEquals("1.", list.items[4].marker)
        assertTrue(list.items[5].ordered)
        assertEquals("2)", list.items[5].marker)
    }

    @Test
    fun codeFences_backticksTildesAndStreamingUnclosedFence() {
        val raw = """
            ```kotlin
            fun greet(name: String) = "Hello, ${'$'}name"
            ```

            ~~~sql
            SELECT id, title FROM tasks;
            ~~~

            ```json
            {"status": "streaming"
        """.trimIndent()

        val blocks = parseLaPlaceMarkdown(raw)
        assertEquals(3, blocks.size)

        val kotlinBlock = blocks[0] as LaPlaceMarkdownBlock.CodeBlock
        assertEquals("kotlin", kotlinBlock.language)
        assertEquals("""fun greet(name: String) = "Hello, ${'$'}name"""", kotlinBlock.code)

        val sqlBlock = blocks[1] as LaPlaceMarkdownBlock.CodeBlock
        assertEquals("sql", sqlBlock.language)
        assertEquals("SELECT id, title FROM tasks;", sqlBlock.code)

        // Unclosed fence while streaming must still parse cleanly without dropping code
        val streamingBlock = blocks[2] as LaPlaceMarkdownBlock.CodeBlock
        assertEquals("json", streamingBlock.language)
        assertEquals("""{"status": "streaming"""", streamingBlock.code)
    }

    @Test
    fun blockquotesAndHorizontalRules_parseNestedBlocksCleanly() {
        val raw = """
            > **提示**：今日仍有 2 项高优待办。
            > - 完成代码评审
            > - 更新发布说明

            ---

            ***
        """.trimIndent()

        val blocks = parseLaPlaceMarkdown(raw)
        assertEquals(3, blocks.size)

        val quote = blocks[0] as LaPlaceMarkdownBlock.Blockquote
        assertEquals(2, quote.blocks.size)
        val qPara = quote.blocks[0] as LaPlaceMarkdownBlock.Paragraph
        assertEquals("提示：今日仍有 2 项高优待办。", qPara.spans.toPlainText())
        assertTrue(quote.blocks[1] is LaPlaceMarkdownBlock.ListBlock)

        assertEquals(LaPlaceMarkdownBlock.HorizontalRule, blocks[1])
        assertEquals(LaPlaceMarkdownBlock.HorizontalRule, blocks[2])
    }

    @Test
    fun gfmTables_alignmentsOuterPipesOptionalEscapedPipesAndInlineFormatting() {
        val raw = """
            **列 A** | 列 B | 耗时
            :--- | :---: | ---:
            `a | b` | A \| B | **15m**
            [链接](https://example.com) | 正常
        """.trimIndent()

        val blocks = parseLaPlaceMarkdown(raw)
        assertEquals(1, blocks.size)
        val table = blocks[0] as LaPlaceMarkdownBlock.Table
        assertEquals(3, table.headers.size)
        assertEquals(
            listOf(
                LaPlaceMarkdownAlignment.START,
                LaPlaceMarkdownAlignment.CENTER,
                LaPlaceMarkdownAlignment.END
            ),
            table.alignments
        )
        // Header inline bold parsed
        assertEquals("列 A", table.headerSpans[0].toPlainText())
        assertTrue(table.headerSpans[0].any { it is LaPlaceInlineSpan.Bold })

        // Escaped pipe and code-span pipe preserved inside cells; short row padded to 3 cols
        assertEquals(2, table.rows.size)
        assertEquals("a | b", table.rowSpans[0][0].toPlainText())
        assertTrue(table.rowSpans[0][0].any { it is LaPlaceInlineSpan.Code })
        assertEquals("A | B", table.rowSpans[0][1].toPlainText())
        assertEquals("15m", table.rowSpans[0][2].toPlainText())
        assertTrue(table.rowSpans[0][2].any { it is LaPlaceInlineSpan.Bold })

        assertEquals(3, table.rows[1].size)
        assertTrue(table.rowSpans[1][0].any { it is LaPlaceInlineSpan.Link })
        assertEquals("", table.rows[1][2])
    }

    @Test
    fun paragraphSoftWrap_mergesCjkWithoutStraySpacesAndHonorsHardBreaks() {
        val raw = "第一行中文内容\n第二行紧接中文\n第三行强制换行  \n新的一行"
        val blocks = parseLaPlaceMarkdown(raw)
        assertEquals(1, blocks.size)
        val para = blocks[0] as LaPlaceMarkdownBlock.Paragraph
        assertEquals("第一行中文内容第二行紧接中文第三行强制换行\n新的一行", para.text)
    }
}
