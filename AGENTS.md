# qbit-mobile-scanners

Level: Installed by others

## Before editing

Read [README.md](README.md), [CONTRIBUTING.md](CONTRIBUTING.md) for setup and conventions on this branch.
Apply the existing project instructions in [AGENT-NOTES.md](AGENT-NOTES.md).
Edit the notes when project rules change. Keep `CLAUDE.md` as the single `@AGENTS.md` import.
For vulnerability reports, follow [SECURITY.md](SECURITY.md).

## Where to work

Key files and directories include `base/`, `integrations/`, `demo/`, `e2e/`.
Check the scanner integration and demo separately. Report any tests requiring physical hardware.

## Checks

Run `./mvnw verify` from the Maven project root.
Run `git diff --check` and report failed or skipped checks, including any missing prerequisites.

## Differences

Check `.gitea/workflows/` and `.github/workflows/` separately before changing automation.
