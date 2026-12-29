package de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment

import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI

/**
 * Borders of the tables in a comment. Swing neither collapses the borders of neighbouring cells nor draws the one of the
 * table without a gap, so every cell only has a line to its right and below; [mark] puts classes on the cells of the first
 * row and column, which also draw the outer one.
 */
internal object GiteaTableBorders {
  private const val TOP = "gitea-top"
  private const val LEFT = "gitea-left"
  private const val CORNER = "gitea-corner"
  private const val PADDING_VERTICAL = 4
  private const val PADDING_HORIZONTAL = 10
  private const val MARGIN = 4

  private val FIRST_ROW = Regex("""(<table[^>]*>\s*(?:<t(?:head|body)[^>]*>\s*)?)(<tr[^>]*>.*?</tr>)""", RegexOption.DOT_MATCHES_ALL)
  private val FIRST_CELL = Regex("""(<tr[^>]*>\s*<t[hd])(?=[\s>])(?! class=)""")
  private val OTHER_CELL = Regex("""(<t[hd])(?=[\s>])(?! class=)""")

  fun mark(html: String): String {
    val top = FIRST_ROW.replace(html) { table ->
      val row = FIRST_CELL.replace(table.groupValues[2], "$1 class=\"$CORNER\"")
      table.groupValues[1] + OTHER_CELL.replace(row, "$1 class=\"$TOP\"")
    }
    return FIRST_CELL.replace(top, "$1 class=\"$LEFT\"")
  }

  /** For the pane that shows [mark]ed HTML, see [GiteaCommentStyles]. */
  fun css(): String {
    val line = "${JBUI.scale(1)}px"
    val color = "#" + ColorUtil.toHex(JBColor.namedColor("Component.borderColor", JBColor(0xC9CCD6, 0x4E5157)))
    return """
      table { border-spacing: 0; border-width: 0; margin: ${JBUI.scale(MARGIN)}px 0 ${JBUI.scale(MARGIN)}px 0; }
      th, td { border-style: solid; border-color: $color; border-width: 0 $line $line 0; padding: ${JBUI.scale(PADDING_VERTICAL)}px ${JBUI.scale(PADDING_HORIZONTAL)}px; }
      th.$TOP, td.$TOP { border-width: $line $line $line 0; }
      th.$LEFT, td.$LEFT { border-width: 0 $line $line $line; }
      th.$CORNER, td.$CORNER { border-width: $line $line $line $line; }
    """.trimIndent()
  }
}
