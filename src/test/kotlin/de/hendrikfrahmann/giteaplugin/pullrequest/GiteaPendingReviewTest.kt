package de.hendrikfrahmann.giteaplugin.pullrequest

import com.intellij.diff.util.Side
import com.intellij.openapi.util.JDOMUtil
import com.intellij.util.xmlb.XmlSerializer
import de.hendrikfrahmann.giteaplugin.api.GiteaApi
import de.hendrikfrahmann.giteaplugin.api.GiteaApiImpl
import de.hendrikfrahmann.giteaplugin.api.GiteaCredentials
import de.hendrikfrahmann.giteaplugin.api.GiteaFeature
import de.hendrikfrahmann.giteaplugin.api.GiteaJson
import de.hendrikfrahmann.giteaplugin.api.GiteaRepositoryPath
import de.hendrikfrahmann.giteaplugin.api.GiteaServerMetadata
import de.hendrikfrahmann.giteaplugin.api.GiteaServerMetadataCache
import de.hendrikfrahmann.giteaplugin.api.GiteaServerPath
import de.hendrikfrahmann.giteaplugin.api.GiteaVersion
import de.hendrikfrahmann.giteaplugin.api.request.GiteaReviewEvent
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaDraftComment
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaDraftLocation
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaDraftStore
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaPendingReviewState
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaPullRequestReviewData
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaPullRequestReviewState
import de.hendrikfrahmann.giteaplugin.pullrequest.data.GiteaReviewThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.http.HttpClient
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Pending review comments survive a restart: kept in the workspace file, from Gitea 28.4 on in a pending review on the server. */
class GiteaPendingReviewTest {
  private lateinit var mock: MockWebServer
  private lateinit var api: GiteaApi
  private lateinit var scope: CoroutineScope
  private val gitea = FakeGitea()
  private val store = GiteaDraftStore.InMemory()

  @BeforeEach
  fun setUp() {
    mock = MockWebServer()
    mock.dispatcher = gitea
    mock.start()
    api = GiteaApiImpl(GiteaServerPath(mock.url("/").toString()), HttpClient.newHttpClient(), { GiteaCredentials.AccessToken("t") }, "test",
                       GiteaServerMetadataCache()::getMetadata)
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  }

  @AfterEach
  fun tearDown() {
    scope.cancel()
    mock.close()
  }

  private suspend fun reviewData(pendingOnServer: Boolean = false, locate: (suspend (GiteaReviewThread) -> GiteaDraftLocation?)? = null) =
    GiteaPullRequestReviewData(scope, api, GiteaRepositoryPath("o", "r"), 1, "me", draftStore = store, pendingOnServer = pendingOnServer,
                               locateDraft = locate).also { data -> withTimeout(TIMEOUT) { data.state.first { it != null } } }

  private val GiteaPullRequestReviewData.current: GiteaPullRequestReviewState get() = state.value!!.getOrThrow()
  private suspend fun GiteaPullRequestReviewData.add(body: String, line: Int = 2, commit: String = "head") =
    addComment("a.kt", Side.RIGHT, line, commit, body, pending = true)

  @Test
  fun `drafts are there again after a restart and every change is stored`() = runBlocking {
    val before = reviewData()
    before.add("one")
    before.add("two", line = 3)

    val after = reviewData()
    assertEquals(listOf("one", "two"), after.current.threads.map { it.root.body })
    after.add("three", line = 4)
    assertEquals(3, after.current.threads.map { it.id }.distinct().size, "new ids don't clash with the stored ones")

    after.editComment(after.current.threads.first().id, "one!")
    after.deleteComment(after.current.threads.last().id)
    assertEquals(listOf("one!", "two"), store.load().map { it.body })

    after.submitReview(GiteaReviewEvent.COMMENT, "", "head")
    assertEquals(emptyList<GiteaDraftComment>(), store.load())

    after.add("four")
    after.discardPendingReview()
    assertEquals(emptyList<GiteaDraftComment>(), store.load())
  }

  @Test
  fun `comments that arrived although submitting failed are not sent again`() = runBlocking {
    val data = reviewData()
    data.add("typo")
    // Gitea adds the comments to the pending review first and then refuses the verdict, e.g. on a closed PR
    gitea.failSubmit = true
    assertTrue(runCatching { data.submitReview(GiteaReviewEvent.APPROVED, "", "head") }.isFailure)
    assertEquals(0, data.current.draftCount)
    assertEquals(listOf("typo"), data.current.threads.map { it.root.body })
    assertTrue(store.load().isEmpty())

    gitea.failSubmit = false
    data.submitReview(GiteaReviewEvent.COMMENT, "", "head")
    assertEquals(listOf("typo"), gitea.comments.map { it.body })
    assertFalse(data.current.hasPendingReview)
  }

