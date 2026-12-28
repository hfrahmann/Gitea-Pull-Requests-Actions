package de.hendrikfrahmann.giteaplugin.pullrequest

import com.intellij.collaboration.ui.codereview.changes.CodeReviewChangeListComponentFactory
import com.intellij.collaboration.ui.codereview.details.model.CodeReviewChangeListViewModel
import com.intellij.collaboration.ui.codereview.diff.model.AsyncDiffViewModel
import com.intellij.collaboration.ui.codereview.diff.model.PreLoadingCodeReviewAsyncDiffViewModelDelegate
import com.intellij.collaboration.util.ChangesSelection
import com.intellij.collaboration.util.ComputedResult
import com.intellij.collaboration.util.RefComparisonChange
import com.intellij.collaboration.util.filePath
import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.diff.requests.DiffRequest
import com.intellij.openapi.ListSelection
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.ui.ChangesGroupingSupport
import com.intellij.openapi.vcs.changes.ui.VcsTreeModelData
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.vcsUtil.VcsUtil
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.details.GiteaChangesSorting
import de.hendrikfrahmann.giteaplugin.repository.GiteaProjectSettings
import git4idea.GitRevisionNumber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The diffs list their files like the changes tree, not in the order of Gitea's diff. */
class GiteaChangesSortingTest : BasePlatformTestCase() {
  private lateinit var cs: CoroutineScope
  private val settings get() = GiteaProjectSettings.getInstance(project)

  /** Git's order: by path bytes. */
  private val changes by lazy {
    listOf(change("README.md"), change("Zebra.kt"), change("a.kt"), change("a/b.kt"), change("a/c/d.kt"), change("apple.kt"),
           change("b/Z.kt"), change("b/a.kt"), change("b/new.kt", before = "old/name.kt"), change("c/gone.kt", after = null))
  }

  override fun setUp() {
    super.setUp()
    cs = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  }

  override fun tearDown() {
    try {
      cs.cancel()
      settings.loadState(GiteaProjectSettings.SettingsState())
    }
    finally {
      super.tearDown()
    }
  }

  fun `test files are sorted like the tree`() {
    val groupings = listOf(GiteaProjectSettings.DEFAULT_CHANGES_GROUPING, setOf(ChangesGroupingSupport.DIRECTORY_GROUPING), emptySet())
    for (grouping in groupings) {
      settings.setChangesGrouping(grouping)
      val sorted = sort(ChangesSelection.Fuzzy(changes)).list

      assertFalse("differs from git's order for $grouping", names(changes) == names(sorted))
      assertEquals("$grouping", names(treeOrder()), names(sorted))
    }
  }

  fun `test a single file stays selected`() {
    for (change in changes) {
      val sorted = sort(ChangesSelection.Precise(changes, change))
      assertEquals(change, sorted.list[sorted.selectedIndex])
    }
  }

  fun `test all files start at the top of the tree`() {
    val sorted = sort(ChangesSelection.Fuzzy(changes))
    assertEquals(0, sorted.selectedIndex)
    assertEquals(treeOrder().first(), sorted.list.first())
  }

  fun `test the review diff follows the grouping and keeps its file`() = runBlocking {
    val delegate = PreLoadingCodeReviewAsyncDiffViewModelDelegate.create(
      flowOf(ComputedResult.success(Unit)), GiteaChangesSorting.sorterFlow(project),
    ) { _, change: RefComparisonChange -> FileViewModel(change) }
    val selected = changes.first { it.filePath.name == "d.kt" }
    delegate.showChanges(ListSelection.createAt(changes, changes.indexOf(selected)))
    val states = delegate.changes.mapNotNull { it?.result?.getOrNull()?.selectedChanges }

    for (grouping in listOf(GiteaProjectSettings.DEFAULT_CHANGES_GROUPING, emptySet())) {
      settings.setChangesGrouping(grouping)
      val expected = GiteaChangesSorting.sort(project, ChangesSelection.Fuzzy(changes)).list
      val shown = withTimeout(TIMEOUT) { states.first { state -> state.list.map { it.change } == expected } }
      assertEquals(selected, shown.list[shown.selectedIndex].change)
    }
  }

  fun `test the grouping is saved`() {
    assertEquals(GiteaProjectSettings.DEFAULT_CHANGES_GROUPING, GiteaProjectSettings().changesGrouping.value)
    for (grouping in listOf(setOf(ChangesGroupingSupport.REPOSITORY_GROUPING), emptySet())) {
      val saved = GiteaProjectSettings().apply { setChangesGrouping(grouping) }
      val xml = serialize(saved.state)!!
      val restored = GiteaProjectSettings().apply { loadState(xml.deserialize(GiteaProjectSettings.SettingsState::class.java)) }
      assertEquals(grouping, restored.changesGrouping.value)
    }
  }

  private fun sort(selection: ChangesSelection): ListSelection<RefComparisonChange> = runBlocking { GiteaChangesSorting.sort(project, selection) }

  /** What the platform's tree shows, top to bottom. */
  private fun treeOrder(): List<RefComparisonChange> {
    val tree = CodeReviewChangeListComponentFactory.createIn(cs, ListViewModel(), null, "")
    fun shown() = VcsTreeModelData.all(tree).userObjects(RefComparisonChange::class.java)
    PlatformTestUtil.waitWithEventsDispatching("The tree is empty", { shown().size == changes.size }, TIMEOUT_SECONDS)
    return shown()
  }

  private fun names(changes: List<RefComparisonChange>) = changes.map { it.filePath.path.removePrefix("$ROOT/") }

  private fun change(path: String, before: String? = path, after: String? = path) =
    RefComparisonChange(GitRevisionNumber("base"), before?.let(::filePath), GitRevisionNumber("head"), after?.let(::filePath))

  private fun filePath(path: String) = VcsUtil.getFilePath("$ROOT/$path", false)

  private inner class ListViewModel : CodeReviewChangeListViewModel.WithGrouping {
    override val project: Project get() = this@GiteaChangesSortingTest.project
    override val changes: List<RefComparisonChange> get() = this@GiteaChangesSortingTest.changes
    override val grouping: StateFlow<Set<String>> get() = settings.changesGrouping
    override val selectionRequests: SharedFlow<CodeReviewChangeListViewModel.SelectionRequest> = MutableSharedFlow()
    override val changesSelection: StateFlow<ChangesSelection?> = MutableStateFlow(null)
    override fun setGrouping(grouping: Collection<String>) = settings.setChangesGrouping(grouping)
    override fun updateSelectedChanges(selection: ChangesSelection?) = Unit
    override fun showDiffPreview() = Unit
    override fun showDiff() = Unit
  }

  private class FileViewModel(val change: RefComparisonChange) : AsyncDiffViewModel {
    override val request: StateFlow<ComputedResult<DiffRequest>?> = MutableStateFlow(null)
    override fun reloadRequest() = Unit
  }

  private companion object {
    const val ROOT = "/repo"
    const val TIMEOUT = 10_000L
    const val TIMEOUT_SECONDS = 10
  }
}
