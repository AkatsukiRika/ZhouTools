package ui.widget.markdown

import androidx.compose.ui.text.font.FontWeight
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.PhraseLocation
import dev.snipme.highlights.model.SyntaxLanguage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.MarkdownParser

class MarkdownHelperTest {

    private val parser = MarkdownParser(GFMFlavourDescriptor())

    private fun findFirstNode(root: ASTNode, targetType: IElementType): ASTNode? {
        if (root.type == targetType) return root
        for (child in root.children) {
            findFirstNode(child, targetType)?.let { return it }
        }
        return null
    }

    private fun collectNodes(root: ASTNode, targetType: IElementType, out: MutableList<ASTNode> = mutableListOf()): List<ASTNode> {
        if (root.type == targetType) {
            out.add(root)
        }
        for (child in root.children) {
            collectNodes(child, targetType, out)
        }
        return out
    }

    @Test
    fun normalizeHandlesBlankAndTrimLeadingOrTrailingEmptyLinesWhilePreservingCodeIndent() {
        assertEquals("", MarkdownNormalizer.normalize("", isStreaming = false))
        assertEquals("", MarkdownNormalizer.normalize("   \n\t\n  ", isStreaming = true))
        assertEquals(
            "# Title\n\nParagraph",
            MarkdownNormalizer.normalize("\n\n# Title\n\nParagraph\n\n", isStreaming = false)
        )
        assertEquals(
            "    indentedCode()",
            MarkdownNormalizer.normalize("\n\n    indentedCode()\n", isStreaming = true)
        )
    }

    @Test
    fun normalizeConvertsCrLfAndLeavesClosedFenceUntouched() {
        val raw = "Hello\r\n```kotlin\r\nval x = 1\r\n```"
        val normalized = MarkdownNormalizer.normalize(raw, isStreaming = true)
        assertEquals("Hello\n```kotlin\nval x = 1\n```", normalized)
    }

    @Test
    fun normalizeAutoClosesUnclosedBacktickAndTildeFencesDuringStreamingOnly() {
        val partialFenceHeader = "Here is code:\n```kotlin"
        assertEquals(
            "Here is code:\n```kotlin\n```",
            MarkdownNormalizer.normalize(partialFenceHeader, isStreaming = true)
        )
        // Non-streaming mode leaves completed text untouched except trailing newline cleanup
        assertEquals(
            partialFenceHeader,
            MarkdownNormalizer.normalize("$partialFenceHeader\n", isStreaming = false)
        )

        val partialFenceBody = "```python\ndef greet():\n    return 42"
        assertEquals(
            "```python\ndef greet():\n    return 42\n```",
            MarkdownNormalizer.normalize(partialFenceBody, isStreaming = true)
        )

        val partialFourBacktick = "````markdown\n```kotlin\nval x = 1"
        assertEquals(
            "````markdown\n```kotlin\nval x = 1\n````",
            MarkdownNormalizer.normalize(partialFourBacktick, isStreaming = true)
        )

        val partialTildeFence = "~~~sh\necho hi\n"
        assertEquals(
            "~~~sh\necho hi\n~~~",
            MarkdownNormalizer.normalize(partialTildeFence, isStreaming = true)
        )
    }

    @Test
    fun normalizeDoesNotTreatInlineTripleBackticksAsUnclosedFence() {
        val inlineTriple = "```inline code```"
        assertEquals(
            inlineTriple,
            MarkdownNormalizer.normalize(inlineTriple, isStreaming = true)
        )
    }

    @Test
    fun normalizeAutoClosesBlockQuoteAndNestedBlockQuoteCodeFenceDuringStreaming() {
        val quotedFence = "> Example:\n> ```kotlin\n> val x = 1"
        assertEquals(
            "> Example:\n> ```kotlin\n> val x = 1\n> ```",
            MarkdownNormalizer.normalize(quotedFence, isStreaming = true)
        )

        val nestedQuotedFence = "> > ```py\n> > x = 1"
        assertEquals(
            "> > ```py\n> > x = 1\n> > ```",
            MarkdownNormalizer.normalize(nestedQuotedFence, isStreaming = true)
        )
    }

