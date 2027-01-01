# Einspila Development Workflow

Read this file and the linked project specification in `AGENTS.md` (repository root) before each implementation stage. All commands below run from `app/` with its `.venv` (`cd app`). Keep work scoped to one stage at a time.

## Before editing

1. Read the current instructions, relevant code, dependencies, tests, and the latest entry in `DEVELOPMENT_STATUS.md`.
2. List the stage's corner cases, risks, and behavior boundaries before writing tests. Preserve the working baseline unless an explicit behavior change is requested.
3. Write a short implementation plan and a check matrix with expected results in the stage notes.
4. Start with tests, then make the smallest useful change. Keep external downloads, YouTube, and real Demucs execution out of default tests.
5. Follow the coding style in [`ponytail.md`](ponytail.md): the smallest complete change, no unrequested abstractions or options, reuse what the codebase already has, and end each report with what was skipped or not checked. Where it allows skipping a test, this workflow's stricter test and gate requirements still apply.

## Verification and review

- **Intermediate commits run only the tests that check what changed** (the user's rule, version 18): the test files and cases for the touched functionality (for a page change, the browser test that covers it; for playback logic, the node tests), not the whole suite. Live YouTube/Demucs tests are opt-in only.
- **The heavy gate — the complete offline suite plus the live E2Es below, and the macOS run — goes once after the version's last step, or after several commits that change the app substantially** (server, worker, separation, storage, launcher): run the full real-browser live E2E (`tests/test_e2e_live.py`, the direct link of «Guitarist Singing», a 26-second Creative Commons Attribution video from Freestocks) and the live upload E2E (`tests/test_e2e_upload.py`, a generated 10-second file opened through the file picker)**, using the actual API and separate worker plus the real pytubefix downloader and CPU Demucs separator: `$env:RUN_LIVE_E2E = "1"; py -m pytest -q -m e2e -s`. Playwright drives the installed Edge or Chrome in a visible window; do not substitute headless browser media or fakes for this gate. It intentionally needs internet, an installed browser, disk space, model weights, and several minutes. If it fails or cannot run, do not finish the version; record the blocker and keep working or report that the commit gate is unmet. The normal offline suite remains network-free.
- Report actual command results. Do not move to the next stage or commit if a required check fails; fix it within the current stage.
- Review the diff for accidental behavior changes, unsafe paths, secrets, local media, generated stems, databases, temporary outputs, and log files.
- Update `DEVELOPMENT_STATUS.md` with actual changes and verification results before committing. Commit only after checks pass and working behavior is confirmed.

## Commit and push policy

- **Commit automatically after every completed step.** When a step's targeted checks pass and the diff is reviewed, create a local commit without asking. One step = one focused commit with a descriptive message. Do not batch several steps into one commit, and do not commit a step whose gate failed or could not run — report the blocker instead.
- Before committing, verify that no local media, stems, databases, logs, temporary outputs, or secrets are staged (`git status`, `git diff --cached --stat`). Stage files explicitly rather than with blanket `git add -A` when untracked files are present.
- **Do not push during a version.** Pushing to `origin` happens only at the end of a version, after the user has manually verified it and explicitly asked to push. Until then, commits stay local.
- **Commit messages carry no `Co-Authored-By` or other AI attribution lines** (the user's request).
- **macOS checks go through a temporary `mac-check` branch.** A change that still needs the macOS GitHub Actions run is pushed to `mac-check` (force-pushing that branch is fine); main receives only commits that are already green there, and the branch is deleted afterwards. The workflow runs every check even after a failure and the browser test lists all failed checks with screenshots (`AUDIO_STEMS_SOFT_CHECKS`), so read the whole list before fixing.
- **Ask about the push when the plan is done.** After the last step of the version's plan is committed, ask the user whether to push; push only after an explicit yes.
- **Every new page text is translated into every dictionary in `app/web/i18n`** (Ukrainian included) before the version ships; a text no dictionary has shows in English.
- **Each version pushed to main is a GitHub Release** (since version 17; the in-app updater reads them): `app/VERSION` holds the version's number, and after the push a release `vNN` (`vNN.N` for a point version such as 18.1) is published from that commit titled `Version NN` with the version's notes from `DEVELOPMENT_STATUS.md`. Title and notes are in English (the app's update dialog shows the title to every user, whatever their language). After a `---` line, the notes' translations follow, one collapsed `<details><summary>` block per language, named in that language and ordered by language code: every language in `app/web/i18n`, and Ukrainian (`Українська`) always. Russian is one of these translations, never the title or the first text. Publishing is part of the push the user agreed to. The public downloads repository `sergeypolevich/einspila` (since version 33; the updater of version 34 on reads it) copies each release once `release.yml` has attached its files: its workflow **Mirror releases** runs every hour; run it at once with `gh workflow run mirror.yml -R sergeypolevich/einspila` and check the copy's files. Versions up to 33 keep updating from this repository's releases, so they stay here too.

## Logging contract

Use readable console logs and rotating JSON Lines logs. Emit UTC ISO-8601 timestamps and fields `timestamp`, `level`, `module`, `event`, exact-case `ClientID` (JSON null when absent), `batch_id`, `job_id`, and `message`. Include `attempt` for retries and `error_type` plus exception/stack details for failures. Default to INFO; default rotation is 10 MB with five backups. Make these settings configurable. Never serialize passwords, tokens, cookies, or secret configuration. Persist business job events in the database separately from text logs.

## Checkpoint and handoff

Before each stage, assemble a compact working packet from `AGENTS.md`, this workflow, that stage's plan, completed status notes, and only the relevant source/tests. Record enough context in `DEVELOPMENT_STATUS.md` to resume after conversation compaction. Do not claim a token count; if work must pause, record exact progress, checks, blockers, and next action.

## Stage report

Report the objective, files and behavior changed, commands and actual outcomes, expected results, limitations/blockers, commit ID (if one was created), and the next stage. Do not claim a stage is complete when required verification remains.
