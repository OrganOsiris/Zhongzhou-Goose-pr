---
name: schema-tester-config
description: Convert a requested Rime behavior into a typed schema-test v1 JSON suite.
---

# Rime schema test configuration

Create data-only JSON for Foxy's Kotlin schema tester. Never emit JavaScript, Lua, shell commands, or free-form expressions.

## Workflow

1. Read `profileId`, `schemaIds`, switch names, option names and wiring from the workspace facts. Test only behavior a Rime session can observe.
2. Separate "candidate is available" from "candidate ranks first". Assert an index only when the user explicitly asks for the ranking or the baseline report proves it.
3. Use one case per independent behavior. Multiple `keySequence` steps in one case share a session; an assertion sees the snapshot after its own step (case-level assertions see the final step).
4. Use ASCII input plus librime notation: `{space}` to select/commit, `{Return}` to commit. Do not put a literal space in `value` when you mean a key press. A candidate assertion does not move the highlight; select the desired candidate (for example `{space}` commits the highlighted one) before asserting an exact commit.
5. Keep ids stable and unique; keep passing regression cases when repairing.
6. Validate against the embedded JSON Schema. Host validation is authoritative. Never read the schema via a `../` workspace path.

## Choosing assertions

| Requirement | Assertion |
|---|---|
| A current-page candidate equals the text exactly | `candidateContains` |
| Candidate at a zero-based current-page index | `candidateAtIndex` |
| A current-page comment contains the text | `candidateCommentContains` |
| Comment at a zero-based index equals the text | `candidateCommentAtIndex` |
| Preedit, committed text, or non-empty commit | `preeditEquals`, `commitEquals`, `commitNotEmpty` |
| Key was consumed | `handled` |
| Switch option, property, or engine status | `optionEquals`, `propertyEquals`, `statusEquals` |
| Schema wiring or absence | `fileContains`, `fileNotContains` |

`candidateContains` is an exact candidate match, not a substring match. Comment assertions are the only ones that inspect comments. `fileContains` paths are workspace-relative and must not contain `..`, hidden segments, generated directories (`build/`, `log/`, `userdb/`, `sync/`) or private metadata.

## Contract

- Root: `formatVersion` = `1`, `id`, `name`, `scope`, non-empty `cases`.
- `scope`: `profileId`, non-empty unique `schemaIds`; optional `focusedSchemaId` must be included in `schemaIds`.
- Case: unique `id`, `name`, `schemaId` in scope, optional `options` (boolean map) and `properties` (string map), non-empty `steps`.
- Step: `{ "type": "keySequence", "value": "...", "assertions": [...] }`; every case needs at least one step-level or case-level assertion.
- Unknown fields fail validation. Keep ids short and output within host limits.

## Example

```json
{"formatVersion":1,"id":"luna-nihao","name":"nihao has a candidate and commits","scope":{"profileId":"default","schemaIds":["luna_pinyin"]},"cases":[{"id":"nihao","name":"nihao produces and commits a candidate","schemaId":"luna_pinyin","steps":[{"type":"keySequence","value":"nihao","assertions":[{"type":"candidateContains","value":"你好"}]},{"type":"keySequence","value":"{space}","assertions":[{"type":"commitNotEmpty"}]}]}]}
```

## Repair rules

- Do not weaken assertions or change expected values to hide a regression. Change the suite only when the requested behavior changed, and rerun before/after with the same suite.
- If the baseline already fails for an unrelated reason, keep it classified as an existing failure, not a regression.
- If more context is required, return exactly one read/search request or one `intent:context` batch as described in the task prompt; never mix it with a suite.
