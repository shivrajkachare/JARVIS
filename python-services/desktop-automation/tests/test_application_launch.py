from dataclasses import FrozenInstanceError
from hashlib import sha256
import unittest
from uuid import UUID

from desktop_automation.application_launch import (
    APPLICATION_LAUNCH_OPERATION, EMPTY_PARAMETERS_DIGEST, NOTEPAD_TARGET,
    plan_application_launch,
)


class ApplicationLaunchTests(unittest.TestCase):
    def plan(self, **changes):
        values = dict(operation=APPLICATION_LAUNCH_OPERATION,
                      target=NOTEPAD_TARGET,
                      parameters_digest=EMPTY_PARAMETERS_DIGEST)
        values.update(changes)
        return plan_application_launch(**values)

    def test_exact_notepad_plan(self):
        plan = self.plan()
        self.assertEqual(plan.application, "notepad.exe")
        self.assertEqual(plan.arguments, ())
        self.assertEqual(plan.operation, APPLICATION_LAUNCH_OPERATION)
        self.assertEqual(plan.target, NOTEPAD_TARGET)
        self.assertEqual(plan.parameters_digest, EMPTY_PARAMETERS_DIGEST)

    def test_empty_digest(self):
        self.assertEqual(EMPTY_PARAMETERS_DIGEST, sha256(b"{}").hexdigest())

    def test_other_operations(self):
        for value in ("desktop.fixture.record", "desktop.application.launch ",
                      "DESKTOP.APPLICATION.LAUNCH", "cmd.exe", "", None):
            with self.subTest(value=value), self.assertRaises(ValueError):
                self.plan(operation=value)

    def test_other_targets(self):
        for value in (UUID(int=0), UUID(int=1), UUID(int=3),
                      str(NOTEPAD_TARGET), "notepad.exe", None):
            with self.subTest(value=value), self.assertRaises(ValueError):
                self.plan(target=value)

    def test_nonempty_parameters(self):
        for payload in (b'{"args":["secret.txt"]}', b'{"path":"cmd.exe"}',
                        b'{"shell":true}', b'{ }', b'[]'):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                self.plan(parameters_digest=sha256(payload).hexdigest())

    def test_malformed_digest(self):
        for value in ("", "0" * 64, EMPTY_PARAMETERS_DIGEST.upper(),
                      EMPTY_PARAMETERS_DIGEST.encode(), None):
            with self.subTest(value=value), self.assertRaises(ValueError):
                self.plan(parameters_digest=value)

    def test_cannot_supply_path_or_arguments(self):
        for extra in ({"path": "cmd.exe"}, {"arguments": ("secret.txt",)},
                      {"shell": True}):
            with self.subTest(extra=extra), self.assertRaises(TypeError):
                self.plan(**extra)

    def test_immutable_plan(self):
        with self.assertRaises(FrozenInstanceError):
            self.plan().application = "cmd.exe"

    def test_repeat_is_pure(self):
        self.assertEqual(self.plan(), self.plan())


if __name__ == "__main__":
    unittest.main()
