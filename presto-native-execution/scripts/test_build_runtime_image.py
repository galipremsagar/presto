#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Run with python3 -m unittest discover -s scripts -p test_build_runtime_image.py."""

import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest

spec = importlib.util.spec_from_file_location(
    "build_runtime_image", Path(__file__).with_name("build-runtime-image.py"))
build_info = importlib.util.module_from_spec(spec)
spec.loader.exec_module(build_info)


class BuildInfoTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.repo = Path(self.temp.name)
        self.git("init", "-q")
        self.git("config", "user.name", "Build Info Test")
        self.git("config", "user.email", "test@example.invalid")
        (self.repo / "source").write_text("original\n")
        self.git("add", "source")
        self.git("commit", "-qm", "initial")

    def git(self, *args):
        return subprocess.check_output(
            ["git", "-C", str(self.repo), *args], text=True).strip()

    def test_commit_detached_head_and_dirty_changes(self):
        original = self.git("rev-parse", "HEAD")
        info = build_info.source_info(self.repo)
        self.assertEqual(info["commit"], original)
        self.assertFalse(info["dirty"])
        self.git("checkout", "--detach", "-q")
        self.assertIsNone(build_info.source_info(self.repo)["branch"])
        (self.repo / "source").write_text("modified\n")
        (self.repo / "extra").write_text("untracked\n")
        info = build_info.source_info(self.repo)
        self.assertEqual(info["commit"], original)
        self.assertTrue(info["dirty"])
        self.assertEqual(len(info["status"]), 2)

    def test_uninitialized_nested_checkout_is_rejected(self):
        nested = self.repo / "velox"
        nested.mkdir()
        with self.assertRaisesRegex(ValueError, "Not a Git checkout"):
            build_info.source_info(nested)

    def test_config_hash_changes_when_contents_change(self):
        config = self.repo / "etc" / "catalog"
        config.mkdir(parents=True)
        path = config / "hive.properties"
        path.write_text("connector.name=hive\n")
        before = build_info.file_hashes(self.repo / "etc")
        self.assertEqual(list(before), ["catalog/hive.properties"])
        path.write_text("connector.name=delta\n")
        self.assertNotEqual(before, build_info.file_hashes(self.repo / "etc"))


if __name__ == "__main__":
    unittest.main()
