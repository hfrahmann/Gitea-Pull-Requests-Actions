package de.hendrikfrahmann.giteaplugin.pullrequest.ui.comment

import com.intellij.util.ui.StyleSheetUtil
import javax.swing.text.html.StyleSheet

/** Style sheet of the panes that show HTML of [GiteaMarkdown], on top of the platform's. */
internal object GiteaCommentStyles {
  fun styleSheet(): StyleSheet = StyleSheetUtil.loadStyleSheet(GiteaParagraphSpacing.css() + GiteaTableBorders.css())
}
