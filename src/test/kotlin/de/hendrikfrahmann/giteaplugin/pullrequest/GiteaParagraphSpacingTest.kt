package de.hendrikfrahmann.giteaplugin.pullrequest

import com.intellij.collaboration.ui.SimpleHtmlPane
import com.intellij.collaboration.ui.setHtmlBody
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaCommentStyles
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaMarkdown
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaParagraphSpacing
import javax.swing.JEditorPane

/** Paragraphs separated by an empty line have visible space between them, unlike lines of one paragraph. */
class GiteaParagraphSpacingTest : BasePlatformTestCase() {
  fun `test paragraphs from the server and the local renderer are marked`() {
    val next = """<p class="gitea-next" dir="auto">"""
    assertEquals("$FIRST\n${SECOND.replace(PARAGRAPH, next)}\n${THIRD.replace(PARAGRAPH, next)}",
                 GiteaParagraphSpacing.mark("$FIRST\n$SECOND\n$THIRD"))
    assertEquals("""<p>A</p><p class="gitea-next">B</p>""", GiteaParagraphSpacing.mark(GiteaMarkdown.renderLocally("A\n\nB")))
  }

  fun `test an existing class is kept`() {
    assertEquals("""<p>A</p><p dir="auto" class="gitea-next x">B</p>""",
                 GiteaParagraphSpacing.mark("""<p>A</p><p dir="auto" class="x">B</p>"""))
  }

  fun `test only paragraphs directly after a paragraph are marked`() {
    for (html in listOf("<p>A</p>", "<p>A<br/>B</p>", "<p>A</p><ul><li>B</li></ul><p>C</p>", "<h2>A</h2><p>B</p>",
                        "<p>A</p><pre>B</pre><p>C</p>", "<pre><p>A</p><p>B</p></pre>")) {
      assertEquals(html, GiteaParagraphSpacing.mark(html))
    }
  }

  fun `test paragraphs have space between them`() {
    val lineHeight = pane("<p>A</p>", styled = true).preferredSize.height
    val paragraphs = distance("$FIRST\n$SECOND")
    assertTrue("$paragraphs, line height $lineHeight", paragraphs >= lineHeight + MIN_GAP)
    assertEquals("same in a quote", paragraphs, distance("<blockquote><p>A</p><p>B</p></blockquote>"))
  }

  fun `test without the style sheet the paragraphs stick together`() {
    // guards the test above: if the platform adds the space itself, this fails and the workaround can go
    assertEquals(pane("<p>A</p>", styled = false).preferredSize.height, distance("<p>A</p><p>B</p>", styled = false))
  }

  fun `test a single paragraph and line breaks keep their height`() {
    for (html in listOf("<p>A</p>", "<p>A<br/>B</p>", "<ul><li>A</li><li>B</li></ul>", "<blockquote><p>A</p></blockquote>")) {
      assertEquals(html, pane(html, styled = false).preferredSize.height, pane(html, styled = true).preferredSize.height)
    }
  }

  /** From the top of the line with "A" to the one with "B". */
  private fun distance(html: String, styled: Boolean = true): Int {
    val pane = pane(html, styled)
    val text = pane.document.getText(0, pane.document.length)
    fun top(letter: Char) = pane.modelToView2D(text.indexOf(letter)).y.toInt()
    return top('B') - top('A')
  }

  private fun pane(html: String, styled: Boolean): JEditorPane {
    val pane = when {
      styled -> SimpleHtmlPane(additionalStyleSheet = GiteaCommentStyles.styleSheet(), addBrowserListener = false)
      else -> SimpleHtmlPane(addBrowserListener = false)
    }
    pane.setHtmlBody(GiteaParagraphSpacing.mark(html))
    pane.setSize(WIDTH, Int.MAX_VALUE / 2)
    pane.setSize(WIDTH, pane.preferredSize.height)
    return pane
  }

  private companion object {
    const val PARAGRAPH = """<p dir="auto">"""
    /** Gitea separates the blocks with line breaks. */
    const val FIRST = "${PARAGRAPH}A</p>"
    const val SECOND = "${PARAGRAPH}B</p>"
    const val THIRD = "${PARAGRAPH}C</p>"
    const val WIDTH = 400
    const val MIN_GAP = 8
  }
}
