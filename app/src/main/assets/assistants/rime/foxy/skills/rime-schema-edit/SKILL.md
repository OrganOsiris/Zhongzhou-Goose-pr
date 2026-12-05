---
name: rime-schema-edit
description: Propose the smallest reviewable patch to Rime user configuration in an isolated Foxy workspace.
---

# Rime schema edit

Return a minimal, reviewable patch for Foxy's isolated workspace. Foxy validates hashes, applies patches, runs tests and asks the user to review; you must not write files, run commands or edit production profiles.

## Workflow

1. Use the supplied facts, excerpts and reports. Read or search more context first when a required value is missing; never guess a hash or path.
2. Treat the workspace as the source of truth. References are generic and may use different defaults (for example a backtick reverse-lookup prefix); never copy a documentation default over the workspace's actual value.
3. Preserve every setting the request does not change: `reverse_lookup/prefix` and `suffix`, `speller/alphabet`, spelling algebra, translator options, switches, tags and existing custom entries. Keep comments, encoding and newline style.
4. `.dict.yaml` is a YAML header plus tab-separated body: never parse-dump it and never include dictionary bodies.
5. Prefer an existing `<schema>.custom.yaml` for schema options and `default.custom.yaml` only for global defaults. Use the patch syntax already present in the workspace; for list entries prefer `.../@next`, `.../@before` or `.../@after` instead of replacing the whole list.
6. Return exactly one JSON patch object, then stop. Foxy applies it and reruns the unchanged suite.

## Patch envelope

```json
{"workspaceRevision":3,"summary":"Enable the simplified candidate filter for this schema","files":[{"path":"luna_pinyin.custom.yaml","expectedSha256":"<current-file-sha256>","content":"patch:\n  switches/@next: { name: zh_simp, reset: 0, states: [Traditional, Simplified] }\n"}]}
```

- `expectedSha256: null` means "must not exist"; use it only for new files.
- `content: null` deletes a file and requires explicit user intent.
- Copy `expectedSha256` from the facts or a read result for the current revision. Include changed files only, never the suite or reference documents.
- Host revision/hash validation is authoritative; Foxy, not the model, chooses the apply target.

## More context and safety

If the excerpts are insufficient, return one of the read/search JSON requests described in the task prompt, not a patch. Search before reading whole files and read only the smallest relevant files or line ranges.

Never edit production profile files directly, remove an existing user patch just to make a test pass, or conceal a regression by changing assertions. Never include absolute paths, generated `build/`, logs, databases, sync state or secrets, and never emit shell, Lua or package-install scripts.
