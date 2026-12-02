package de.hendrikfrahmann.giteaplugin.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import de.hendrikfrahmann.giteaplugin.util.GiteaBundle

/** `Settings | Tools | Gitea | MCP`; child of [GiteaGeneralSettingsConfigurable]. */
class GiteaMcpSettingsConfigurable : BoundConfigurable(GiteaBundle.message("settings.mcp.display.name"), HELP_TOPIC) {
  override fun createPanel(): DialogPanel {
    val settings = GiteaSettings.getInstance()
    return panel {
      mcpGroup(settings)
    }
  }

  /**
   * The IDE's MCP server reads the toolsets' `isEnabled()` once (2026.3 caches the tool list and only recomputes it when a
   * toolset extension is added or removed), so the first switch takes effect after a restart; offered once the Settings
   * dialog is closed. The write switch needs none: the tools check it on every call.
   */
  override fun apply() {
    val settings = GiteaSettings.getInstance()
    val toolsBefore = settings.mcpToolsEnabled
    super.apply()
    if (settings.mcpToolsEnabled != toolsBefore) {
      ApplicationManager.getApplication().invokeLater(::offerRestart, ModalityState.nonModal())
    }
  }

  private fun offerRestart() {
    val answer = Messages.showYesNoDialog(
      GiteaBundle.message("settings.mcp.restart.message"),
      GiteaBundle.message("settings.mcp.restart.title"),
      GiteaBundle.message("settings.mcp.restart.now"),
      GiteaBundle.message("settings.mcp.restart.later"),
      Messages.getQuestionIcon(),
    )
    if (answer == Messages.YES) {
      ApplicationManager.getApplication().restart()
    }
  }

  /** Gitea tools for AI assistants connected to the IDE's MCP server; both switches off by default. */
  private fun Panel.mcpGroup(settings: GiteaSettings) {
    group(GiteaBundle.message("settings.mcp.group")) {
      lateinit var tools: Cell<JBCheckBox>
      row {
        tools = checkBox(GiteaBundle.message("settings.mcp.tools"))
          .bindSelected({ settings.mcpToolsEnabled }, { settings.mcpToolsEnabled = it })
          .comment(GiteaBundle.message("settings.mcp.tools.comment"))
      }
      indent {
        row {
          checkBox(GiteaBundle.message("settings.mcp.write.tools"))
            .bindSelected({ settings.mcpWriteToolsEnabled }, { settings.mcpWriteToolsEnabled = it })
            .comment(GiteaBundle.message("settings.mcp.write.tools.comment"))
        }.enabledIf(tools.selected)
      }
    }
  }

  companion object {
    const val HELP_TOPIC: String = "settings.gitea.mcp"
  }
}
