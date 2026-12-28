package de.hendrikfrahmann.giteaplugin.pullrequest.data

import com.intellij.diff.util.Side
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Review comments that Gitea doesn't have yet, per account and PR (`server owner/name#n`, see
 * [GiteaPullRequestViewedState.key]), so they survive closing the project. Plain text in the workspace file.
 * Reviews not changed for [FORGET_AFTER_DAYS] are dropped; those of closed PRs are kept until then, they may still be wanted.
 */
@Service(Service.Level.PROJECT)
@State(name = "de.hendrikfrahmann.giteaplugin.PendingReviewState", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)], reportStatistic = false)
class GiteaPendingReviewState : PersistentStateComponent<GiteaPendingReviewState.PendingReviews> {
  class PendingReviews {
    @get:XCollection(style = XCollection.Style.v2)
    var reviews: MutableList<ReviewBean> = mutableListOf()
  }

  @Tag("review")
  class ReviewBean {
    var account: String = ""
    var pullRequest: String = ""
    /** Epoch millis of the last change. */
    var changed: Long = 0

    @get:XCollection(style = XCollection.Style.v2)
    var comments: MutableList<CommentBean> = mutableListOf()
  }

  /** XML form of [GiteaDraftComment]; [path] and [body] are [escape]d. */
  @Tag("comment")
  class CommentBean {
    var id: Long = 0
    var path: String = ""
    var leftSide: Boolean = false
    var line: Int = 0
    var commit: String = ""
    var body: String = ""
    var created: Long = 0
    var updated: Long = 0

    fun toDraft(): GiteaDraftComment = GiteaDraftComment(
      id = id,
      path = unescape(path),
      side = Side.fromLeft(leftSide),
      line = line,
      commitSha = commit,
      body = unescape(body),
      createdAt = Date(created),
      updatedAt = updated.takeIf { it > 0 }?.let(::Date),
    )

    companion object {
      fun of(draft: GiteaDraftComment): CommentBean = CommentBean().apply {
        id = draft.id
        path = escape(draft.path)
        leftSide = draft.side == Side.LEFT
        line = draft.line
        commit = draft.commitSha
        body = escape(draft.body)
        created = draft.createdAt.time
        updated = draft.updatedAt?.time ?: 0
      }
    }
  }

  private data class Key(val accountId: String, val pullRequestKey: String)
  private data class Entry(val changed: Long, val drafts: List<GiteaDraftComment>)

  private val entries = LinkedHashMap<Key, Entry>()

  override fun getState(): PendingReviews = synchronized(entries) {
    PendingReviews().apply {
      entries.mapTo(reviews) { (key, entry) ->
        ReviewBean().apply {
          account = key.accountId
          pullRequest = key.pullRequestKey
          changed = entry.changed
          entry.drafts.mapTo(comments, CommentBean::of)
        }
      }
    }
  }

  override fun loadState(state: PendingReviews) {
    synchronized(entries) {
      entries.clear()
      state.reviews.associateTo(entries) { Key(it.account, it.pullRequest) to Entry(it.changed, it.comments.map(CommentBean::toDraft)) }
      dropExpired()
    }
  }

  fun store(accountId: String, pullRequestKey: String): GiteaDraftStore = object : GiteaDraftStore {
    private val key = Key(accountId, pullRequestKey)

    override fun load(): List<GiteaDraftComment> = synchronized(entries) { entries[key]?.drafts.orEmpty() }

    override fun save(drafts: List<GiteaDraftComment>) {
      synchronized(entries) {
        when {
          drafts.isEmpty() -> entries.remove(key)
          else -> entries[key] = Entry(System.currentTimeMillis(), drafts.toList())
        }
        dropExpired()
      }
    }
  }

  /** The account was removed: nobody can send its comments anymore. */
  fun forgetAccount(accountId: String) {
    synchronized(entries) { entries.keys.removeIf { it.accountId == accountId } }
  }

  private fun dropExpired() {
    val oldest = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(FORGET_AFTER_DAYS)
    entries.values.removeIf { it.changed < oldest }
  }

  companion object {
    private const val FORGET_AFTER_DAYS = 180L
    private const val HEX = 16
    private const val CHAR_CODE_LENGTH = 4
    private val ESCAPED = Regex("""\\(?:\\|u([0-9a-f]{4}))""")

    /** The platform's XML drops emoji (surrogate pairs) and control characters, so these are written as `\uXXXX`. */
    private fun escape(text: String): String = buildString(text.length) {
      for (c in text) {
        when {
          c == '\\' -> append("\\\\")
          c.isSurrogate() || (c.isISOControl() && c != '\n' && c != '\t') -> append("\\u").append(c.code.toString(HEX).padStart(CHAR_CODE_LENGTH, '0'))
          else -> append(c)
        }
      }
    }

    private fun unescape(text: String): String = ESCAPED.replace(text) { match ->
      match.groupValues[1].takeIf { it.isNotEmpty() }?.toInt(HEX)?.toChar()?.toString() ?: "\\"
    }

    fun getInstance(project: Project): GiteaPendingReviewState = project.service()
  }
}
