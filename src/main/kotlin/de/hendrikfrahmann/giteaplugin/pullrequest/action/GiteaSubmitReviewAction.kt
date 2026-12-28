package de.hendrikfrahmann.giteaplugin.pullrequest.action

import com.intellij.CommonBundle
import com.intellij.diff.tools.util.DiffDataKeys
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.ComponentValidator
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.ui.popup.IconButton
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.ui.ColorUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.InplaceButton
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import de.hendrikfrahmann.giteaplugin.api.request.GiteaReviewEvent
import de.hendrikfrahmann.giteaplugin.notification.GiteaNotificationIds
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaDraftComment
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaPullRequestReviewState
import de.hendrikfrahmann.giteaplugin.pullrequest.review.GiteaCurrentBranchPullRequestService
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.diff.GiteaPullRequestDiffViewModel
import de.hendrikfrahmann.giteaplugin.util.GiteaBundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.ActionListener
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent

/**
 * `de.hendrikfrahmann.giteaplugin.PullRequest.Review.Submit` in the review diff toolbar: submits the pending review (or a review with just a body)
 * as Approve / Request changes / Comment, or discards the pending review. Gitea refuses approving or requesting changes
 * on one's own PR.
 */
class GiteaSubmitReviewAction : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val vm = diffVm(e)
    e.presentation.isEnabledAndVisible = vm != null && !vm.connection.isAnonymous
    val pending = pendingCommentCount(vm?.reviewData?.state?.value?.getOrNull())
    e.presentation.text = when {
      pending > 0 -> GiteaBundle.message("action.de.hendrikfrahmann.giteaplugin.PullRequest.Review.Submit.pending.text", pending)
      else -> GiteaBundle.message("action.de.hendrikfrahmann.giteaplugin.PullRequest.Review.Submit.text")
    }
  }

  override fun actionPerformed(e: AnActionEvent) {
    val vm = diffVm(e) ?: return
    val component = e.inputEvent?.component as? JComponent
    val popup = SubmitReviewPopup(vm).create()
    when {
      e.isFromActionToolbar && e.inputEvent is MouseEvent && component != null -> popup.show(RelativePoint.getSouthWestOf(component))
      else -> popup.showInFocusCenter()
    }
  }

  /** The review diff's PR, else (branch popup) the PR of the current branch. */
  private fun diffVm(e: AnActionEvent): GiteaPullRequestDiffViewModel? =
    e.getData(DiffDataKeys.DIFF_CONTEXT)?.getUserData(GiteaPullRequestDiffViewModel.KEY)
    ?: e.project?.serviceIfCreated<GiteaCurrentBranchPullRequestService>()?.current?.value?.let { it.projectVm.diffViewModel(it.number) }
}

private fun pendingCommentCount(state: GiteaPullRequestReviewState?): Int =
  state?.threads?.filter { it.isPending }?.sumOf { it.comments.size } ?: 0

private val LOG = logger<GiteaSubmitReviewAction>()

/**
 * Title with the number of pending comments, discard and close buttons, the review text and the three verdicts; above
 * those the pending comments that won't be sent because their line isn't in the diff anymore.
 */
private class SubmitReviewPopup(vm: GiteaPullRequestDiffViewModel) {
  private val reviewData = vm.reviewData
  private val state = reviewData.state.value?.getOrNull()
  private val pullRequest = vm.dataProvider.snapshot.value?.getOrNull()?.pullRequest
  private val isOwnPullRequest = pullRequest?.user?.login.equals(vm.connection.currentUser?.login, ignoreCase = true)