  @Test
  fun `an equal older comment doesn't count as arrived`() = runBlocking {
    gitea.comments += FakeComment(50, "typo", 2, pending = false)
    val data = reviewData()
    data.add("typo")
    gitea.refuseAll = true
    assertTrue(runCatching { data.submitReview(GiteaReviewEvent.COMMENT, "", "head") }.isFailure)
    assertEquals(1, data.current.draftCount)
    assertEquals(1, store.load().size)
  }

  @Test
  fun `drafts of an older head move to their new line, those without one are kept`() = runBlocking {
    val data = reviewData(locate = { thread -> GiteaDraftLocation("b.kt", Side.RIGHT, thread.line + 10).takeIf { thread.line == 2 } })
    data.add("moved", line = 2, commit = "old")
    data.add("gone", line = 5, commit = "old")
    data.add("current", line = 7)
    assertEquals(listOf("gone"), data.unplaceableDrafts("head").map { it.body })

    data.submitReview(GiteaReviewEvent.COMMENT, "", "head")
    val sent = gitea.posts.single()
    assertEquals("head", sent["commit_id"])
    assertEquals(listOf(mapOf("path" to "b.kt", "body" to "moved", "new_position" to 12), mapOf("path" to "a.kt", "body" to "current", "new_position" to 7)),
                 sent["comments"])
    assertEquals(listOf("gone"), store.load().map { it.body })

    assertTrue(runCatching { data.submitReview(GiteaReviewEvent.COMMENT, "", "head") }.isFailure, "nothing to send")
    assertEquals(1, gitea.posts.size)
  }

  @Test
  fun `pending comments go to the server and are submitted there`() = runBlocking {
    gitea.pendingBody = "from the web"
    gitea.comments += FakeComment(50, "web", 1, pending = true)
    val data = reviewData(pendingOnServer = true)
    data.add("typo")
    assertEquals("PENDING", gitea.posts.single()["event"])
    assertEquals("from the web", gitea.posts.single()["body"], "Gitea replaces the text")
    assertEquals(0, data.current.draftCount)
    assertTrue(data.current.threads.all { it.isPending && it.id > 0 })
    assertTrue(store.load().isEmpty())

    data.submitReview(GiteaReviewEvent.APPROVED, "ok", "head")
    assertEquals(1, gitea.posts.size, "no second review")
    assertEquals("APPROVED", gitea.submitted.single()["event"])
    assertFalse(data.current.hasPendingReview)
  }

  @Test
  fun `a comment the server doesn't take stays a draft and is sent on submit`() = runBlocking {
    val data = reviewData(pendingOnServer = true)
    gitea.refuseAll = true
    data.add("typo") // no error: the field would keep the text
    val draft = data.current.threads.single()
    assertTrue(draft.isDraft)
    assertEquals(1, store.load().size)

    gitea.refuseAll = false
    data.submitReview(GiteaReviewEvent.COMMENT, "", "head")
    assertEquals(listOf("typo"), gitea.comments.map { it.body })
    assertEquals("COMMENT", gitea.submitted.single()["event"])
    assertTrue(store.load().isEmpty())
  }

  @Test
  fun `deleting the last pending comment removes the review`() = runBlocking {
    val data = reviewData(pendingOnServer = true)
    data.add("one")
    data.add("two", line = 3)
    data.deleteComment(data.current.threads.first().id)
    assertTrue(data.current.hasPendingReview)
    assertEquals(0, gitea.deletedReviews)
    data.deleteComment(data.current.threads.single().id)
    assertFalse(data.current.hasPendingReview)
    assertEquals(1, gitea.deletedReviews)
  }

  @Test
  fun `a draft that got to the server meanwhile is changed there`() = runBlocking {
    val data = reviewData(pendingOnServer = true)
    data.add("typo")
    data.editComment(-1, "typo!") // the id it had while it was sent
    assertEquals(listOf("typo!"), gitea.comments.map { it.body })
  }

  @Test
  fun `server pending reviews need 28_4`() {
    fun supports(version: String) = GiteaServerMetadata(GiteaVersion.parse(version)).supports(GiteaFeature.SERVER_PENDING_REVIEW)
    assertFalse(supports("28.0.0"))
    assertFalse(supports("28.3.9"))
    assertTrue(supports("28.4.0"))
    assertTrue(supports("29.0.0"))
  }

  private fun draft(body: String) = GiteaDraftComment(-3, "src/a b.kt", Side.LEFT, 7, "abc", body, Date(1000), Date(2000))

  @Test
  fun `state is kept per account, repository and pull request`() {
    val state = GiteaPendingReviewState()
    state.store("a", "s o/r#1").save(listOf(draft("one")))
    state.store("b", "s o/r#1").save(listOf(draft("two")))
    state.store("a", "s o/r#2").save(listOf(draft("three")))
    assertEquals(listOf("one"), state.store("a", "s o/r#1").load().map { it.body })
    assertTrue(state.store("a", "s o/other#1").load().isEmpty())

    state.forgetAccount("a")
    assertTrue(state.store("a", "s o/r#1").load().isEmpty())
    assertEquals(listOf("two"), state.store("b", "s o/r#1").load().map { it.body })

    state.store("b", "s o/r#1").save(emptyList())
    assertTrue(state.state.reviews.isEmpty())
  }

