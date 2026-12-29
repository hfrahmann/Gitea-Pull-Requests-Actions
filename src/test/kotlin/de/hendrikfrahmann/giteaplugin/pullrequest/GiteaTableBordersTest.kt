package de.hendrikfrahmann.giteaplugin.pullrequest

import de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment.GiteaTableBorders
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GiteaTableBordersTest {
  @Test
  fun `cells at the top and left are marked`() {
    val table = """
      <table>
      <thead>
      <tr>
      <th>A</th>
      <th style="text-align:center">B</th>
      </tr>
      </thead>
      <tbody>
      <tr>
      <td>C</td>
      <td>D</td>
      </tr>
      </tbody>
      </table>
    """.trimIndent()
    val expected = table
      .replace("<th>A", """<th class="gitea-corner">A""")
      .replace("""<th style="text-align:center">B""", """<th class="gitea-top" style="text-align:center">B""")
      .replace("<td>C", """<td class="gitea-left">C""")
    assertEquals(expected, GiteaTableBorders.mark(table))
    assertEquals(expected + expected, GiteaTableBorders.mark(table + table))
  }

  @Test
  fun `other html stays as it is`() {
    val html = "<p>A</p><pre>&lt;table&gt;</pre>"
    assertEquals(html, GiteaTableBorders.mark(html))
  }
}
