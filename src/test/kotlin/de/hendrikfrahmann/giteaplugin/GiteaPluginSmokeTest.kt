package de.hendrikfrahmann.giteaplugin

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vcs.annotate.AnnotationGutterActionProvider
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.ToolWindowEP
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import de.hendrikfrahmann.giteaplugin.actions.ui.GiteaActionsStatusBarWidgetFactory
import de.hendrikfrahmann.giteaplugin.actions.ui.toolwindow.GiteaActionsToolWindowFactory
import de.hendrikfrahmann.giteaplugin.pullrequest.ui.toolwindow.GiteaToolWindowFactory
import de.hendrikfrahmann.giteaplugin.ui.action.GiteaAnnotationGutterActionProvider
import de.hendrikfrahmann.giteaplugin.ui.action.GiteaPullRequestAnnotationGutterActionProvider
import de.hendrikfrahmann.giteaplugin.util.GiteaBundle
import de.hendrikfrahmann.giteaplugin.util.GiteaIcons
import java.awt.GraphicsEnvironment
import java.io.File

class GiteaPluginSmokeTest : BasePlatformTestCase() {
  fun `test plugin and Git4Idea are present`() {
    // In tests the plugin is loaded from the classpath, so class loading is checked via runIde instead
    // isEnabled, not just present: a plugin whose dependency fails to load is present but disabled
    assertTrue("Gitea plugin not enabled", PluginManagerCore.isLoaded(PluginId.getId("de.hendrikfrahmann.giteaplugin")))
    assertTrue("Git4Idea not enabled", PluginManagerCore.isLoaded(PluginId.getId("Git4Idea")))
  }

  fun `test bundle and icons resolve`() {
    assertEquals("Gitea Pull Requests", GiteaBundle.message("toolwindow.stripe.${GiteaToolWindowFactory.ID}"))
    assertEquals("Gitea Actions", GiteaBundle.message("toolwindow.stripe.${GiteaActionsToolWindowFactory.ID}"))
    // headless (Linux CI) the platform hands out a 1x1 placeholder until icons are activated
    val headless = GraphicsEnvironment.isHeadless()
    if (headless) {
      IconLoader.activate()
    }
    try {
      assertEquals(16, GiteaIcons.Gitea.iconWidth)
      assertEquals(16, GiteaIcons.GiteaToolWindow.iconWidth)
    }
    finally {
      if (headless) {
        IconLoader.deactivate()
      }
    }
  }

  fun `test hosting actions are registered`() {
    val actionManager = ActionManager.getInstance()
    for ((groupId, actionId) in listOf("Git.Hosting.Open.In.Browser.Group" to "de.hendrikfrahmann.giteaplugin.Open.In.Browser",
                                       "Git.Hosting.Copy.Link.Group" to "de.hendrikfrahmann.giteaplugin.Copy.Link")) {
      val group = actionManager.getAction(groupId) as DefaultActionGroup
      assertTrue("$actionId not in $groupId", group.childActionsOrStubs.any { actionManager.getId(it) == actionId })
    }
    val providers = AnnotationGutterActionProvider.EP_NAME.extensionList
    assertTrue(providers.any { it is GiteaAnnotationGutterActionProvider })
    assertTrue(providers.any { it is GiteaPullRequestAnnotationGutterActionProvider })
  }

  fun `test pull request tool window and actions are registered`() {
    val actionManager = ActionManager.getInstance()
    for (name in listOf("PullRequest.Show.List", "PullRequest.Show", "PullRequest.Open.In.Browser",
                      "PullRequest.Copy.Link", "PullRequest.List.Refresh", "PullRequest.List.Actions")) {
      val id = "$ID_PREFIX$name"
      assertNotNull(id, actionManager.getAction(id))
    }
    assertTrue(ToolWindowEP.EP_NAME.extensionList.any { it.id == GiteaToolWindowFactory.ID })
  }

  fun `test actions tool window, status bar widget and actions are registered`() {
    val actionManager = ActionManager.getInstance()
    val names = listOf("Actions.Show", "Actions.Refresh", "Actions.Open.Log", "Actions.Open.PullRequest",
                       "Actions.Run.Rerun", "Actions.Run.Rerun.Failed", "Actions.Job.Rerun", "Actions.Run.Cancel",
                       "Actions.Run.ForceCancel", "Actions.Run.Approve", "Actions.Run.Delete", "Actions.Workflow.Dispatch",
                       "Actions.Artifact.Download", "Actions.Run.Download.Logs", "Actions.Open.In.Browser",
                       "Actions.Copy.Link", "Actions.Secrets", "Actions.Toolbar", "Actions.Tree.Popup", "PullRequest.ShowActions")
    for (name in names) {
      val id = "$ID_PREFIX$name"
      val action = actionManager.getAction(id)
      assertNotNull(id, action)
      if (action !is ActionGroup) {
        assertFalse("$id has no text", action!!.templatePresentation.text.isNullOrBlank())
      }
    }
    assertTrue(ToolWindowEP.EP_NAME.extensionList.any { it.id == GiteaActionsToolWindowFactory.ID })
    assertTrue(StatusBarWidgetFactory.EP_NAME.extensionList.any { it.id == GiteaActionsStatusBarWidgetFactory.ID })
  }

  /** Action ids are global in the IDE: a generic one like `Gitea.Clone` fails as soon as another Gitea plugin uses it too. */
  fun `test action ids start with the plugin id`() {
    val xml = File("src/main/resources/META-INF/plugin.xml").readText()
    val ids = Regex("""<(?:action|group)\s[^>]*\bid="([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toList()
    assertFalse(ids.isEmpty())
    assertEquals(emptyList<String>(), ids.filterNot { it.startsWith(ID_PREFIX) })
  }

  /** Tool window ids are global too: with a second "Gitea Pull Requests" the IDE fails to register one of them. */
  fun `test tool window ids start with the plugin id`() {
    val xml = File("src/main/resources/META-INF/plugin.xml").readText()
    val ids = Regex("""\b(?:toolWindowId|toolWindow\s+id)="([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toSet()
    assertEquals(setOf(GiteaToolWindowFactory.ID, GiteaActionsToolWindowFactory.ID), ids)
    assertEquals(emptyList<String>(), ids.filterNot { it.startsWith(ID_PREFIX) })
  }

  private companion object {
    const val ID_PREFIX = "de.hendrikfrahmann.giteaplugin."
  }
}
