# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.1.2] - Unreleased

### Added

- Pull request list: quick filter "Reviewed by me" and a "Review" filter for the pull requests you have already reviewed.

### Fixed

- "window with id="Gitea Pull Requests" is already registered" error when another Gitea plugin is installed: the tool
  windows have their own, unique IDs now. If you moved them or assigned shortcuts to them, set that up again once.
- Diff of a pull request: the files have the same order as in the changes tree, so *Next Difference* no longer skips files
  when you start with the first one.
- Error when the state of a Gitea issue is changed while opening it as a task (*Tools | Tasks & Contexts | Open Task*).
- Paragraphs separated by an empty line in descriptions and comments are shown with space between them.
- Line breaks in descriptions and comments are shown as in the web UI; before, the lines ran together.
- Tables in descriptions and comments have borders.
- Gitea 29: an existing pull request from a fork that you have no access to is found again.
- Pending review comments are no longer lost when the IDE or project is closed or the account is switched. With Gitea 28.4
  or newer they are also stored as a pending review on the server, as in the web UI.

## [1.1.1] - 2026-12-18

### Fixed

- "ID 'Gitea.Clone' is already taken" error when another Gitea plugin is installed: all actions of the plugin have their
  own, unique IDs now. Shortcuts assigned to Gitea actions by hand and Gitea actions added to toolbars or menus have to be
  set up again once.

## [1.1.0] - 2026-12-02

### Changed

- Requires IntelliJ-based IDEs 2026.2 or newer.
- The behaviour options moved from *Settings | Version Control | Gitea | Settings* to *Settings | Tools | Gitea*
  (refresh), split into the pages *Pull Requests*, *Actions* (runs, artifacts, local workflow runs) and *MCP*; accounts
  and connections stay under *Version Control | Gitea*. Existing settings are kept.

### Added

- Git log: a "Gitea Checks" column with the checks of each commit; a click lists them, Gitea Actions jobs open in the
  Actions tool window. Only visible rows are loaded.
- Gitea tools for AI assistants via the IDE's MCP server (`giteapr_…`, categories "Gitea Pull Requests" and "Gitea
  Actions"): read pull requests, reviews, checks, runs and job logs; optionally also comment, review, merge, re-run and
  dispatch. Off by default, see *Settings | Tools | Gitea | MCP*.
- Simplified Chinese user interface, shown when the IDE language is set to Chinese (Simplified). The wording follows
  the IDE's own Chinese GitLab and GitHub integrations and Gitea's Chinese UI (e.g. 合并请求 for pull requests).

## [1.0.5] - 2026-11-20

### Fixed

- "Conflicting component name 'GiteaSettings'" error when another Gitea plugin is installed: the plugin stores its settings
  under its own names now. Settings and accounts are taken
  over from `gitea.xml` once; per-project state (selected remote, default account, seen/viewed PRs, filter history) starts
  fresh.

## [1.0.4] - 2026-11-10

### Added

- Local workflow runs: the Run tool window shows the log like a run on Gitea – the runner's output and every job (each
  matrix combination on its own) in a list, the selected job's log folded by step with the step's result, `::group::`
  blocks, highlighted errors and warnings, and optional timestamps. While nothing is selected, the view follows the running
  job, and at the end the first failed one.

### Changed

- Installing the plugin no longer needs an IDE restart. Disabling, uninstalling or updating it still does.

### Fixed

- Local workflow runs in Docker: git refused the repository ("detected dubious ownership"), so the run had no commit, ref
  or remote, and the log showed "not located inside a git repository".

### Security

- Cloning and sharing over SSH use the server's SSH URL only if it is a plain `ssh://` or `user@host:path` URL, else
  HTTPS, and clone into a folder named after the repository only if the name is a plain folder name. A malicious server
  could otherwise have run commands on your machine through git options in the URL (`--upload-pack=…`).

## [1.0.3] - 2026-11-06

### Added

- Errors: exceptions and freezes caused by the plugin can be reported to the developer through JetBrains Marketplace, from
  the IDE's "Internal Errors" dialog.

### Fixed

- Login: a wrong token on a working Gitea server said "No Gitea API found" instead of saying that the token is invalid. The
  "Test Connection" button and the accounts list had the same problem, and the accounts list now offers to log in again.
- IntelliJ IDEA 2026.3: the plugin failed with "NoClassDefFoundError: com/fasterxml/jackson/databind/json/JsonMapper" at
  startup and could not load accounts or pull requests.
- Login via browser from the settings (IntelliJ IDEA 2026.2 and later): the new account disappeared when you returned
  from the browser, so the login seemed to do nothing.
- Login: a login that fails now always says why. Before, it ended without any message when the browser login timed out
  or when the plugin hit an error of its own, and a refused connection only showed "ConnectException".
- Browser login: "The OAuth login has expired" is only shown when the server rejects the login. If the server is unreachable
  or has moved, the actual problem is shown, without asking to log in again.
- Settings: the login menu of an account's "Log in" link opens at the account's row instead of the middle of the list.

## [1.0.2] - 2026-11-04

### Added

- Pull request list: a "Draft" filter hides draft (WIP) pull requests or shows only them.
- Pull request files: "Open in Browser" in the context menu opens the selected file in the diff on Gitea, of the pull
  request or the selected commit.

### Fixed

- Review: "Request changes" without review text failed with "review event REQUEST_CHANGES requires a body", also with
  inline comments (unlike the Gitea web UI, the API needs a text). "Comment" without text and inline comments failed
  with "review requires a body or a comment". The submit popup now asks for the text instead.

## [1.0.1] - 2026-11-01

### Added

- Pull requests: a dot marks open pull requests you authored, review or are assigned to that changed since you last
  opened them, in the list and on the tool window icon (like GitHub). The list is also refreshed in the background.

### Changed

- Pull request timeline: texts are limited to a readable width again, like in the GitHub and GitLab plugins.

### Fixed

- Pull request details: a pull request without commits (e.g. closed after its branch was merged elsewhere) showed
  "Could not load the changes – List is empty." It now shows "No changes between `branch` and `base`", like GitHub and
  GitLab.

## [1.0.0] - 2026-10-28

### Added

- Accounts: several Gitea servers, login with OAuth (browser) or access token, git HTTPS authentication with the
  account's token.
- Clone from Gitea, share a project on Gitea, open and copy links to files, lines, commits and annotations.
- Pull requests tool window: list with filters and search, details, commits and changes with viewed state, timeline
  with replies, edits and reactions.
- Code review in the diff and in the editor: inline comments, suggested changes, pending reviews submitted as approve,
  request changes or comment.
- Create, check out, merge (merge, rebase, squash, fast-forward, auto-merge), close, reopen, draft and update pull
  requests; branch widget and push notifications for the current branch's pull request.
- Gitea Actions tool window: runs of the current branch, the workflows and pull requests; jobs, steps and live logs;
  re-run, cancel, artifacts and run logs download; status bar widget and finish notifications.
- Run workflows on Gitea (`workflow_dispatch`) or locally with `gitea-runner exec`, from the tool window or the
  workflow file in the editor.
- Repository secrets and variables.
- Gitea issues as tasks.
- Gitea logo on workflow files and on `.gitea` folders in the project view.
