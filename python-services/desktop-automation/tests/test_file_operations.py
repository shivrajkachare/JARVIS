from dataclasses import FrozenInstanceError
from hashlib import sha256
import unittest
from uuid import UUID

from desktop_automation.file_operations import (
    CREATE_EMPTY_TEXT_FILE, CREATE_FOLDER, WORKSPACE_TARGET,
    file_parameters_digest, plan_file_operation,
)


class FileOperationTests(unittest.TestCase):
    def plan(self, operation=CREATE_FOLDER, path="notes", **changes):
        values = dict(operation=operation, target=WORKSPACE_TARGET,
                      relative_path=path, parameters_digest=file_parameters_digest(
                          operation=operation, relative_path=path))
        values.update(changes)
        return plan_file_operation(**values)

    def test_folder(self):
        plan = self.plan(path="notes/project_1")
        self.assertEqual(plan.relative_path, "notes/project_1")
        self.assertEqual(plan.target, WORKSPACE_TARGET)
        self.assertEqual(plan.operation, CREATE_FOLDER)

    def test_empty_text_file(self):
        plan = self.plan(CREATE_EMPTY_TEXT_FILE, "notes/report-1.txt")
        self.assertEqual(plan.relative_path, "notes/report-1.txt")
        self.assertEqual(plan.operation, CREATE_EMPTY_TEXT_FILE)

    def test_canonical_digest(self):
        self.assertEqual(self.plan().parameters_digest,
                         sha256(b'{"relativePath":"notes"}').hexdigest())

    def test_digest_binds_path(self):
        with self.assertRaises(ValueError):
            self.plan(path="other", parameters_digest=self.plan().parameters_digest)
        for bad in (None, "", "0" * 64, self.plan().parameters_digest.upper()):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.plan(parameters_digest=bad)

    def test_target_binding(self):
        for bad in (UUID(int=1), str(WORKSPACE_TARGET), None):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.plan(target=bad)

    def test_unsupported_operations(self):
        for bad in ("desktop.file.delete", "desktop.file.copy", "desktop.file.write", "", None):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.plan(operation=bad)

    def test_reject_escape_and_alias_paths(self):
        paths = ("../notes", "notes/../other", "./notes", "/notes", "c:/notes",
                 "c:notes", r"notes\other", r"\\server\share", "notes//other",
                 "notes/", "notes:stream", "notes.", "notes ", "NOTES", "n\u00f6tes",
                 "notes~1", "notes\x00", "notes\n", "", None)
        for path in paths:
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.plan(path=path)

    def test_reserved_names(self):
        for name in ("con", "prn", "aux", "nul", "com1", "lpt9", "com0", "lpt0"):
            with self.subTest(name=name):
                with self.assertRaises(ValueError):
                    self.plan(path="notes/" + name)
                with self.assertRaises(ValueError):
                    self.plan(CREATE_EMPTY_TEXT_FILE, name + ".txt")

    def test_extension_and_depth_limits(self):
        for path in ("notes", "notes.exe", "notes.txt.exe", "notes.txt.txt", "a.b/c.txt"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.plan(CREATE_EMPTY_TEXT_FILE, path)
        for path in ("notes.txt", "a/b/c/d/e", "a" * 33):
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.plan(path=path)
        longest = "/".join(["a" * 32] * 4) + ".txt"
        self.assertEqual(len(longest), 135)
        self.assertEqual(self.plan(CREATE_EMPTY_TEXT_FILE, longest).relative_path, longest)

    def test_pure_immutable_and_no_extra_arguments(self):
        self.assertEqual(self.plan(), self.plan())
        with self.assertRaises(FrozenInstanceError):
            self.plan().relative_path = "other"
        for change in ({"content": "data"}, {"overwrite": True}, {"root": "c:/"}):
            with self.subTest(change=change), self.assertRaises(TypeError):
                self.plan(**change)


if __name__ == "__main__":
    unittest.main()
