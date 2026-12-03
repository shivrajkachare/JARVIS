import unittest
from uuid import UUID

from desktop_automation.action_plans import prepare_action
from desktop_automation.application_launch import NOTEPAD_TARGET
from desktop_automation.file_operations import WORKSPACE_TARGET
from desktop_automation.screen_capture import PRIMARY_SCREEN_TARGET

EMPTY = "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a"
FOLDER = "ef091b2ecc0e7ad4e2376e823007aac75a07c88a80ac633f3e2ac1c738210951"
FILE = "9d6aba09de5bd183de027ccbd0365996a9f2f11ac60fe76c490fad82948e46d4"


class ActionPlanTests(unittest.TestCase):
    def plan(self, operation, target, digest, parameters):
        return prepare_action(operation=operation, target=target,
                              parameters_digest=digest, parameters=parameters)

    def test_shared_java_vectors(self):
        for operation, target, digest, parameters in (
            ("desktop.application.launch", NOTEPAD_TARGET, EMPTY, {}),
            ("desktop.screen.capture", PRIMARY_SCREEN_TARGET, EMPTY, {}),
            ("desktop.folder.create", WORKSPACE_TARGET, FOLDER, {"relativePath": "notes"}),
            ("desktop.file.create-empty", WORKSPACE_TARGET, FILE, {"relativePath": "notes/report.txt"}),
        ):
            with self.subTest(operation=operation):
                plan = self.plan(operation, target, digest, parameters)
                self.assertEqual((plan.operation, plan.target, plan.parameters_digest), (operation, target, digest))
                if parameters:
                    self.assertEqual(plan.relative_path, parameters["relativePath"])

    def test_modified_path_or_digest(self):
        for digest, path in ((FILE, "notes/other.txt"), (EMPTY, "notes/report.txt"), (FILE.upper(), "notes/report.txt")):
            with self.subTest(path=path, digest=digest):
                with self.assertRaises(ValueError):
                    self.plan("desktop.file.create-empty", WORKSPACE_TARGET, digest, {"relativePath": path})

    def test_invalid_paths(self):
        for path in ("../bad.txt", "C:/bad.txt", "con.txt", "notes\\bad.txt", "a/b/c/d/e.txt",
                     "a.txt:stream", "a//b.txt", "a.txt/", "A.txt", "a.exe"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.plan("desktop.file.create-empty", WORKSPACE_TARGET, FILE, {"relativePath": path})

    def test_extra_or_wrong_parameters(self):
        for operation, target, parameters in (
            ("desktop.application.launch", NOTEPAD_TARGET, {"path": "cmd.exe"}),
            ("desktop.screen.capture", PRIMARY_SCREEN_TARGET, {"upload": True}),
            ("desktop.file.create-empty", WORKSPACE_TARGET, {"relativePath": "notes/report.txt", "overwrite": True}),
            ("desktop.file.create-empty", WORKSPACE_TARGET, {"relativePath": 1}),
            ("desktop.file.create-empty", WORKSPACE_TARGET, {}),
        ):
            with self.subTest(operation=operation), self.assertRaises(ValueError):
                self.plan(operation, target, FILE, parameters)

    def test_wrong_targets_and_operations(self):
        for operation, target in (("desktop.application.launch", WORKSPACE_TARGET),
                                  ("desktop.file.delete", WORKSPACE_TARGET),
                                  ("desktop.fixture.record", UUID(int=1))):
            with self.subTest(operation=operation), self.assertRaises(ValueError):
                self.plan(operation, target, EMPTY, {})

    def test_invalid_types(self):
        for operation, target, parameters in ((None, NOTEPAD_TARGET, {}),
                                              ("desktop.application.launch", str(NOTEPAD_TARGET), {}),
                                              ("desktop.application.launch", NOTEPAD_TARGET, [])):
            with self.subTest(operation=operation), self.assertRaises(ValueError):
                self.plan(operation, target, EMPTY, parameters)
