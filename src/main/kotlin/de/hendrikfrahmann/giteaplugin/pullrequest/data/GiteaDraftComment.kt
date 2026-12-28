package de.hendrikfrahmann.giteaplugin.pullrequest.data

import com.intellij.diff.util.Side
import java.util.Date

/**
 * A review comment kept in the IDE until Gitea has it. [id] is negative to tell it from server comments; [line] is
 * 1-based and counts in the diff of [commitSha], the PR head it was written on.
 */
data class GiteaDraftComment(
  val id: Long,
  val path: String,
  val side: Side,
  val line: Int,
  val commitSha: String,
  val body: String,
  val createdAt: Date,
  val updatedAt: Date? = null,
)

/** Where a draft belongs in the current diff; [line] is 1-based. */
data class GiteaDraftLocation(val path: String, val side: Side, val line: Int)

/** Keeps the drafts of one PR and account, see [GiteaPendingReviewState]. */
interface GiteaDraftStore {
  fun load(): List<GiteaDraftComment>

  fun save(drafts: List<GiteaDraftComment>)

  /** Only for the lifetime of the review data. */
  class InMemory : GiteaDraftStore {
    @Volatile
    private var drafts: List<GiteaDraftComment> = emptyList()

    override fun load(): List<GiteaDraftComment> = drafts

    override fun save(drafts: List<GiteaDraftComment>) {
      this.drafts = drafts
    }
  }
}
