package de.hendrikfrahmann.giteaplugin.pullrequest.data

import com.intellij.diff.util.Side
import com.intellij.openapi.diagnostic.logger
import de.hendrikfrahmann.giteaplugin.api.GiteaApi
import de.hendrikfrahmann.giteaplugin.api.GiteaRepositoryPath
import de.hendrikfrahmann.giteaplugin.api.dto.GiteaReviewDTO
import de.hendrikfrahmann.giteaplugin.api.dto.GiteaUserDTO
import de.hendrikfrahmann.giteaplugin.api.request.GiteaCreateReviewRequest
import de.hendrikfrahmann.giteaplugin.api.request.GiteaNewReviewComment
import de.hendrikfrahmann.giteaplugin.api.request.GiteaReviewEvent
import de.hendrikfrahmann.giteaplugin.api.request.createReview
import de.hendrikfrahmann.giteaplugin.api.request.deleteComment
import de.hendrikfrahmann.giteaplugin.api.request.deleteReview
import de.hendrikfrahmann.giteaplugin.api.request.editComment
import de.hendrikfrahmann.giteaplugin.api.request.loadPullRequestReviews
import de.hendrikfrahmann.giteaplugin.api.request.loadReviewComments
import de.hendrikfrahmann.giteaplugin.api.request.replyToReviewComment
import de.hendrikfrahmann.giteaplugin.api.request.setReviewThreadResolved
import de.hendrikfrahmann.giteaplugin.api.request.submitReview
import de.hendrikfrahmann.giteaplugin.util.GiteaBundle
import de.hendrikfrahmann.giteaplugin.util.childScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Date

private val LOG = logger<GiteaPullRequestReviewData>()

/** Reviews and inline threads of one PR, plus the current user's pending review. */
data class GiteaPullRequestReviewState(
  val reviews: List<GiteaReviewDTO>,
  val threads: List<GiteaReviewThread>,
  /** The current user's unsubmitted review on the server (from here or the web UI); its comments are in [threads] with `isPending`. */
  val pendingReview: GiteaReviewDTO?,
  /** Number of the plugin's local draft comments (also in [threads], pending, with negative ids). */
  val draftCount: Int = 0,
) {
  /** Something to submit or discard: a server pending review or local drafts. */
  val hasPendingReview: Boolean get() = pendingReview != null || draftCount > 0
}

/**
 * Loads and changes the review data of PR [number]. Every change reloads the state, so the UI shows what the server has
 * (Gitea assigns ids, joins pending comments, …). Errors of changes are rethrown to the caller (the UI shows them).
 *
 * Review comments ("Start review") are local drafts first, kept in [draftStore] so they survive a restart. With
 * [pendingOnServer] they go to the user's pending review on Gitea right away and the draft is dropped once Gitea has the
 * comment. Otherwise they are sent in one `POST …/reviews` with the submitted review: before 28.4 Gitea adds a "reviewed"
 * timeline entry for every such call, also for `event=PENDING`, and its web UI shows all of the review's comments under
 * each entry.
 */
