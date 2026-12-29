package de.hendrikfrahmann.giteaplugin.pullrequest

import com.intellij.collaboration.ui.SimpleHtmlPane
import com.intellij.collaboration.ui.setHtmlBody
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaCommentComponents
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaCommentStyles
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaHtmlLineBreaks
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaMarkdown
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaParagraphSpacing
import javax.swing.JEditorPane

/** `<br>` starts a new line in the comment panes, wherever it is. */
class GiteaHtmlLineBreaksTest : BasePlatformTestCase() {
  fun `test lines of a paragraph`() {
    assertSplit("""<p dir="auto">A</p><p dir="auto">${"\n"}B</p>""", """<p dir="auto">A<br/>${"\n"}B</p>""")
    assertSplit("<p>A</p><p>B</p><p>C</p>", "<p>A<br>B<BR />C</p>")
  }

  fun `test only the first line keeps the space above the paragraph`() {
    assertEquals("""<p>A</p><p class="gitea-next" dir="auto">B</p><p dir="auto">C</p>""",
                 GiteaHtmlLineBreaks.split(GiteaParagraphSpacing.mark("""<p>A</p><p dir="auto">B<br/>C</p>""")))
    assertEquals("""<p>A</p><p class="gitea-next x">B</p><p class="x">C</p>""",
                 GiteaHtmlLineBreaks.split(GiteaParagraphSpacing.mark("""<p>A</p><p class="x">B<br/>C</p>""")))
  }

  fun `test links and formatting go on in the next line`() {
    assertSplit("""<p><b>A <a href="x">B</a></b></p><p><b><a href="x">C</a></b> D</p>""", """<p><b>A <a href="x">B<br/>C</a></b> D</p>""")
  }

  fun `test outside of paragraphs`() {
    assertSplit("A<p>B</p><p>C</p>", "A<br/>B<br/>C")
    assertSplit("<ul><li>A<p>B</p></li><li>C</li></ul>", "<ul><li>A<br/>B</li><li>C</li></ul>")
    assertSplit("<ul><li>A<p>B</p><ul><li>C</li></ul></li></ul>", "<ul><li>A<br/>B<ul><li>C</li></ul></li></ul>")
    assertSplit("<table><tr><td><i>A</i><p><i>B</i></p></td><td>C</td></tr></table>", "<table><tr><td><i>A<br/>B</i></td><td>C</td></tr></table>")
  }

  fun `test empty lines and breaks at the end`() {
    assertSplit("<p>A</p><p>&#8203;</p><p>B</p>", "<p>A<br/><br/>B</p>")
    assertSplit("<p>A</p>", "<p>A<br/></p>")
    assertSplit("<p><b>A</b> </p><p>B</p>", "<p><b>A<br/></b> </p><p>B</p>")
    assertSplit("""<p><img src="a"/></p><p>B</p>""", """<p><img src="a"/><br/>B</p>""")
  }

  fun `test unchanged`() {
    for (html in listOf("", "A > B", "<p>A</p>", "<pre>A<br/>B</pre>", """<p title="<br/>">A</p>""")) {
      assertSplit(html, html)
    }
    assertSplit("<h2>A B</h2>", "<h2>A<br/>B</h2>")
  }

  fun `test the pane shows every line`() {
    for (html in listOf("<p>A<br/>B</p>", "A<br/>B", "<ul><li>A<br/>B</li></ul>", "<p><b>A<br/>B</b></p>", "<blockquote><p>A<br/>B</p></blockquote>",
                        "<table><tr><td>A<br/>B</td></tr></table>", GiteaMarkdown.renderLocally("A\nB"))) {
      assertTrue(html, distance(GiteaHtmlLineBreaks.split(html)) > 0)
    }
    assertTrue(distance(GiteaCommentComponents.plainHtml("A\nB")) > 0)
    val oneLine = pane("<p>A</p>").preferredSize.height
    assertEquals("no extra space", oneLine, distance(GiteaHtmlLineBreaks.split("<p>A<br/>B</p>")))
    assertEquals("empty line", 2 * oneLine, distance(GiteaHtmlLineBreaks.split("<p>A<br/><br/>B</p>")))
  }

  fun `test the pane alone ignores line breaks`() {
    // guards the test above: if the platform shows them again, this fails and the workaround can go
    assertEquals(0, distance("<p>A<br/>B</p>"))
  }

  private fun assertSplit(expected: String, html: String) = assertEquals(expected, GiteaHtmlLineBreaks.split(html))

  /** From the top of the line with "A" to the one with "B". */
  private fun distance(html: String): Int {
    val pane = pane(html)
    val text = pane.document.getText(0, pane.document.length)
    fun top(letter: Char) = pane.modelToView2D(text.indexOf(letter)).y.toInt()
    return top('B') - top('A')
  }

  private fun pane(html: String): JEditorPane =
    SimpleHtmlPane(additionalStyleSheet = GiteaCommentStyles.styleSheet(), addBrowserListener = false).apply {
      setHtmlBody(html)
      setSize(WIDTH, Int.MAX_VALUE / 2)
      setSize(WIDTH, preferredSize.height)
    }

  private companion object {
    const val WIDTH = 400
  }
}
