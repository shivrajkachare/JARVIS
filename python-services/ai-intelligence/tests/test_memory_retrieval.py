import unittest
from uuid import UUID

from ai_intelligence.memory_references import MemoryReference, SourceReference
from ai_intelligence.memory_retrieval import Embedding, EmbeddedReference, rank_references


def uid(n):
    return str(UUID(int=n))


OWNER = uid(1)
MODEL = "fixture-v1"


def item(n, values=(1.0, 0.0), *, owner=OWNER, revision=1, model=MODEL):
    return EmbeddedReference(MemoryReference(uid(n+100), SourceReference(
        owner, uid(n+200), uid(n+300), revision)), Embedding(model, values))


def rank(items, **kwargs):
    inputs = dict(owner_id=OWNER, query=Embedding(MODEL, (1, 0)), candidates=tuple(items),
                  allowed_sources=frozenset(i.reference.source for i in items
                                            if i.reference.source.owner_id == OWNER),
                  deleted_conversations=frozenset())
    inputs.update(kwargs)
    return rank_references(**inputs)


class MemoryRetrievalTests(unittest.TestCase):
    def test_similarity_and_order(self):
        a, b, c = item(1, (1, 1)), item(2), item(3, (-1, 0))
        result = rank([a, b, c], minimum_score=-1)
        self.assertEqual([r.reference for r in result], [b.reference, a.reference, c.reference])
        self.assertAlmostEqual(result[1].score, 2**-0.5)

    def test_threshold_and_limit(self):
        a, b, c = item(1), item(2, (1, 1)), item(3, (0, 1))
        self.assertEqual(len(rank([a, b, c], minimum_score=0.5)), 2)
        self.assertEqual(len(rank([a, b, c], limit=1)), 1)

    def test_owner_and_deleted_source(self):
        a, b, c = item(1), item(2, owner=uid(2)), item(3)
        self.assertEqual([r.reference for r in rank([a,b,c], deleted_conversations=
            frozenset({c.reference.source.conversation_id}))], [a.reference])

    def test_stale_revision_and_empty_scope(self):
        a = item(1)
        self.assertEqual(rank([a], allowed_sources=frozenset({item(1, revision=2).reference.source})), ())
        self.assertEqual(rank([a], allowed_sources=frozenset()), ())

    def test_best_candidate_after_twentieth(self):
        entries = [item(n, (0,1)) for n in range(1, 31)] + [item(31)]
        self.assertEqual(rank(entries, limit=1)[0].reference, entries[-1].reference)

    def test_ties_and_replay(self):
        a,b = item(1),item(2)
        self.assertEqual([r.reference for r in rank([b,a,b])], [a.reference,b.reference])

    def test_conflicting_duplicate(self):
        with self.assertRaises(ValueError):
            rank([item(1), item(1, (0,1))])

    def test_incompatible_model_or_dimension(self):
        for entry in (item(1, model="other"), item(1, (1,0,0))):
            with self.assertRaises(ValueError):
                rank([entry])
        self.assertEqual(rank([item(1, model="other", owner=uid(2))]), ())

    def test_invalid_vectors(self):
        for values in ((), (0,0), (True,), (float('nan'),), (float('inf'),),
                       (10**1000,), (1,)*2049, [1]):
            with self.subTest(kind=type(values).__name__), self.assertRaises(ValueError):
                Embedding(MODEL, values)
        with self.assertRaises(ValueError):
            Embedding("bad model", (1,))

    def test_subnormal_coordinates(self):
        a = item(1, (5e-324, 0))
        self.assertEqual(rank([a])[0].score, 1)

    def test_bounds_and_invalid_authority(self):
        a = item(1)
        for kwargs in (dict(limit=True), dict(limit=21), dict(minimum_score=float('nan')),
                       dict(minimum_score=2), dict(allowed_sources=frozenset({item(2, owner=uid(2)).reference.source})),
                       dict(deleted_conversations=frozenset({'bad'}))):
            with self.assertRaises(ValueError):
                rank([a], **kwargs)
        with self.assertRaises(ValueError):
            rank([a]*257)

    def test_no_vector_in_result_repr(self):
        a = item(1, (0.123456789, 1))
        self.assertNotIn('0.123456789', repr(a))
        self.assertFalse(hasattr(rank([a])[0], 'embedding'))