    @Test
    fun extractFencedCodeHandlesClosedUnclosedBlankLinesIndentedAndNestedListFences() {
        // 1. Standard fenced block with language and inner blank line
        val md1 = "```kotlin\nfun main() {\n    val x = 1\n\n    println(x)\n}\n```"
        val node1 = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(md1), MarkdownElementTypes.CODE_FENCE))
        val extracted1 = MarkdownCodeHelper.extractFencedCode(md1, node1)
        assertEquals("kotlin", extracted1.language)
        assertEquals("fun main() {\n    val x = 1\n\n    println(x)\n}", extracted1.code)

        // 2. Fenced block without language and intentional first-line indentation
        val md2 = "```\n    indentedFirstLine()\nsecondLine()\n```"
        val node2 = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(md2), MarkdownElementTypes.CODE_FENCE))
        val extracted2 = MarkdownCodeHelper.extractFencedCode(md2, node2)
        assertNull(extracted2.language)
        assertEquals("    indentedFirstLine()\nsecondLine()", extracted2.code)

        // 3. Unclosed fenced block (e.g. failed mid-stream without normalizer)
        val md3 = "```py title=\"demo.py\"\nx = 1\ny = 2"
        val node3 = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(md3), MarkdownElementTypes.CODE_FENCE))
        val extracted3 = MarkdownCodeHelper.extractFencedCode(md3, node3)
        assertEquals("py", extracted3.language)
        assertEquals("x = 1\ny = 2", extracted3.code)

        // 4. Single-line fence header with no newline yet
        val mdSingleHeader = "```rust"
        val nodeSingle = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(mdSingleHeader), MarkdownElementTypes.CODE_FENCE))
        val extractedSingle = MarkdownCodeHelper.extractFencedCode(mdSingleHeader, nodeSingle)
        assertEquals("rust", extractedSingle.language)
        assertEquals("", extractedSingle.code)

        // 5. Empty fenced block
        val md4 = "```ts\n```"
        val node4 = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(md4), MarkdownElementTypes.CODE_FENCE))
        val extracted4 = MarkdownCodeHelper.extractFencedCode(md4, node4)
        assertEquals("ts", extracted4.language)
        assertEquals("", extracted4.code)

        // 6. Fenced block inside a list item (2-space fence indent stripped, inner 4-space indent preserved)
        val md5 = "- Step:\n  ```kotlin\n  val a = 1\n      val b = 2\n  ```"
        val node5 = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(md5), MarkdownElementTypes.CODE_FENCE))
        val extracted5 = MarkdownCodeHelper.extractFencedCode(md5, node5)
        assertEquals("kotlin", extracted5.language)
        assertEquals("val a = 1\n    val b = 2", extracted5.code)
    }

    @Test
    fun extractIndentedCodeStripsFourColumnMarkerPrefixAndPreservesExtraIndentation() {
        val md = "Paragraph\n\n    val a = 1\n        val b = 2\n"
        val node = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(md), MarkdownElementTypes.CODE_BLOCK))
        val extracted = MarkdownCodeHelper.extractIndentedCode(md, node)
        assertNull(extracted.language)
        assertEquals("val a = 1\n    val b = 2", extracted.code)

        val extraIndentedMd = "Paragraph\n\n      twoExtraSpaces()\n"
        val extraNode = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(extraIndentedMd), MarkdownElementTypes.CODE_BLOCK))
        assertEquals("  twoExtraSpaces()", MarkdownCodeHelper.extractIndentedCode(extraIndentedMd, extraNode).code)

        val tabIndentedMd = "Paragraph\n\n\tval x = 1\n\t\tval y = 2\n"
        val tabNode = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(tabIndentedMd), MarkdownElementTypes.CODE_BLOCK))
        assertEquals("val x = 1\n\tval y = 2", MarkdownCodeHelper.extractIndentedCode(tabIndentedMd, tabNode).code)
    }

    @Test
    fun applySyntaxHighlightsClampsBoundsSafely() {
        val code = "val x = 1"
        val annotated = MarkdownCodeHelper.applySyntaxHighlights(
            code = code,
            highlights = listOf(
                BoldHighlight(PhraseLocation(0, 3)),
                ColorHighlight(PhraseLocation(-5, 100), rgb = 0xFF5500),
                BoldHighlight(PhraseLocation(8, 4)) // inverted range ignored safely
            )
        )
        assertEquals(code, annotated.text)
        assertEquals(2, annotated.spanStyles.size)
        assertEquals(FontWeight.Bold, annotated.spanStyles[0].item.fontWeight)
        assertEquals(0, annotated.spanStyles[0].start)
        assertEquals(3, annotated.spanStyles[0].end)
        assertEquals(0, annotated.spanStyles[1].start)
        assertEquals(code.length, annotated.spanStyles[1].end)
    }

    @Test
    fun resolveSyntaxLanguageMapsCommonAliases() {
        assertEquals(SyntaxLanguage.KOTLIN, MarkdownCodeHelper.resolveSyntaxLanguage("kt"))
        assertEquals(SyntaxLanguage.KOTLIN, MarkdownCodeHelper.resolveSyntaxLanguage("Kotlin title=\"A.kt\""))
        assertEquals(SyntaxLanguage.PYTHON, MarkdownCodeHelper.resolveSyntaxLanguage("py"))
        assertEquals(SyntaxLanguage.TYPESCRIPT, MarkdownCodeHelper.resolveSyntaxLanguage("tsx"))
        assertEquals(SyntaxLanguage.JAVASCRIPT, MarkdownCodeHelper.resolveSyntaxLanguage("jsx"))
        assertEquals(SyntaxLanguage.SHELL, MarkdownCodeHelper.resolveSyntaxLanguage("bash"))
        assertEquals(SyntaxLanguage.SHELL, MarkdownCodeHelper.resolveSyntaxLanguage("zsh"))
        assertEquals(SyntaxLanguage.CPP, MarkdownCodeHelper.resolveSyntaxLanguage("c++"))
        assertEquals(SyntaxLanguage.CSHARP, MarkdownCodeHelper.resolveSyntaxLanguage("c#"))
        assertEquals(SyntaxLanguage.RUST, MarkdownCodeHelper.resolveSyntaxLanguage("rs"))
        assertEquals(SyntaxLanguage.GO, MarkdownCodeHelper.resolveSyntaxLanguage("golang"))
        assertNull(MarkdownCodeHelper.resolveSyntaxLanguage(null))
        assertNull(MarkdownCodeHelper.resolveSyntaxLanguage("   "))
        assertEquals("code", MarkdownCodeHelper.displayLanguageLabel(null))
        assertEquals("kotlin", MarkdownCodeHelper.displayLanguageLabel("Kotlin"))
    }

    @Test
    fun sanitizeExternalUriAllowsSafeWebLinksAndBlocksUnsafeOrRelativeTargets() {
        assertEquals("https://kotlinlang.org/docs", MarkdownLinkHelper.sanitizeExternalUri("  https://kotlinlang.org/docs "))
        assertEquals("http://example.com", MarkdownLinkHelper.sanitizeExternalUri("http://example.com"))
        assertEquals("mailto:dev@example.com", MarkdownLinkHelper.sanitizeExternalUri("mailto:dev@example.com"))
        assertEquals("tel:+8613800138000", MarkdownLinkHelper.sanitizeExternalUri("tel:+8613800138000"))
        assertEquals("https://www.jetbrains.com", MarkdownLinkHelper.sanitizeExternalUri("www.jetbrains.com"))

        assertNull(MarkdownLinkHelper.sanitizeExternalUri(""))
        assertNull(MarkdownLinkHelper.sanitizeExternalUri("   "))
        assertNull(MarkdownLinkHelper.sanitizeExternalUri("#section-1"))
        assertNull(MarkdownLinkHelper.sanitizeExternalUri("javascript:alert(1)"))
        assertNull(MarkdownLinkHelper.sanitizeExternalUri("JAVASCRIPT:void(0)"))
        assertNull(MarkdownLinkHelper.sanitizeExternalUri("data:text/html,<script>alert(1)</script>"))
        assertNull(MarkdownLinkHelper.sanitizeExternalUri("file:///etc/passwd"))
        assertNull(MarkdownLinkHelper.sanitizeExternalUri("composeApp/src/commonMain/App.kt"))
    }

    @Test
    fun extractImageReferenceExtractsAltLabelAndSanitizesUrl() {
        val mdWithAlt = "![架构示意图](https://example.com/arch.png)"
        val imageNode1 = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(mdWithAlt), MarkdownElementTypes.IMAGE))
        val ref1 = MarkdownLinkHelper.extractImageReference(mdWithAlt, imageNode1)
        assertEquals("[Image: 架构示意图]", ref1.label)
        assertEquals("https://example.com/arch.png", ref1.sanitizedDestination)

        val mdLocalEmptyAlt = "![](local/diagram.svg)"
        val imageNode2 = checkNotNull(findFirstNode(parser.buildMarkdownTreeFromString(mdLocalEmptyAlt), MarkdownElementTypes.IMAGE))
        val ref2 = MarkdownLinkHelper.extractImageReference(mdLocalEmptyAlt, imageNode2)
        assertEquals("[Image]", ref2.label)
        assertNull(ref2.sanitizedDestination)
    }

    @Test
    fun gfmParserHandlesRichAgentMarkdownAndStreamingChunksEndToEnd() {
        val fullAgentReply = """
            # 方案概览

            我们可以使用 **Compose Multiplatform** 搭配 *GFM* 与 ~~旧纯文本~~ `MarkdownRenderer`：

            - [x] 支持标题与段落
            - [X] 支持大写复选框
            - [ ] 待拓展功能

            > 提示：访问 [Kotlin 官网](https://kotlinlang.org) 查看文档。

            | 模块 | 职责 |
            | --- | --- |
            | `MarkdownNormalizer` | 流式围栏补全 |
            | `MarkdownRenderer` | UI 渲染 |

            ---

            ```kotlin
            fun render(text: String) = println(text)
            ```
        """.trimIndent()

        // Simulate token-by-token / chunk-by-chunk streaming through normalizer + GFM parser
        var pos = 5
        while (pos < fullAgentReply.length) {
            val partial = fullAgentReply.substring(0, pos)
            val normalizedPartial = MarkdownNormalizer.normalize(partial, isStreaming = true)
            val partialTree = parser.buildMarkdownTreeFromString(normalizedPartial)
            assertTrue(partialTree.children.isNotEmpty())
            pos += 17
        }

        val finalNormalized = MarkdownNormalizer.normalize(fullAgentReply, isStreaming = false)
        val tree = parser.buildMarkdownTreeFromString(finalNormalized)
        assertNotNull(findFirstNode(tree, MarkdownElementTypes.ATX_1))
        assertNotNull(findFirstNode(tree, MarkdownElementTypes.STRONG))
        assertNotNull(findFirstNode(tree, MarkdownElementTypes.EMPH))
        assertNotNull(findFirstNode(tree, GFMElementTypes.STRIKETHROUGH))
        assertNotNull(findFirstNode(tree, MarkdownElementTypes.CODE_SPAN))
        assertNotNull(findFirstNode(tree, MarkdownElementTypes.INLINE_LINK))
        assertNotNull(findFirstNode(tree, MarkdownElementTypes.BLOCK_QUOTE))
        assertNotNull(findFirstNode(tree, GFMElementTypes.TABLE))
        assertNotNull(findFirstNode(tree, MarkdownElementTypes.CODE_FENCE))
        assertEquals(3, collectNodes(tree, GFMTokenTypes.CHECK_BOX).size)
    }

    @Test
    fun normalizePreservesListFenceIndentationAndIgnoresFourSpaceInnerFenceContent() {
        // 1. Indented code fence inside an ordered list stays inside the list during streaming
        val streamingListFence = "1. 定义节点：\n   ```rust\n   struct Node<T> {\n       elem: T,"
        val normalizedListFence = MarkdownNormalizer.normalize(streamingListFence, isStreaming = true)
        assertEquals("$streamingListFence\n   ```", normalizedListFence)

        val listTree = parser.buildMarkdownTreeFromString(normalizedListFence)
        val orderedList = checkNotNull(findFirstNode(listTree, MarkdownElementTypes.ORDERED_LIST))
        val nestedFence = checkNotNull(findFirstNode(orderedList, MarkdownElementTypes.CODE_FENCE))
        val extractedNested = MarkdownCodeHelper.extractFencedCode(normalizedListFence, nestedFence)
        assertEquals("rust", extractedNested.language)
        assertEquals("struct Node<T> {\n    elem: T,", extractedNested.code)

        // 2. 4-space indented triple backticks inside a top-level code block are code content, not a closing fence
        val fenceWithInnerBackticks = "```rust\nfn demo() {\n    ```\n    let x = 1;"
        val normalizedInner = MarkdownNormalizer.normalize(fenceWithInnerBackticks, isStreaming = true)
        assertEquals("$fenceWithInnerBackticks\n```", normalizedInner)

        val innerTree = parser.buildMarkdownTreeFromString(normalizedInner)
        val fences = collectNodes(innerTree, MarkdownElementTypes.CODE_FENCE)
        assertEquals(1, fences.size)
        assertEquals("fn demo() {\n    ```\n    let x = 1;", MarkdownCodeHelper.extractFencedCode(normalizedInner, fences.single()).code)
    }

    @Test
    fun streamingRustLinkedListReplyKeepsProseOutsideCodeBlocksAcrossAllChunks() {
        val rustLinkedListReply = """
            下面是一个用 Rust 实现的**单向链表**，包含常用操作：头插、尾插、头删、查看、反转、迭代器等。

            ```rust
            /// 链表节点
            struct Node<T> {
                elem: T,
                next: Option<Box<Node<T>>>,
            }

            pub struct LinkedList<T> {
                head: Option<Box<Node<T>>>,
                len: usize,
            }

            impl<T> LinkedList<T> {
                pub fn new() -> Self {
                    LinkedList { head: None, len: 0 }
                }

                pub fn pop_front(&mut self) -> Option<T> {
                    self.head.take().map(|node| {
                        self.head = node.next;
                        self.len -= 1;
                        node.elem
                    })
                }
            }
            ```

            运行结果：

            ```
            长度: 3
            链表: 1 2 3
            是否为空: true
            ```

            要点说明：

            1. `Option<Box<Node<T>>>`：Rust 中表示链表指针的惯用方式，`None` 代表链表结尾。
            2. `take()`：取出 `Option` 中的值并留下 `None`，在不违反所有权规则的情况下移动节点。
            3. 如需 O(1) 尾插，可维护尾指针（需要 `unsafe` 或使用 `Rc<RefCell<>>`）。
        """.trimIndent()

        var step = 1
        while (step <= rustLinkedListReply.length) {
            val partial = rustLinkedListReply.substring(0, step)
            val isStreaming = step < rustLinkedListReply.length
            val normalized = MarkdownNormalizer.normalize(partial, isStreaming = isStreaming)
            val tree = parser.buildMarkdownTreeFromString(normalized)
            val fences = collectNodes(tree, MarkdownElementTypes.CODE_FENCE)
            assertTrue(fences.size <= 2, "Expected at most 2 code blocks at step=$step, got ${fences.size}")
            fences.forEach { fenceNode ->
                val code = MarkdownCodeHelper.extractFencedCode(normalized, fenceNode).code
                assertTrue("下面是一个用 Rust" !in code, "Intro prose leaked into code block at step=$step")
                assertTrue("要点说明" !in code, "Trailing notes leaked into code block at step=$step")
                assertTrue("```rust" !in code, "Fence header leaked into code block at step=$step")
            }
            step += 7
        }
    }

    @Test
    fun extendHighlightedCodePreservesPrefixSpansDuringStreamingAndResetsOnMismatch() {
        val baseCode = "pub fn new()"
        val highlightedBase = MarkdownCodeHelper.applySyntaxHighlights(
            code = baseCode,
            highlights = listOf(
                BoldHighlight(PhraseLocation(0, 3)),
                ColorHighlight(PhraseLocation(4, 6), rgb = 0xCC7832)
            )
        )

        val extended = MarkdownCodeHelper.extendHighlightedCode(
            previous = highlightedBase,
            newCode = "pub fn new() -> Self {\n    Self\n}"
        )
        assertEquals("pub fn new() -> Self {\n    Self\n}", extended.text)
        assertEquals(2, extended.spanStyles.size)
        assertEquals(0, extended.spanStyles[0].start)
        assertEquals(3, extended.spanStyles[0].end)
        assertEquals(4, extended.spanStyles[1].start)
        assertEquals(6, extended.spanStyles[1].end)

        // Unrelated replacement resets spans cleanly
        val replaced = MarkdownCodeHelper.extendHighlightedCode(
            previous = highlightedBase,
            newCode = "长度: 3"
        )
        assertEquals("长度: 3", replaced.text)
        assertTrue(replaced.spanStyles.isEmpty())
    }

    @Test
    fun inlineCodeHelperExtractsCommonMarkCodeSpansAndProtectsBoundarySpaces() {
        val md = "核心思路和`std::collections::LinkedList`一样，还有 `` `quoted` ``、``  padded  ``、`a\nb` 以及 ```triple```。"
        val tree = parser.buildMarkdownTreeFromString(md)
        val codeSpans = collectNodes(tree, MarkdownElementTypes.CODE_SPAN)
        assertEquals(5, codeSpans.size)

        assertEquals(
            "std::collections::LinkedList",
            MarkdownInlineCodeHelper.extractInlineCodeText(md, codeSpans[0])
        )
        assertEquals(
            "`quoted`",
            MarkdownInlineCodeHelper.extractInlineCodeText(md, codeSpans[1])
        )
        assertEquals(
            "${MarkdownInlineCodeHelper.NO_BREAK_SPACE}padded${MarkdownInlineCodeHelper.NO_BREAK_SPACE}",
            MarkdownInlineCodeHelper.extractInlineCodeText(md, codeSpans[2])
        )
        assertEquals(
            "a b",
            MarkdownInlineCodeHelper.extractInlineCodeText(md, codeSpans[3])
        )
        assertEquals(
            "triple",
            MarkdownInlineCodeHelper.extractInlineCodeText(md, codeSpans[4])
        )
    }

    @Test
    fun inlineCodeHelperBreakOpportunitiesRespectCjkBracketsAndPunctuation() {
        val md = "核心思路和`LinkedList`一样（`next`、`prev`）用 `Box`："
        val tree = parser.buildMarkdownTreeFromString(md)
        val codeSpans = collectNodes(tree, MarkdownElementTypes.CODE_SPAN)
        assertEquals(4, codeSpans.size)

        // 和`LinkedList`一样 -> allow break before and after
        assertTrue(MarkdownInlineCodeHelper.shouldInsertLeadingBreakOpportunity(md, codeSpans[0].startOffset))
        assertTrue(MarkdownInlineCodeHelper.shouldInsertTrailingBreakOpportunity(md, codeSpans[0].endOffset))

        // （`next`、 -> keep opening bracket attached before, keep punctuation attached after
        assertTrue(!MarkdownInlineCodeHelper.shouldInsertLeadingBreakOpportunity(md, codeSpans[1].startOffset))
        assertTrue(!MarkdownInlineCodeHelper.shouldInsertTrailingBreakOpportunity(md, codeSpans[1].endOffset))

        // 、`prev`） -> allow break after enumeration comma, keep closing bracket attached after
        assertTrue(MarkdownInlineCodeHelper.shouldInsertLeadingBreakOpportunity(md, codeSpans[2].startOffset))
        assertTrue(!MarkdownInlineCodeHelper.shouldInsertTrailingBreakOpportunity(md, codeSpans[2].endOffset))

        // 用 `Box`： -> preceding ASCII space needs no ZWSP, trailing colon stays attached
        assertTrue(!MarkdownInlineCodeHelper.shouldInsertLeadingBreakOpportunity(md, codeSpans[3].startOffset))
        assertTrue(!MarkdownInlineCodeHelper.shouldInsertTrailingBreakOpportunity(md, codeSpans[3].endOffset))
    }

    @Test
    fun computeLineSpanSegmentsFixesLineEndWrapAndSkipsBlankFragments() {
        val nbsp = MarkdownInlineCodeHelper.NO_BREAK_SPACE

        // Case 1: Inline code ends right at the end of line 0 (`endOffset == lineStart(1)`).
        // Compose's getLineForOffset(endOffset) returns line 1; our helper must NOT emit an empty box on line 1.
        // Line 0: [0, 12) = "abc " + "\u00A0std::deque\u00A0" -> length 4 + 12 = 16
        // Line 1: [16, 24) = ": rest!!"
        val text1 = "abc ${nbsp}std::deque${nbsp}: rest!!"
        val spanStart1 = 4
        val spanEnd1 = 16 // exclusive, equals line 1 start!
        val segments1 = MarkdownInlineCodeHelper.computeLineSpanSegments(
            text = text1,
            spanStart = spanStart1,
            spanEnd = spanEnd1,
            lineForOffset = { offset -> if (offset < 16) 0 else 1 },
            lineStartForLine = { line -> if (line == 0) 0 else 16 },
            lineVisibleEndForLine = { line -> if (line == 0) 16 else text1.length }
        )
        assertEquals(1, segments1.size)
        assertEquals(MarkdownInlineCodeHelper.LineSegment(lineIndex = 0, startOffset = 4, endOffset = 16), segments1[0])

        // Case 2: Blank-only leading/trailing fragment on an adjacent line is skipped completely.
        // Line 0: [0, 6) = "核心思路和 " (offset 5 is trailing space inside span)
        // Line 1: [6, 17) = "LinkedList " (offsets 6..16)
        // Line 2: [17, 22) = " 一样啦!" (offset 17 is leading space inside span)
        val text2 = "核心思路和 LinkedList  一样啦!"
        val segments2 = MarkdownInlineCodeHelper.computeLineSpanSegments(
            text = text2,
            spanStart = 5,
            spanEnd = 18,
            lineForOffset = { offset ->
                when {
                    offset < 6 -> 0
                    offset < 17 -> 1
                    else -> 2
                }
            },
            lineStartForLine = { line ->
                when (line) {
                    0 -> 0
                    1 -> 6
                    else -> 17
                }
            },
            lineVisibleEndForLine = { line ->
                when (line) {
                    0 -> 6
                    1 -> 16
                    else -> text2.length
                }
            }
        )
        assertEquals(1, segments2.size)
        assertEquals(MarkdownInlineCodeHelper.LineSegment(lineIndex = 1, startOffset = 6, endOffset = 16), segments2[0])

        // Case 3: Genuine multi-line inline code span preserves both visible lines.
        // Line 0: [0, 10) = "\u00A0cargo run"
        // Line 1: [10, 20) = " --release\u00A0"
        val text3 = "${nbsp}cargo run --release${nbsp}"
        val segments3 = MarkdownInlineCodeHelper.computeLineSpanSegments(
            text = text3,
            spanStart = 0,
            spanEnd = text3.length,
            lineForOffset = { offset -> if (offset < 10) 0 else 1 },
            lineStartForLine = { line -> if (line == 0) 0 else 10 },
            lineVisibleEndForLine = { line -> if (line == 0) 10 else text3.length }
        )
        assertEquals(2, segments3.size)
        assertEquals(MarkdownInlineCodeHelper.LineSegment(lineIndex = 0, startOffset = 0, endOffset = 10), segments3[0])
        assertEquals(MarkdownInlineCodeHelper.LineSegment(lineIndex = 1, startOffset = 10, endOffset = text3.length), segments3[1])
    }
}