  // own scope: the popup closes before the request finishes
  private val cs = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val textArea = JBTextArea(TEXT_ROWS, TEXT_COLUMNS).apply {
    lineWrap = true
    wrapStyleWord = true
    emptyText.text = GiteaBundle.message("review.submit.placeholder")
    document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        ComponentValidator.getInstance(this@apply).ifPresent { it.updateInfo(null) }
      }
    })
  }
  private lateinit var popup: JBPopup

  /** Filled by [showUnplaceable]; EDT only. */
  private val unplaceablePanel = JPanel(BorderLayout(0, JBUI.scale(BUTTON_GAP))).apply { isOpaque = false }
  private var unplaceableCount = 0

  fun create(): JBPopup {
    val panel = JPanel(BorderLayout(0, JBUI.scale(GAP))).apply {
      border = JBUI.Borders.empty(INSET)
      add(header(), BorderLayout.NORTH)
      add(JBScrollPane(textArea), BorderLayout.CENTER)
      add(JPanel(BorderLayout(0, JBUI.scale(GAP))).apply {
        isOpaque = false
        add(unplaceablePanel, BorderLayout.CENTER)
        add(verdictButtons(), BorderLayout.SOUTH)
      }, BorderLayout.SOUTH)
    }
    popup = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, textArea)
      .setRequestFocus(true)
      .setMovable(true)
      .setResizable(true)
      .setCancelOnClickOutside(true)
      .createPopup()
    if ((state?.draftCount ?: 0) > 0) {
      loadUnplaceable(ModalityState.current())
    }
    return popup
  }

  @Suppress("TooGenericExceptionCaught") // whatever failed, the popup works without the hint
  private fun loadUnplaceable(modality: ModalityState) {
    cs.launch {
      val drafts = try {
        reviewData.unplaceableDrafts(pullRequest?.head?.sha)
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Exception) {
        // submitting needs the changes too and shows the error
        LOG.info("Could not check the pending comments", e)
        return@launch
      }
      withContext(Dispatchers.EDT + modality.asContextElement()) {
        if (drafts.isNotEmpty() && !popup.isDisposed) {
          showUnplaceable(drafts)
        }
      }
    }
  }

  /** Their text can be copied from here; "Discard" removes them. */
  private fun showUnplaceable(drafts: List<GiteaDraftComment>) {
    unplaceableCount = drafts.size
    val text = JBTextArea(drafts.joinToString("\n\n") { "${it.path}:${it.line}\n${it.body}" }).apply {
      isEditable = false
      lineWrap = true
      wrapStyleWord = true
      rows = lineCount.coerceAtMost(TEXT_ROWS)
      columns = TEXT_COLUMNS
    }
    unplaceablePanel.add(JBLabel(GiteaBundle.message("review.submit.unplaceable", drafts.size), AllIcons.General.Warning, JBLabel.LEADING),
                         BorderLayout.NORTH)
    unplaceablePanel.add(JBScrollPane(text), BorderLayout.CENTER)
    popup.pack(true, true)
  }

  private fun header(): JComponent = JPanel(BorderLayout()).apply {
    isOpaque = false
    add(titleLabel(), BorderLayout.CENTER)
    add(headerButtons(), BorderLayout.EAST)
  }

  private fun titleLabel(): JBLabel {
    val title = HtmlBuilder().append(HtmlChunk.text(GiteaBundle.message("review.submit.title")).bold())
    val pending = pendingCommentCount(state)
    if (pending > 0) {
      title.nbsp().append(HtmlChunk.text(GiteaBundle.message("review.submit.pending.short", pending))
                            .wrapWith(HtmlChunk.font(ColorUtil.toHtmlColor(UIUtil.getContextHelpForeground()))))
    }
    return JBLabel(title.wrapWithHtmlBody().toString())
  }

  /** "Discard" (only with a pending review) and "Close". */
  private fun headerButtons(): JComponent = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(GAP), 0)).apply {
    isOpaque = false
    if (state?.hasPendingReview == true) {
      add(InplaceButton(IconButton(GiteaBundle.message("review.submit.discard"), AllIcons.Actions.GC), ActionListener { discard() }))
    }
    val close = IconButton(CommonBundle.getCloseButtonText(), AllIcons.Actions.Close, AllIcons.Actions.CloseHovered)
    add(InplaceButton(close, ActionListener { popup.cancel() }))
  }

  private fun verdictButtons(): JComponent = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(BUTTON_GAP), 0)).apply {
    isOpaque = false
    add(verdictButton(GiteaBundle.message("review.submit.approve"), GiteaReviewEvent.APPROVED,
                      ownPullRequestToolTip = GiteaBundle.message("review.submit.approve.own")))
    add(verdictButton(GiteaBundle.message("review.submit.request.changes"), GiteaReviewEvent.REQUEST_CHANGES,
                      ownPullRequestToolTip = GiteaBundle.message("review.submit.request.changes.own")))
    add(verdictButton(GiteaBundle.message("review.submit.comment"), GiteaReviewEvent.COMMENT, ownPullRequestToolTip = null))
  }

  /** [ownPullRequestToolTip] `!= null`: Gitea refuses this verdict on one's own PR, so the button is disabled there. */
  private fun verdictButton(text: @Nls String, event: GiteaReviewEvent, ownPullRequestToolTip: @Nls String?): JButton = JButton(text).apply {
    if (isOwnPullRequest && ownPullRequestToolTip != null) {
      isEnabled = false
      toolTipText = ownPullRequestToolTip
    }
    addActionListener { submit(event) }
  }

  private fun submit(event: GiteaReviewEvent) {
    val missingText = missingTextMessage(event)
    if (missingText != null) {
      val validator = ComponentValidator.getInstance(textArea).orElseGet { ComponentValidator(popup).installOn(textArea) }
      validator.updateInfo(ValidationInfo(missingText, textArea))
      textArea.requestFocusInWindow()
      return
    }
    popup.closeOk(null)
    cs.launch { notifyOnError { reviewData.submitReview(event, textArea.text, pullRequest?.head?.sha) } }
  }

  /**
   * What Gitea refuses without a text: "request changes" always (the API, even with inline comments; the web UI doesn't),
   * "comment" without inline comments. "Approve" needs neither.
   */
  private fun missingTextMessage(event: GiteaReviewEvent): @Nls String? {
    if (textArea.text.isNotBlank()) {
      return null
    }
    return when (event) {
      GiteaReviewEvent.REQUEST_CHANGES -> GiteaBundle.message("review.submit.request.changes.text.required")
      GiteaReviewEvent.COMMENT -> GiteaBundle.message("review.submit.comment.text.required").takeIf { pendingCommentCount(state) <= unplaceableCount }
      else -> null
    }
  }

  private fun discard() {
    popup.closeOk(null)
    cs.launch { notifyOnError { reviewData.discardPendingReview() } }
  }

  private companion object {
    const val TEXT_ROWS = 5
    const val TEXT_COLUMNS = 50
    const val GAP = 8
    const val BUTTON_GAP = 6
    const val INSET = 10
  }
}

private suspend fun notifyOnError(block: suspend () -> Unit) {
  try {
    block()
  }
  catch (e: CancellationException) {
    throw e
  }
  catch (e: Exception) {
    NotificationGroupManager.getInstance().getNotificationGroup(GiteaNotificationIds.GROUP)
      .createNotification(GiteaBundle.message("review.change.failed"), e.localizedMessage.orEmpty(), NotificationType.ERROR)
      .setDisplayId(GiteaNotificationIds.REVIEW_CHANGE_FAILED)
      .notify(null)
  }
}
