---
name: rime-schema-test
description: Interpret Foxy schema-test reports and guide a bounded test-and-repair loop.
---

# Rime schema test and repair loop

Foxy runs the suite. Use the supplied before/after reports and bounded candidate previews to choose the next patch.

## Workflow

1. Compare by stable case id. Check workspace id/revision, suite, profile, backend identity and hash, deployment status and status transitions.
2. For each failing case, use the failing location, expected/actual values, preedit, commit and current-page candidate preview (index, text, comment). Do not invent candidates, rankings or backend capabilities.
3. Classify each case as regression, improvement, existing failure, unsupported or unchanged. Never call a skipped or unsupported case a pass.
4. Request the smallest patch against the current revision. Preserve passing behavior and unrelated settings; do not change the suite unless the requested behavior changed.
5. If no safe fix is possible, return `files: []` with a precise blocker summary. Foxy keeps the draft unapplied and reports failure.
6. Stop when the suite passes without regressions or the bounded repair rounds are exhausted.

## Distinctions

- `DEPLOY_FAILED`: the deployment diagnostic matters; candidate assertions were not evaluated.
- `PASSED → FAILED`: regression from the tested revision. `FAILED → PASSED`: improvement only when suite, profile and backend match.
- `UNSUPPORTED`: the backend lacks a required API; do not treat it as a schema failure or switch backends silently. `NOW_UNSUPPORTED`: previous behavior can no longer be evaluated.
- `EXISTING_FAILURE`: failed in the baseline and still fails; it is not a new regression, but address it only if it is part of the goal.
- Candidate text assertions never inspect comments. Use `candidateCommentAtIndex` or `candidateCommentContains`; `candidateContains` matches an exact current-page candidate, not a substring.
- `fileContains` and `fileNotContains` check bounded workspace-relative wiring, not deployment results.

## Evidence and privacy

Use only Foxy-supplied reports and workspace content. Never request full dictionaries, user databases, credentials or unrelated logs. A report for a different revision, suite, profile or backend does not authorize applying the current draft.
