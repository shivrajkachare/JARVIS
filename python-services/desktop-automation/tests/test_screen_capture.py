import unittest
from dataclasses import FrozenInstanceError
from hashlib import sha256
from uuid import UUID

from desktop_automation.screen_capture import (
    MAX_RGB_BYTES, PRIMARY_SCREEN_TARGET, SCREEN_CAPTURE_OPERATION,
    plan_screen_capture, validate_rgb_frame,
)


class ScreenCaptureTests(unittest.TestCase):
    def plan(self, **overrides):
        args = dict(operation=SCREEN_CAPTURE_OPERATION, target=PRIMARY_SCREEN_TARGET,
                    parameters_digest=sha256(b"{}").hexdigest())
        args.update(overrides)
        return plan_screen_capture(**args)

    def test_exact_plan(self):
        result = self.plan()
        self.assertEqual((result.max_width, result.max_height), (1920, 1080))
        self.assertEqual(result.max_rgb_bytes, 6220800)
        self.assertEqual(result.target, PRIMARY_SCREEN_TARGET)

    def test_repeat_and_immutability(self):
        result = self.plan()
        self.assertEqual(result, self.plan())
        with self.assertRaises(FrozenInstanceError):
            result.max_width = 1

    def test_operation_rejected(self):
        for operation in ("desktop.screen.stream", "desktop.keyboard.type", "", None):
            with self.subTest(operation=operation), self.assertRaises(ValueError):
                self.plan(operation=operation)

    def test_target_rejected(self):
        for target in (UUID(int=1), str(PRIMARY_SCREEN_TARGET), None):
            with self.subTest(target=target), self.assertRaises(ValueError):
                self.plan(target=target)

    def test_parameter_rejected(self):
        for digest in ("", "0" * 64, sha256(b'{"monitor":2}').hexdigest()):
            with self.subTest(digest=digest), self.assertRaises(ValueError):
                self.plan(parameters_digest=digest)
        with self.assertRaises(TypeError):
            self.plan(monitor=2)

    def test_valid_frame(self):
        self.assertIsNone(validate_rgb_frame(width=2, height=3, pixels=bytes(18)))

    def test_maximum_frame(self):
        self.assertIsNone(validate_rgb_frame(width=1920, height=1080,
                                             pixels=bytes(MAX_RGB_BYTES)))

    def test_invalid_dimensions(self):
        for width, height in ((0, 1), (1, 0), (-1, 1), (1921, 1), (1, 1081),
                              (True, 1), (1, 1.0), ("1", 1)):
            with self.subTest(width=width, height=height), self.assertRaises(ValueError):
                validate_rgb_frame(width=width, height=height, pixels=b"")

    def test_invalid_pixel_buffer(self):
        for pixels in (b"", b"12", b"1234", bytearray(3), "123", None):
            with self.subTest(pixels=pixels), self.assertRaises(ValueError):
                validate_rgb_frame(width=1, height=1, pixels=pixels)