class GiteaPullRequestReviewData(
  parentCs: CoroutineScope,
  private val api: GiteaApi,
  private val repository: GiteaRepositoryPath,
  private val number: Long,
  /** `null` without a login (anonymous connection). */
  private val currentUserLogin: String?,
  /** Author shown on drafts (avatar); falls back to [currentUserLogin]. */
  currentUser: GiteaUserDTO? = null,
  private val draftStore: GiteaDraftStore = GiteaDraftStore.InMemory(),
  /** The server supports [de.hendrikfrahmann.giteaplugin.api.GiteaFeature.SERVER_PENDING_REVIEW]. */
  private val pendingOnServer: Boolean = false,
  /** Finds the place of a draft from an older PR head in the current diff, `null` if there is none; without it drafts are sent as they are. */
  private val locateDraft: (suspend (GiteaReviewThread) -> GiteaDraftLocation?)? = null,
) {
  private val cs = parentCs.childScope()

  /** Guards the state below. */
  private val mutex = Mutex()

  /** Held during a change including its reload, so a draft isn't edited or sent again while it is on its way. */
  private val changeMutex = Mutex()
  private val draftAuthor = currentUser ?: currentUserLogin?.let { GiteaUserDTO(0, it) }

  /** Last loaded server state, without drafts. */
  private var serverState: Result<GiteaPullRequestReviewState>? = null
  private var drafts: List<GiteaDraftComment> = draftStore.load()
  private var nextDraftId = minOf(0L, drafts.minOfOrNull { it.id } ?: 0L) - 1

  /** Drafts that were sent, by draft id – with an error or without an answer Gitea may have them nevertheless. */
  private val sentDrafts = HashMap<Long, SentDraft>()

  private val _state = MutableStateFlow<Result<GiteaPullRequestReviewState>?>(null)
  val state: StateFlow<Result<GiteaPullRequestReviewState>?> = _state.asStateFlow()

  init {
    reload()
  }

  fun reload() {
    cs.launch { load() }
  }

  /**
   * New inline comment on [path] at 1-based [line] of [side] in the diff of [commitSha]. [pending] adds it to the user's
   * review (sent with [submitReview]), otherwise it's posted right away as a single comment. A pending comment that can't
   * be sent now stays a local draft without an error: the field would keep the text, and it would be added twice.
   */
  suspend fun addComment(path: String, side: Side, line: Int, commitSha: String, body: String, pending: Boolean) {
    if (!pending) {
      val comment = newComment(path, side, line, body)
      change { api.createReview(repository, number, GiteaCreateReviewRequest(GiteaReviewEvent.COMMENT, "", commitSha, listOf(comment))) }
      return
    }
    val draft = mutex.withLock {
      GiteaDraftComment(nextDraftId--, path, side, line, commitSha, body, Date()).also {
        setDrafts(drafts + it)
        publish()
      }
    }
    if (!pendingOnServer) {
      return
    }
    try {
      change {
        // discarded or submitted meanwhile
        if (mutex.withLock { drafts.any { it.id == draft.id } }) {
          sendPending(commitSha, listOf(draft))
        }
      }
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.info("Could not add a pending comment to #$number on the server, it stays a local draft", e)
    }
  }

  suspend fun reply(thread: GiteaReviewThread, body: String) = change { api.replyToReviewComment(repository, number, thread.id, body) }

  suspend fun editComment(commentId: Long, body: String) =
    changeComment(commentId,
                  onDraft = { it.copy(body = body, updatedAt = Date()) },
                  onServer = { api.editComment(repository, it, body) })

  suspend fun deleteComment(commentId: Long) =
    changeComment(commentId,
                  onDraft = { null },
                  onServer = { id ->
                    // a pending review without a text and comments would be left over
                    val emptied = serverState?.getOrNull()?.takeIf { it.isOnlyPendingComment(id) }?.pendingReview
                    when (emptied) {
                      null -> api.deleteComment(repository, id)
                      else -> api.deleteReview(repository, number, emptied.id)
                    }
                  })

  suspend fun setResolved(thread: GiteaReviewThread, resolved: Boolean) = change { api.setReviewThreadResolved(repository, thread.id, resolved) }

  /**
   * Submits the review: the drafts and the server pending review together; without both a review with just a body is
   * created (e.g. a plain approval). Drafts are kept if the request fails, and those without a place in the current diff
   * ([unplaceableDrafts]) always.
   */
  suspend fun submitReview(event: GiteaReviewEvent, body: String, headSha: String?) = change {
    val placed = placeDrafts(headSha)
    val sendable = placed.sendable
    val pending = serverState?.getOrNull()?.pendingReview
    val hasContent = body.isNotBlank() || sendable.isNotEmpty() || pending != null
    // without drafts Gitea decides
    if (event == GiteaReviewEvent.COMMENT && !hasContent && placed.unplaceable.isNotEmpty()) {
      error(GiteaBundle.message("review.submit.comment.text.required"))
    }
    when {
      pendingOnServer -> {
        val sent = sendable.groupBy { it.commitSha }.map { (commitSha, group) -> sendPending(commitSha, group) }
        submitPending(sent.lastOrNull()?.id ?: pending?.id, event, body, headSha)
      }
      // Gitea adds the comments to a server pending review first, so that one is submitted with them
      sendable.isNotEmpty() -> send(sendable, event, body, sendable.last().commitSha)
      else -> submitPending(pending?.id, event, body, headSha)
    }
  }

  /** Drafts whose line isn't in the diff of [headSha] anymore (force push, line removed): [submitReview] doesn't send them. */
  suspend fun unplaceableDrafts(headSha: String?): List<GiteaDraftComment> = placeDrafts(headSha).unplaceable

  suspend fun discardPendingReview() = change {
    mutex.withLock {
      setDrafts(emptyList())
      publish()
    }
    serverState?.getOrNull()?.pendingReview?.let { api.deleteReview(repository, number, it.id) }
  }

  private suspend fun submitPending(reviewId: Long?, event: GiteaReviewEvent, body: String, headSha: String?) {
    when (reviewId) {
      null -> api.createReview(repository, number, GiteaCreateReviewRequest(event, body, headSha))
      else -> api.submitReview(repository, number, reviewId, event, body)
    }
  }

  /** Adds [comments] to the user's pending review on the server; Gitea overwrites its text, so that is sent again. */
  private suspend fun sendPending(commitSha: String, comments: List<GiteaDraftComment>): GiteaReviewDTO =
    send(comments, GiteaReviewEvent.PENDING, serverState?.getOrNull()?.pendingReview?.body.orEmpty(), commitSha)

  /** The drafts are dropped when Gitea answers; after an error [dropArrivedDrafts] finds out which ones it has. */
  private suspend fun send(comments: List<GiteaDraftComment>, event: GiteaReviewEvent, body: String, commitSha: String): GiteaReviewDTO {
    val ids = comments.mapTo(HashSet()) { it.id }
    mutex.withLock {
      val known = serverState?.getOrNull()?.ownComments().orEmpty().mapTo(HashSet()) { (_, comment) -> comment.id }
      val current = drafts.associateBy { it.id }
      comments.forEach { sentDrafts[it.id] = SentDraft(it, current[it.id], known) }
    }
    val newComments = comments.map { newComment(it.path, it.side, it.line, it.body) }
    val review = api.createReview(repository, number, GiteaCreateReviewRequest(event, body, commitSha, newComments))
    mutex.withLock { setDrafts(drafts.filter { it.id !in ids }) }
    return review
  }

  /** Lines count in the version they were written on: drafts of an older head move to their line in the current diff. */
  private suspend fun placeDrafts(headSha: String?): PlacedDrafts {
    val all = mutex.withLock { drafts }
    val locate = locateDraft
    if (locate == null || headSha == null) {
      return PlacedDrafts(all, emptyList())
    }
    val placed = all.associateWith { draft ->
      when (draft.commitSha) {
        headSha -> draft
        else -> locate(draft.toThread(DRAFT_REVIEW_ID))?.let { draft.copy(path = it.path, side = it.side, line = it.line, commitSha = headSha) }
      }
    }
    return PlacedDrafts(placed.values.filterNotNull(), placed.filterValues { it == null }.keys.toList())
  }

  private suspend fun load() = mutex.withLock {
    serverState = try {
      Result.success(loadState().also(::dropArrivedDrafts))
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.info("Could not load the reviews of #$number", e)
      if (serverState?.isSuccess == true) {
        serverState
      }
      else {
        Result.failure(e)
      }
    }
    publish()
  }

  /** Drops drafts that Gitea has although sending them seemed to fail; drafts edited since then stay. Call with [mutex] held. */
  private fun dropArrivedDrafts(state: GiteaPullRequestReviewState) {
    val waiting = drafts.filter { draft -> sentDrafts[draft.id]?.let { it.original == draft } == true }
    if (waiting.isEmpty()) {
      return
    }
    val taken = HashSet<Long>()
    val arrived = waiting.filter { draft ->
      val commentId = state.findSent(sentDrafts.getValue(draft.id), taken)
      commentId != null && taken.add(commentId)
    }.mapTo(HashSet()) { it.id }
    if (arrived.isNotEmpty()) {
      setDrafts(drafts.filter { it.id !in arrived })
    }
  }

  /** Server state plus the drafts as pending threads; call with [mutex] held. */
  private fun publish() {
    val server = serverState ?: return
    _state.value = server.map { state ->
      if (drafts.isEmpty()) {
        state
      }
      else {
        val reviewId = state.pendingReview?.id ?: DRAFT_REVIEW_ID
        val threads = (state.threads + drafts.map { it.toThread(reviewId) }).sortedWith(compareBy({ it.path }, { it.line }, { it.root.createdAt }))
        state.copy(threads = threads, draftCount = drafts.size)
      }
    }
  }

  private fun GiteaDraftComment.toThread(reviewId: Long) =
    GiteaReviewThread(path = path, side = side, line = line, commitSha = commitSha, reviewId = reviewId,
                      comments = listOf(GiteaReviewComment(id, draftAuthor, body, createdAt, updatedAt, reviewId, true)),
                      resolver = null, reviewCommitSha = commitSha)

  /** Call with [mutex] held. */
  private fun setDrafts(newDrafts: List<GiteaDraftComment>) {
    if (newDrafts != drafts) {
      drafts = newDrafts
      draftStore.save(newDrafts)
    }
  }

  /** Changes a draft locally ([onDraft] returns `null` to delete it), any other comment on the server – also a draft that got there while the caller still showed it as one. */
  private suspend fun changeComment(commentId: Long, onDraft: (GiteaDraftComment) -> GiteaDraftComment?, onServer: suspend (Long) -> Unit) {
    if (!isDraft(commentId)) {
      change { onServer(commentId) }
      return
    }
    val changedLocally = changeMutex.withLock {
      mutex.withLock {
        drafts.any { it.id == commentId }.also { isLocal ->
          if (isLocal) {
            setDrafts(drafts.mapNotNull { draft ->
              when (draft.id) {
                commentId -> onDraft(draft)
                else -> draft
              }
            })
            publish()
          }
        }
      }
    }
    if (!changedLocally) {
      change {
        val serverId = mutex.withLock { sentDrafts[commentId]?.let { serverState?.getOrNull()?.findSent(it) } }
        onServer(serverId ?: error(GiteaBundle.message("review.comment.gone")))
      }
    }
  }

  private suspend fun loadState(): GiteaPullRequestReviewState = coroutineScope {
    val reviews = api.loadPullRequestReviews(repository, number)
    val withComments = reviews.filter { it.state != "REQUEST_REVIEW" && (it.commentsCount > 0 || it.state == "PENDING") }
    val comments = withComments.map { review -> async { review.id to api.loadReviewComments(repository, number, review.id) } }.awaitAll().toMap()
    val pending = currentUserLogin?.let { login -> reviews.firstOrNull { it.state == "PENDING" && it.user?.login.equals(login, ignoreCase = true) } }
    GiteaPullRequestReviewState(reviews, GiteaReviewThread.build(reviews, comments), pending)
  }

  private fun GiteaPullRequestReviewState.ownComments(): List<Pair<GiteaReviewThread, GiteaReviewComment>> =
    threads.flatMap { thread -> thread.comments.filter { it.author?.login.equals(currentUserLogin, ignoreCase = true) }.map { thread to it } }

  /** The id of the comment that [sent] became: one that wasn't there before it was sent, except those in [taken]. */
  private fun GiteaPullRequestReviewState.findSent(sent: SentDraft, taken: Set<Long> = emptySet()): Long? =
    ownComments().firstOrNull { (thread, comment) ->
      comment.id !in sent.knownCommentIds && comment.id !in taken && thread.path == sent.sent.path && thread.side == sent.sent.side &&
      thread.line == sent.sent.line && normalized(comment.body) == normalized(sent.sent.body)
    }?.second?.id

  private fun GiteaPullRequestReviewState.isOnlyPendingComment(commentId: Long): Boolean {
    val pending = pendingReview ?: return false
    // commentsCount also has file-level comments, which are no threads
    return pending.body.isNullOrBlank() && pending.commentsCount <= 1 &&
           threads.filter { it.reviewId == pending.id }.flatMap { it.comments }.singleOrNull()?.id == commentId
  }

  private fun normalized(body: String): String = body.replace("\r\n", "\n").trim()

  private fun isDraft(commentId: Long) = commentId < 0

  private fun newComment(path: String, side: Side, line: Int, body: String) = when (side) {
    Side.LEFT -> GiteaNewReviewComment(path, body, oldPosition = line)
    Side.RIGHT -> GiteaNewReviewComment(path, body, newPosition = line)
  }

  /**
   * Runs in this data's scope, not the caller's: a comment field whose inlay or editor is rebuilt while the request runs
   * (diff recreated, PR refreshed) would otherwise cancel the reload after the server already made the change – the
   * comment then never showed up and was submitted again.
   */
  private suspend fun change(block: suspend () -> Unit) {
    cs.async {
      changeMutex.withLock {
        try {
          block()
        }
        finally {
          withContext(NonCancellable) { load() }
        }
      }
    }.await()
  }

  private class PlacedDrafts(val sendable: List<GiteaDraftComment>, val unplaceable: List<GiteaDraftComment>)

  /** [sent] is what Gitea got ([original] moved to the current diff); [knownCommentIds] are the user's comments before that. */
  private class SentDraft(val sent: GiteaDraftComment, val original: GiteaDraftComment?, val knownCommentIds: Set<Long>)

  private companion object {
    /** Review id of draft threads while the server has no pending review of the user. */
    const val DRAFT_REVIEW_ID = -1L
  }
}
