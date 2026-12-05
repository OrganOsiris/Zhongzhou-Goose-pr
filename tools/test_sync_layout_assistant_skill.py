"""Regress canonical layout skill hashes using isolated source/bundle fixtures."""
from __future__ import annotations

from contextlib import redirect_stdout
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location(
    "layout_skill_sync", Path(__file__).with_name("sync-layout-assistant-skill.py")
)
SYNC = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SYNC)


class LayoutAssistantSkillSyncTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.source = Path(self.temp.name) / "source"
        self.bundle = Path(self.temp.name) / "bundle"
        self.content = {
            "SKILL.md": "# Layout skill\n布局语法\n".encode("utf-8"),
            "references/actions.md": b"# Actions\nUse explicit targets.\n",
            "references/format.md": b"# Format\nKeep unknown fields.\n",
            "references/keys.md": b"# Keys\nKeep key identifiers.\n",
            "examples/minimal.json": b'{\n  "rows": []\n}\n',
        }
        for name, data in self.content.items():
            self.put(self.source, name, data)
            self.put(self.bundle, name, data)
        # Compute expected hashes independently of the implementation. These are
        # the existing version-1 manifest hashes for the canonical LF fixture.
        self.manifest = {
            "version": 1,
            "skill": "zhongzhou-goose-layout",
            "files": {
                name: hashlib.sha256(data).hexdigest()
                for name, data in self.content.items()
            },
        }
        self.manifest_bytes = (json.dumps(self.manifest, indent=2) + "\n").encode("utf-8")
        self.put(self.bundle, SYNC.MANIFEST, self.manifest_bytes)

    def put(self, root: Path, name: str, data: bytes):
        target = root / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)

    def run_sync(self, *args: str) -> tuple[int, str]:
        output = io.StringIO()
        with patch.object(SYNC, "BUNDLE", self.bundle), patch(
            "sys.argv", ["sync-layout-assistant-skill.py", *args]
        ), redirect_stdout(output):
            result = SYNC.main()
        return result, output.getvalue()

    def test_crlf_checkout_matches_existing_lf_manifest_without_writes(self):
        for name, data in self.content.items():
            self.put(self.bundle, name, data.replace(b"\n", b"\r\n"))
        self.put(self.bundle, SYNC.MANIFEST, self.manifest_bytes.replace(b"\n", b"\r\n"))
        before = {
            name: (self.bundle / name).read_bytes()
            for name in (*self.content, SYNC.MANIFEST)
        }

        result, output = self.run_sync("--check")

        self.assertEqual(0, result, output)
        for name, data in before.items():
            self.assertEqual(data, (self.bundle / name).read_bytes(), name)

    def test_source_check_accepts_crlf_and_mixed_line_endings(self):
        for name, data in self.content.items():
            self.put(self.source, name, data.replace(b"\n", b"\r\n"))
            self.put(self.bundle, name, data.replace(b"\n", b"\r\n", 1))

        result, output = self.run_sync("--check", "--source", str(self.source))

        self.assertEqual(0, result, output)

    def test_sync_writes_lf_bundle_manifest_and_canonical_hashes(self):
        for name, data in self.content.items():
            self.put(self.source, name, data.replace(b"\n", b"\r\n"))
            self.put(self.bundle, name, data.replace(b"\n", b"\r\n"))
        self.put(self.bundle, SYNC.MANIFEST, self.manifest_bytes.replace(b"\n", b"\r\n"))

        result, output = self.run_sync("--source", str(self.source))

        self.assertEqual(0, result, output)
        for name, data in self.content.items():
            self.assertEqual(data, (self.bundle / name).read_bytes(), name)
            self.assertEqual(
                data.replace(b"\n", b"\r\n"), (self.source / name).read_bytes(), name
            )
        manifest_bytes = (self.bundle / SYNC.MANIFEST).read_bytes()
        self.assertNotIn(b"\r", manifest_bytes)
        self.assertEqual(self.manifest, json.loads(manifest_bytes))
        result, output = self.run_sync("--check", "--source", str(self.source))
        self.assertEqual(0, result, output)
        result, output = self.run_sync("--source", str(self.source))
        self.assertEqual(0, result, output)
        self.assertEqual(manifest_bytes, (self.bundle / SYNC.MANIFEST).read_bytes())

    def test_check_rejects_real_bundle_content_drift_with_crlf(self):
        self.put(
            self.bundle, "references/actions.md",
            self.content["references/actions.md"].replace(b"explicit", b"implicit").replace(
                b"\n", b"\r\n"
            ),
        )

        result, output = self.run_sync("--check")

        self.assertEqual(1, result)
        self.assertIn("Bundled skill drift: references/actions.md", output)

    def test_check_rejects_real_source_content_drift_with_crlf(self):
        self.put(
            self.source, "references/actions.md",
            self.content["references/actions.md"].replace(b"explicit", b"implicit").replace(
                b"\n", b"\r\n"
            ),
        )

        result, output = self.run_sync("--check", "--source", str(self.source))

        self.assertEqual(1, result)
        self.assertIn("Source skill drift: references/actions.md", output)

    def test_check_keeps_whitespace_final_newline_bom_and_bare_cr_significant(self):
        original = self.content["SKILL.md"]
        variants = {
            "space": original.replace(b"skill", b"skill "),
            "missing_final_newline": original[:-1],
            "extra_final_newline": original + b"\n",
            "utf8_bom": b"\xef\xbb\xbf" + original,
            "bare_cr": original.replace(b"\n", b"\r", 1),
            "cr_before_crlf": original.replace(b"\n", b"\r\r\n", 1),
        }
        for root, message in ((self.bundle, "Bundled"), (self.source, "Source")):
            for label, data in variants.items():
                with self.subTest(location=message, change=label):
                    self.put(root, "SKILL.md", data)
                    result, output = self.run_sync("--check", "--source", str(self.source))
                    self.assertEqual(1, result)
                    self.assertIn(f"{message} skill drift: SKILL.md", output)
                    self.put(root, "SKILL.md", original)

    def bundle_snapshot(self) -> dict[str, bytes]:
        return {
            path.relative_to(self.bundle).as_posix(): path.read_bytes()
            for path in self.bundle.rglob("*") if path.is_file()
        }

    def test_check_without_source_rejects_unlisted_files_recursively(self):
        for name in (
            "notes.txt", "references/local.md", "examples/nested/old.json",
            "examples/system.md", "examples/skill-manifest.json", ".local-cache",
        ):
            with self.subTest(name=name):
                self.put(self.bundle, name, b"Unlisted local content\n")
                before = self.bundle_snapshot()

                result, output = self.run_sync("--check")

                self.assertEqual(1, result, output)
                self.assertIn(name, output)
                self.assertEqual(before, self.bundle_snapshot())
                (self.bundle / name).unlink()

    def test_check_without_source_rejects_missing_listed_file(self):
        (self.bundle / "examples/minimal.json").unlink()
        before = self.bundle_snapshot()

        result, output = self.run_sync("--check")

        self.assertEqual(1, result, output)
        self.assertIn("examples/minimal.json", output)
        self.assertEqual(before, self.bundle_snapshot())

    def test_check_without_source_rejects_old_file_removed_from_manifest(self):
        del self.manifest["files"]["examples/minimal.json"]
        self.put(
            self.bundle, SYNC.MANIFEST, json.dumps(self.manifest).encode("utf-8")
        )
        before = self.bundle_snapshot()

        result, output = self.run_sync("--check")

        self.assertEqual(1, result, output)
        self.assertIn("examples/minimal.json", output)
        self.assertEqual(before, self.bundle_snapshot())

    def test_update_rejects_deleted_source_file_before_any_writes(self):
        (self.source / "examples/minimal.json").unlink()
        self.put(self.source, "SKILL.md", b"# Pending content update\n")
        self.put(self.bundle, "system.md", b"Protected host prompt\r\n")
        before = self.bundle_snapshot()

        result, output = self.run_sync("--source", str(self.source))

        self.assertEqual(1, result, output)
        self.assertIn("examples/minimal.json", output)
        self.assertEqual(before, self.bundle_snapshot())

    def test_update_rejects_renamed_source_file_before_any_writes(self):
        original = self.source / "examples/minimal.json"
        original.rename(self.source / "examples/renamed.json")
        self.put(self.source, "SKILL.md", b"# Pending content update\n")
        before = self.bundle_snapshot()

        result, output = self.run_sync("--source", str(self.source))

        self.assertEqual(1, result, output)
        self.assertIn("examples/minimal.json", output)
        self.assertEqual(before, self.bundle_snapshot())
        self.assertFalse((self.bundle / "examples/renamed.json").exists())

    def test_update_rejects_all_unknown_files_before_any_writes(self):
        names = ("local.bin", "references/notes.md", "examples/nested/old.json")
        for name in names:
            self.put(self.bundle, name, b"Do not remove\n")
        self.put(self.source, "SKILL.md", b"# Pending content update\n")
        before = self.bundle_snapshot()

        result, output = self.run_sync("--source", str(self.source))

        self.assertEqual(1, result, output)
        for name in names:
            self.assertIn(name, output)
        self.assertEqual(before, self.bundle_snapshot())

    def test_update_allows_new_files_and_preserves_host_prompt(self):
        self.put(self.source, "examples/new.json", b'{"rows": []}\r\n')
        self.put(self.bundle, "system.md", b"Protected host prompt\r\n")

        result, output = self.run_sync("--source", str(self.source))

        self.assertEqual(0, result, output)
        self.assertEqual(b'{"rows": []}\n', (self.bundle / "examples/new.json").read_bytes())
        self.assertEqual(b"Protected host prompt\r\n", (self.bundle / "system.md").read_bytes())
        result, output = self.run_sync("--check")
        self.assertEqual(0, result, output)
        result, output = self.run_sync("--check", "--source", str(self.source))
        self.assertEqual(0, result, output)

    def test_update_creates_fresh_bundle(self):
        self.bundle = Path(self.temp.name) / "fresh-bundle"

        result, output = self.run_sync("--source", str(self.source))

        self.assertEqual(0, result, output)
        for name, data in self.content.items():
            self.assertEqual(data, (self.bundle / name).read_bytes(), name)
        self.assertEqual(self.manifest, json.loads((self.bundle / SYNC.MANIFEST).read_bytes()))
        result, output = self.run_sync("--check")
        self.assertEqual(0, result, output)

    def test_sync_rejects_ambiguous_cr_sequences_before_writes(self):
        before = (self.bundle / "SKILL.md").read_bytes()
        self.put(self.source, "SKILL.md", before.replace(b"\n", b"\r\r\n", 1))

        result, output = self.run_sync("--source", str(self.source))

        self.assertEqual(1, result)
        self.assertIn("Ambiguous bare CR before CRLF: SKILL.md", output)
        self.assertEqual(before, (self.bundle / "SKILL.md").read_bytes())
        self.assertEqual(self.manifest_bytes, (self.bundle / SYNC.MANIFEST).read_bytes())

    def test_invalid_utf8_is_rejected_before_sync_writes(self):
        before = (self.bundle / "SKILL.md").read_bytes()
        self.put(self.source, "SKILL.md", b"\xff\r\n")

        result, output = self.run_sync("--source", str(self.source))

        self.assertEqual(1, result)
        self.assertIn("FAIL:", output)
        self.assertEqual(before, (self.bundle / "SKILL.md").read_bytes())
        self.assertEqual(self.manifest_bytes, (self.bundle / SYNC.MANIFEST).read_bytes())


if __name__ == "__main__":
    unittest.main()
