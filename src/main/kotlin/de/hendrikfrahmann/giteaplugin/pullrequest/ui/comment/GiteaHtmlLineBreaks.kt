package de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment

/**
 * Line breaks in rendered comments. The platform's `SimpleHtmlPane` replaces every inline view with its own (for
 * tooltips), also the one of `<br>`, which then no longer breaks the line. So every line after a `<br>` becomes a
 * paragraph of its own; without [GiteaParagraphSpacing]'s class it has no space above. Links and formatting around the
 * break go on in the next line. Expects well-formed HTML like Gitea's.
 */
internal object GiteaHtmlLineBreaks {
  fun split(html: String): String = when {
    BR.containsMatchIn(html) -> Splitter(html).split()
    else -> html
  }

  /** [added]: a paragraph from here, its end tag isn't in the source. */
  private class OpenTag(val name: String, val html: String, val added: Boolean = false)

  private class Splitter(private val html: String) {
    private val out = StringBuilder()
    private val open = ArrayDeque<OpenTag>()
    /** Nothing visible yet in the current line. */
    private var lineIsEmpty = true

    fun split(): String {
      var position = 0
      for (tag in TAG.findAll(html)) {
        text(html.substring(position, tag.range.first))
        position = tag.range.last + 1
        val name = tag.groupValues[2].lowercase()
        when {
          name == "br" -> lineBreak(tag.value, position)
          tag.groupValues[1].isNotEmpty() -> endTag(name, tag.value)
          else -> startTag(name, tag.value)
        }
      }
      text(html.substring(position))
      closeAdded()
      return out.toString()
    }

    private fun text(text: String) {
      lineIsEmpty = lineIsEmpty && text.isBlank()
      out.append(text)
    }

    private fun startTag(name: String, tag: String) {
      if (name in BLOCKS) {
        closeAdded()
        lineIsEmpty = true
      }
      out.append(tag)
      when {
        name in VOID -> lineIsEmpty = false
        !tag.endsWith("/>") -> open.addLast(OpenTag(name, tag))
      }
    }

    private fun endTag(name: String, tag: String) {
      if (name in BLOCKS) {
        closeAdded()
        lineIsEmpty = true
      }
      val index = open.indexOfLast { it.name == name }
      if (index >= 0) {
        open.removeAt(index)
      }
      out.append(tag)
    }

    private fun lineBreak(tag: String, end: Int) {
      val blockIndex = open.indexOfLast { it.name in BLOCKS }
      val block = open.getOrNull(blockIndex)
      when {
        open.any { it.name == "pre" } -> out.append(tag)
        // a paragraph would end the heading
        block != null && block.name in SINGLE_LINE -> out.append(' ')
        // like in a browser, a break at the end of a block has no effect
        !AT_BLOCK_END.matchesAt(html, end) -> newLine(block, open.drop(blockIndex + 1))
      }
    }

    private fun newLine(block: OpenTag?, inline: List<OpenTag>) {
      if (lineIsEmpty) {
        out.append(EMPTY_LINE)
      }
      inline.asReversed().forEach { out.append("</${it.name}>") }
      if (block?.name == "p") {
        out.append("</p>").append(GiteaParagraphSpacing.unmark(block.html))
      }
      else {
        out.append(PARAGRAPH)
        open.add(open.size - inline.size, OpenTag("p", PARAGRAPH, added = true))
      }
      inline.forEach { out.append(it.html) }
      lineIsEmpty = true
    }

    /** Ends the paragraph added for the last line, before the next block or the end of the one around it. */
    private fun closeAdded() {
      val index = open.indexOfLast { it.name in BLOCKS }
      if (index >= 0 && open[index].added) {
        open.removeAt(index)
        out.append("</p>")
      }
    }
  }

  private const val PARAGRAPH = "<p>"

  /** Zero-width space: Swing drops paragraphs with only white space, also a `&nbsp;`. */
  private const val EMPTY_LINE = "&#8203;"
  private val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
  private val TAG = Regex("""<(/?)([a-zA-Z][a-zA-Z0-9-]*)(?:"[^"]*"|'[^']*'|[^'">])*>""")
  private val SINGLE_LINE = setOf("h1", "h2", "h3", "h4", "h5", "h6", "summary")
  private val VOID = setOf("img", "input", "hr", "wbr")
  private val BLOCKS = SINGLE_LINE + setOf("p", "div", "ul", "ol", "li", "dl", "dt", "dd", "blockquote", "pre", "hr", "table", "thead", "tbody",
                                           "tfoot", "tr", "td", "th", "caption", "details", "section", "center")

  /** Only white space and ends of inline tags up to the end of the block. */
  private val AT_BLOCK_END = Regex("""(?:\s|</(?!${BLOCKS.joinToString("|") { "$it\\b" }})[^>]*>)*(?:$|</)""", RegexOption.IGNORE_CASE)
}