  @Test
  fun `state survives xml and forgets old reviews`() {
    val body = """  first <b> & "quoted" C:\u0041 \\ 🤖""" + "\n\n```kotlin\n\tval x = 1\n```\r\u0007"
    val state = GiteaPendingReviewState()
    state.store("a", "new").save(listOf(draft(body)))
    state.store("a", "old").save(listOf(draft("old")))
    val saved = state.state
    saved.reviews.single { it.pullRequest == "old" }.changed = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(181)
    val xml = JDOMUtil.write(XmlSerializer.serialize(saved))

    val restored = GiteaPendingReviewState()
    restored.loadState(XmlSerializer.deserialize(JDOMUtil.load(xml), GiteaPendingReviewState.PendingReviews::class.java))
    assertEquals(listOf(draft(body)), restored.store("a", "new").load())
    assertTrue(restored.store("a", "old").load().isEmpty())
  }

  private data class FakeComment(val id: Long, val body: String, val line: Int, val pending: Boolean)

  /** Reviews of "me" on one PR as Gitea keeps them: review 7 is the pending one, 8 has everything submitted. */
  private class FakeGitea : Dispatcher() {
    val comments = CopyOnWriteArrayList<FakeComment>()
    val posts = CopyOnWriteArrayList<Map<*, *>>()
    val submitted = CopyOnWriteArrayList<Map<*, *>>()
    var pendingBody = ""
    var deletedReviews = 0

    /** The verdict is refused after the comments were added. */
    @Volatile
    var failSubmit = false

    /** Every change is refused right away. */
    @Volatile
    var refuseAll = false
    private var nextId = 100L

    override fun dispatch(request: RecordedRequest): MockResponse {
      val path = request.url.encodedPath
      val body = request.body?.utf8()?.takeIf { it.isNotEmpty() }?.let { GiteaJson.mapper.readValue(it, Map::class.java) }.orEmpty()
      return when {
        request.method == "GET" -> get(path)
        refuseAll -> response(500, "{}")
        request.method == "POST" && path.endsWith("/reviews") -> createReview(body)
        request.method == "POST" && path.endsWith("/reviews/7") -> {
          submitted += body
          submit()
        }
        request.method == "DELETE" && path.endsWith("/reviews/7") -> {
          deletedReviews++
          comments.removeIf { it.pending }
          response(204, "")
        }
        request.method == "DELETE" -> {
          comments.removeIf { it.id == path.substringAfterLast('/').toLong() }
          response(204, "")
        }
        request.method == "PATCH" -> {
          val index = comments.indexOfFirst { it.id == path.substringAfterLast('/').toLong() }
          comments[index] = comments[index].copy(body = body["body"] as String)
          response(200, """{"id":1,"body":""}""")
        }
        else -> response(404, "{}")
      }
    }

    private fun createReview(body: Map<*, *>): MockResponse {
      posts += body
      for (comment in body["comments"] as List<*>) {
        comment as Map<*, *>
        comments += FakeComment(nextId++, comment["body"] as String, comment["new_position"] as Int, pending = true)
      }
      return when {
        body["event"] == "PENDING" -> response(200, review(7, "PENDING", 1))
        failSubmit -> response(422, """{"message":"closed"}""")
        else -> submit()
      }
    }

    private fun submit(): MockResponse {
      comments.replaceAll { it.copy(pending = false) }
      return response(200, review(8, "COMMENT", 1))
    }

    private fun get(path: String): MockResponse {
      val (pending, done) = comments.partition { it.pending }
      return when {
        path.endsWith("/reviews") -> response(200, listOfNotNull(
          review(7, "PENDING", pending.size).takeIf { pending.isNotEmpty() },
          review(8, "COMMENT", done.size).takeIf { done.isNotEmpty() },
        ).joinToString(",", "[", "]"))
        path.endsWith("/reviews/7/comments") -> response(200, pending.joinToString(",", "[", "]", transform = ::json))
        path.endsWith("/reviews/8/comments") -> response(200, done.joinToString(",", "[", "]", transform = ::json))
        else -> response(404, "{}")
      }
    }

    private fun review(id: Int, state: String, count: Int) =
      """{"id":$id,"state":"$state","body":"$pendingBody","commit_id":"head","user":{"id":1,"login":"me"},"comments_count":$count}"""

    private fun json(comment: FakeComment) =
      """{"id":${comment.id},"body":"${comment.body}","user":{"id":1,"login":"me"},"path":"a.kt","position":${comment.line},"commit_id":"head"}"""

    private fun response(code: Int, body: String) = MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()
  }

  private companion object {
    const val TIMEOUT = 10_000L
  }
}
