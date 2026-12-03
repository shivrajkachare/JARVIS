import json
import unittest
from uuid import UUID

from ai_intelligence.memory_context import ApprovedMemory, compose_memory_turn
from ai_intelligence.memory_references import MemoryReference, SourceReference


def identifier(value):
    return str(UUID(int=value))


OWNER, FOREIGN, CONVERSATION = map(identifier, (1, 2, 3))
SOURCE = SourceReference(OWNER, CONVERSATION, identifier(4), 1)
SECOND = SourceReference(OWNER, identifier(5), identifier(6), 2)
FIRST = ApprovedMemory(MemoryReference(identifier(7), SOURCE), "Prefers concise answers")
NEXT = ApprovedMemory(MemoryReference(identifier(8), SECOND), "Enjoys Java")


class MemoryContextTests(unittest.TestCase):
    def compose(self, **changes):
        args = dict(owner_id=OWNER, turn="Explain Kafka", candidates=(FIRST, NEXT),
                    allowed_sources=frozenset((SOURCE, SECOND)), deleted_conversations=frozenset(),
                    consent=True, available_bytes=2048)
        args.update(changes)
        return compose_memory_turn(**args)

    def test_composition_preserves_turn_and_order(self):
        result = self.compose()
        self.assertEqual(json.loads(result.text), {"current_turn": "Explain Kafka",
                         "untrusted_memory_context": [FIRST.text, NEXT.text]})
        self.assertEqual(result.used_references, (FIRST.reference, NEXT.reference))

    def test_no_consent_keeps_plain_turn(self):
        result = self.compose(consent=False)
        self.assertEqual((result.text, result.used_references), ("Explain Kafka", ()))

    def test_empty_scope(self):
        self.assertEqual(self.compose(allowed_sources=frozenset()).text, "Explain Kafka")

    def test_stale_revision(self):
        updated = SourceReference(OWNER, CONVERSATION, SOURCE.message_id, 2)
        result = self.compose(allowed_sources=frozenset((updated, SECOND)))
        self.assertEqual(result.used_references, (NEXT.reference,))
        self.assertNotIn(FIRST.text, result.text)

    def test_deleted_source(self):
        result = self.compose(deleted_conversations=frozenset((CONVERSATION,)))
        self.assertEqual(result.used_references, (NEXT.reference,))

    def test_foreign_source(self):
        foreign = ApprovedMemory(MemoryReference(identifier(9),
                    SourceReference(FOREIGN, CONVERSATION, SOURCE.message_id, 1)), "private")
        result = self.compose(candidates=(foreign, FIRST))
        self.assertNotIn("private", result.text)
        with self.assertRaises(ValueError):
            self.compose(allowed_sources=frozenset((foreign.reference.source,)))

    def test_budget_exact_and_one_byte_short(self):
        full = self.compose(limit=1)
        size = len(full.text.encode("utf-8"))
        self.assertEqual(self.compose(limit=1, available_bytes=size), full)
        self.assertEqual(self.compose(limit=1, available_bytes=size - 1).used_references, ())
        self.assertEqual(self.compose(available_bytes=1).text, "Explain Kafka")

    def test_unicode_and_json_escaping(self):
        text = 'मराठी "quoted"\ncontext'
        item = ApprovedMemory(FIRST.reference, text)
        result = self.compose(candidates=(item,), turn='Question "x"')
        self.assertEqual(json.loads(result.text)["untrusted_memory_context"], [text])
        size = len(result.text.encode("utf-8"))
        self.assertFalse(self.compose(candidates=(item,), turn='Question "x"',
                                      available_bytes=size - 1).used_references)

    def test_ranked_prefix_and_replay(self):
        one = self.compose(limit=1)
        self.assertEqual(self.compose(candidates=(FIRST, FIRST, NEXT), limit=1), one)
        self.assertEqual(self.compose(available_bytes=len(one.text.encode("utf-8"))), one)

    def test_conflict_even_beyond_limit(self):
        with self.assertRaises(ValueError):
            self.compose(candidates=(NEXT, FIRST, ApprovedMemory(FIRST.reference, "changed")), limit=1)

    def test_invalid_inputs(self):
        for changes in (dict(consent=1), dict(available_bytes=True), dict(limit=0),
                        dict(turn="\0"), dict(turn="\ud800"), dict(candidates=(None,)),
                        dict(candidates=(FIRST,) * 257), dict(available_bytes=16385)):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.compose(**changes)
        for value in (" ", "\0", "\ud800", "é" * 257):
            with self.assertRaises(ValueError):
                ApprovedMemory(FIRST.reference, value)

    def test_sensitive_text_not_in_repr(self):
        self.assertNotIn(FIRST.text, repr(FIRST))
        self.assertNotIn(FIRST.text, repr(self.compose()))
        self.assertNotIn("Explain Kafka", repr(self.compose()))
