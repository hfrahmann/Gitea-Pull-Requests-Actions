package de.hendrikfrahmann.giteaplugin.pullrequest.ui.details

import com.intellij.collaboration.ui.codereview.diff.model.RefComparisonChangesSorter
import com.intellij.collaboration.util.ChangesSelection
import com.intellij.collaboration.util.RefComparisonChange
import com.intellij.openapi.ListSelection
import com.intellij.openapi.project.Project
import de.hendrikfrahmann.giteaplugin.repository.GiteaProjectSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Puts changes in the order of the changes tree, so "Next Difference" in a diff visits the files top to bottom. Gitea's
 * diff is sorted by path bytes, while the tree groups by directory and module and ignores case.
 */
object GiteaChangesSorting {
  /** Sorts by the grouping of the changes trees; emits again when that changes. */
  fun sorterFlow(project: Project): Flow<(List<RefComparisonChange>) -> List<RefComparisonChange>> =
    GiteaProjectSettings.getInstance(project).changesGrouping.map { grouping -> RefComparisonChangesSorter.Grouping(project, grouping)::sort }

  /** The files of [selection] in tree order: a single file stays selected, a selection of several starts at the top. */
  suspend fun sort(project: Project, selection: ChangesSelection): ListSelection<RefComparisonChange> = withContext(Dispatchers.Default) {
    val sorted = RefComparisonChangesSorter.Grouping(project, GiteaProjectSettings.getInstance(project).changesGrouping.value).sort(selection.changes)
    val index = when (selection) {
      is ChangesSelection.Precise -> sorted.indexOf(selection.changes.getOrNull(selection.selectedIdx)).coerceAtLeast(0)
      is ChangesSelection.Fuzzy -> 0
    }
    ListSelection.createAt(sorted, index)
  }
}
