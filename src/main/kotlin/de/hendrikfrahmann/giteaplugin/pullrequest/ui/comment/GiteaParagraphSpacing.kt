package de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment

import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.VisibleForTesting

/**
 * Space between the paragraphs of a comment. The platform's `SimpleHtmlPane` sets the padding of every `<p>` to 0, so text
 * separated by an empty line looked like a single line break. Swing's CSS has no `p + p` selector, so [mark] puts a class
 * on every paragraph that directly follows another one. A single paragraph, list items and table cells keep their height.
 */
internal object GiteaParagraphSpacing {
  private const val FOLLOWING_CLASS = "gitea-next"
  private const val GAP = 8

  /** A `<pre>` block (left alone), or the opening tag of a paragraph after `</p>`. */
  private val PRE_OR_FOLLOWING = Regex("""<pre(?=[\s>]).*?</pre>|(</p>\s*)<p(\s[^>]*)?>""", RegexOption.DOT_MATCHES_ALL)
  private val CLASS = Regex("""(\sclass\s*=\s*["'])""")

  @VisibleForTesting
  fun mark(html: String): String = PRE_OR_FOLLOWING.replace(html) { match ->
    val previousEnd = match.groups[1]?.value ?: return@replace match.value
    val attributes = match.groups[2]?.value.orEmpty()
    val marked = when {
      CLASS.containsMatchIn(attributes) -> CLASS.replaceFirst(attributes, "$1$FOLLOWING_CLASS ")
      else -> " class=\"$FOLLOWING_CLASS\"$attributes"
    }
    "$previousEnd<p$marked>"
  }

  /** The start tag of a [mark]ed paragraph without the space above. */
  fun unmark(startTag: String): String = startTag.replace(" class=\"$FOLLOWING_CLASS\"", "").replace("$FOLLOWING_CLASS ", "")

  /** For the pane that shows [mark]ed HTML, see [GiteaCommentStyles]. */
  fun css(): String = "p.$FOLLOWING_CLASS { margin-top: ${JBUI.scale(GAP)}px; }\n"
}
