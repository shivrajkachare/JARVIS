import unittest
from dataclasses import replace
from uuid import UUID

from ai_intelligence.memory_references import (
    MAX_CANDIDATES, MAX_REVISION, MemoryReference, SourceReference, select_references,
)


def uid(number: int) -> str:
    return str(UUID(int=number))


class MemoryReferenceTests(unittest.TestCase):
    def setUp(self):
        self.source = SourceReference(uid(1), uid(2), uid(3), 2)
        self.memory = MemoryReference(uid(4), self.source)

    def select(self, **overrides):
        args = dict(owner_id=uid(1), candidates=(self.memory,),
                    allowed_sources=frozenset({self.source}),
                    deleted_conversations=frozenset())
        args.update(overrides)
        return select_references(**args)

    def test_allowed_reference(self):
        self.assertEqual(self.select(), (self.memory,))

    def test_empty_authority_denies(self):
        self.assertEqual(self.select(allowed_sources=frozenset()), ())

    def test_foreign_owner_denied(self):
        foreign = MemoryReference(uid(5), replace(self.source, owner_id=uid(6)))
        self.assertEqual(self.select(candidates=(foreign, self.memory)), (self.memory,))
        with self.assertRaises(ValueError):
            self.select(allowed_sources=frozenset({foreign.source}))

    def test_stale_revision_and_wrong_message_denied(self):
        stale = MemoryReference(uid(5), replace(self.source, revision=1))
        wrong = MemoryReference(uid(6), replace(self.source, message_id=uid(7)))
        self.assertEqual(self.select(candidates=(stale, wrong)), ())

    def test_deletion_overrides_allowed_source(self):
        self.assertEqual(self.select(deleted_conversations=frozenset({uid(2)})), ())

    def test_deduplication_order_and_limit(self):
        other = MemoryReference(uid(5), self.source)
        self.assertEqual(self.select(candidates=(other, other, self.memory), limit=2), (other, self.memory))
        self.assertEqual(self.select(candidates=(other, self.memory), limit=1), (other,))

    def test_conflicting_ids_rejected_even_beyond_limit(self):
        conflict = replace(self.memory, source=replace(self.source, revision=3))
        with self.assertRaises(ValueError):
            self.select(candidates=(self.memory, conflict), limit=1)

    def test_invalid_bounds(self):
        for limit in (0, 21, True):
            with self.subTest(limit=limit), self.assertRaises(ValueError):
                self.select(limit=limit)
        with self.assertRaises(ValueError):
            self.select(candidates=(self.memory,) * (MAX_CANDIDATES + 1))

    def test_invalid_identifiers_and_revisions(self):
        for revision in (0, -1, True, MAX_REVISION + 1):
            with self.subTest(revision=revision), self.assertRaises(ValueError):
                replace(self.source, revision=revision)
        with self.assertRaises(ValueError):
            replace(self.source, message_id="invalid")
        with self.assertRaises(ValueError):
            self.select(deleted_conversations=frozenset({"invalid"}))

    def test_malformed_candidates_or_missing_inputs(self):
        with self.assertRaises(ValueError):
            self.select(candidates=(None,))
        with self.assertRaises(ValueError):
            self.select(allowed_sources=None)
        with self.assertRaises(ValueError):
            self.select(deleted_conversations=None)
