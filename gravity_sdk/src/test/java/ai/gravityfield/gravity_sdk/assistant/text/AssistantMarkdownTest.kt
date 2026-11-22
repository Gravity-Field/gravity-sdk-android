package ai.gravityfield.gravity_sdk.assistant.text

import ai.gravityfield.gravity_sdk.assistant.text.AssistantMessageFormat.Markdown
import ai.gravityfield.gravity_sdk.assistant.text.AssistantMessageFormat.PlainText
import ai.gravityfield.gravity_sdk.assistant.text.AssistantTextBlock.BulletList
import ai.gravityfield.gravity_sdk.assistant.text.AssistantTextBlock.OrderedList
import ai.gravityfield.gravity_sdk.assistant.text.AssistantTextBlock.Paragraph
import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantMarkdownTest {

    private fun plain(text: String) = AssistantTextSpan(text)
    private fun bold(text: String) = AssistantTextSpan(text, bold = true)
    private fun italic(text: String) = AssistantTextSpan(text, italic = true)
    private fun link(url: String) = AssistantTextSpan(url, url = url)

    private fun markdown(text: String) = AssistantMarkdown.parse(text, Markdown)

    @Test fun sampleAnswerIsParsedAndCopiedWithoutMarkup() {
        val text = "**Рюкзак** и _чехол_.\\*\n\n- Лёгкий\n- С отделением\n\n" +
            "3. Проверьте размер\n4. Выберите цвет\n\nhttps://shop.example/help"

        val blocks = markdown(text)

        assertEquals(
            listOf(
                Paragraph(listOf(bold("Рюкзак"), plain(" и "), italic("чехол"), plain(".*"))),
                BulletList(listOf(listOf(plain("Лёгкий")), listOf(plain("С отделением")))),
                OrderedList(3, '.', listOf(listOf(plain("Проверьте размер")), listOf(plain("Выберите цвет")))),
                Paragraph(listOf(link("https://shop.example/help"))),
            ),
            blocks,
        )
        assertEquals(
            "Рюкзак и чехол.*\n\n• Лёгкий\n• С отделением\n\n3. Проверьте размер\n4. Выберите цвет\n\n" +
                "https://shop.example/help",
            AssistantMarkdown.plainText(blocks),
        )
    }

    @Test fun blankLineSeparatesParagraphsAndSingleLineBreakIsKept() {
        assertEquals(
            listOf(Paragraph(listOf(plain("Первая\nвторая"))), Paragraph(listOf(plain("Третья")))),
            markdown("Первая\nвторая\n\nТретья"),
        )
    }

    @Test fun windowsLineBreaksAreNormalized() {
        assertEquals(
            listOf(Paragraph(listOf(plain("Первая\nвторая"))), Paragraph(listOf(plain("Третья")))),
            markdown("Первая\r\nвторая\r\n\r\nТретья"),
        )
    }

    @Test fun bothBoldAndItalicMarkersAreSupported() {
        assertEquals(
            listOf(Paragraph(listOf(bold("a"), plain(" "), bold("b"), plain(" "), italic("c"), plain(" "), italic("d")))),
            markdown("**a** __b__ *c* _d_"),
        )
    }

    @Test fun nestedEmphasisCombinesStyles() {
        assertEquals(
            listOf(Paragraph(listOf(bold("жирный "), AssistantTextSpan("и курсив", bold = true, italic = true)))),
            markdown("**жирный *и курсив***"),
        )
        assertEquals(
            listOf(Paragraph(listOf(AssistantTextSpan("оба", bold = true, italic = true)))),
            markdown("***оба***"),
        )
    }

    @Test fun arithmeticAsterisksStayLiteral() {
        assertEquals(listOf(Paragraph(listOf(plain("5 * 3 = 15")))), markdown("5 * 3 = 15"))
    }

    @Test fun underscoresInsideWordsAndArticleNumbersStayLiteral() {
        val text = "Артикул BAG_20_L и snake_case_name"
        assertEquals(listOf(Paragraph(listOf(plain(text)))), markdown(text))
    }

    @Test fun unclosedMarkersStayLiteral() {
        assertEquals(listOf(Paragraph(listOf(plain("**не закрыто и * звезда")))), markdown("**не закрыто и * звезда"))
    }

    @Test fun backslashEscapesAsciiPunctuationOnly() {
        assertEquals(
            listOf(Paragraph(listOf(plain("*не курсив* и _тоже_ C:\\Users")))),
            markdown("\\*не курсив\\* и \\_тоже\\_ C:\\Users"),
        )
    }

    @Test fun bulletMarkersAreRecognized() {
        assertEquals(
            listOf(BulletList(listOf(listOf(plain("один")), listOf(plain("два")), listOf(plain("три"))))),
            markdown("- один\n* два\n+ три"),
        )
    }

    @Test fun orderedListKeepsStartNumberAndDelimiter() {
        val blocks = markdown("3) три\n4) четыре")

        assertEquals(listOf(OrderedList(3, ')', listOf(listOf(plain("три")), listOf(plain("четыре"))))), blocks)
        assertEquals("3) три\n4) четыре", AssistantMarkdown.plainText(blocks))
    }

    @Test fun onlyListStartingAtOneInterruptsParagraph() {
        assertEquals(listOf(Paragraph(listOf(plain("Итоги\n2024. Был хорошим")))), markdown("Итоги\n2024. Был хорошим"))
        assertEquals(
            listOf(Paragraph(listOf(plain("Шаги:"))), OrderedList(1, '.', listOf(listOf(plain("Открыть"))))),
            markdown("Шаги:\n1. Открыть"),
        )
    }

    @Test fun textAfterListStartsNewParagraph() {
        assertEquals(
            listOf(BulletList(listOf(listOf(plain("пункт")))), Paragraph(listOf(plain("Итог")))),
            markdown("- пункт\nИтог"),
        )
    }

    @Test fun headingsTablesAndHtmlStayText() {
        val text = "# Заголовок\n| a | b |\n<b>жирный</b> <script>alert(1)</script>"
        assertEquals(listOf(Paragraph(listOf(plain(text)))), markdown(text))
    }

    @Test fun markdownLinkSyntaxStaysTextAndOnlyUrlIsClickable() {
        assertEquals(
            listOf(Paragraph(listOf(plain("[Доставка]("), link("https://shop.example/delivery"), plain(")")))),
            markdown("[Доставка](https://shop.example/delivery)"),
        )
    }

    @Test fun urlTrailingPunctuationIsNotPartOfLink() {
        assertEquals(
            listOf(Paragraph(listOf(plain("См. "), link("https://shop.example/a"), plain(".")))),
            markdown("См. https://shop.example/a."),
        )
    }

    @Test fun balancedBracketsAndUnderscoresStayInsideUrl() {
        val url = "https://ru.wikipedia.org/wiki/Foo_(bar)?q=a_b_c"
        assertEquals(listOf(Paragraph(listOf(link(url)))), markdown(url))
    }

    @Test fun onlyAbsoluteHttpUrlsAreClickable() {
        val text = "javascript:alert(1) ftp://shop.example https:// xhttps://shop.example"
        assertEquals(listOf(Paragraph(listOf(plain(text)))), markdown(text))
    }

    @Test fun plainTextKeepsMarkupAndLinksUrls() {
        val text = "**не жирный**\n\n- не список https://shop.example/a."
        assertEquals(
            listOf(Paragraph(listOf(plain("**не жирный**\n\n- не список "), link("https://shop.example/a"), plain(".")))),
            AssistantMarkdown.parse(text, PlainText),
        )
    }

    @Test fun onlyMarkdownValueSelectsMarkdown() {
        assertEquals(Markdown, AssistantMessageFormat.from("markdown"))
        assertEquals(PlainText, AssistantMessageFormat.from("plain_text"))
        assertEquals(PlainText, AssistantMessageFormat.from(null))
        assertEquals(PlainText, AssistantMessageFormat.from("html"))
    }
}
