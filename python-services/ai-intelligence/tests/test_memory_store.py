import unittest
from contextlib import asynccontextmanager
from dataclasses import replace
from uuid import UUID

from ai_intelligence.memory_references import MemoryReference, SourceReference
from ai_intelligence.memory_store import MemoryConflict, PostgresMemoryReferences


def uid(n):
    return str(UUID(int=n))


class Cursor:
    def __init__(self, row=None, *, count=0, rows=()):
        self.row, self.rowcount, self.rows = row, count, rows

    async def fetchone(self):
        return self.row

    async def fetchall(self):
        return self.rows


class Connection:
    def __init__(self):
        self.steps, self.calls, self.events = [], [], []

    @asynccontextmanager
    async def connect(self):
        self.events.append("open")
        try:
            yield self
        finally:
            self.events.append("close")

    @asynccontextmanager
    async def transaction(self):
        self.events.append("begin")
        try:
            yield
        except BaseException:
            self.events.append("rollback")
            raise
        else:
            self.events.append("commit")

    async def execute(self, sql, params):
        assert self.events[-1] == "begin"
        self.calls.append((" ".join(sql.split()), params))
        expected, result = self.steps.pop(0)
        assert expected in self.calls[-1][0], self.calls[-1][0]
        if isinstance(result, Exception):
            raise result
        return result


class MemoryStoreTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.source = SourceReference(uid(1), uid(2), uid(3), 4)
        self.ref = MemoryReference(uid(5), self.source)
        self.scope = frozenset({self.source})
        self.db = Connection()
        self.store = PostgresMemoryReferences(self.db.connect)

    def lock(self, row=(None,)):
        self.db.steps += [
            ("INSERT INTO ai_intelligence.generation_conversation", Cursor()),
            ("FOR UPDATE", Cursor(row)),
        ]

    async def put(self, **kw):
        args = dict(owner_id=uid(1), reference=self.ref, allowed_sources=self.scope)
        args.update(kw)
        return await self.store.put(**args)

    async def read(self, **kw):
        args = dict(owner_id=uid(1), source=self.source, allowed_sources=self.scope)
        args.update(kw)
        return await self.store.list_for_source(**args)

    async def test_insert_uses_shared_lock_and_commits(self):
        self.lock()
        self.db.steps.append(("ON CONFLICT (memory_id) DO NOTHING", Cursor(count=1)))
        self.assertTrue(await self.put())
        self.assertEqual(self.db.calls[2][1], (UUID(uid(5)), UUID(uid(1)), UUID(uid(2)), UUID(uid(3)), 4))
        self.assertEqual(self.db.events, ["open", "begin", "commit", "close"])

    async def test_exact_replay(self):
        self.lock()
        self.db.steps.extend([("ON CONFLICT (memory_id)", Cursor()),
                              ("AND source_revision = %s", Cursor((1,)))])
        self.assertTrue(await self.put())

    async def test_conflict_rolls_back(self):
        self.lock()
        self.db.steps.extend([("ON CONFLICT (memory_id)", Cursor()),
                              ("AND source_revision = %s", Cursor())])
        with self.assertRaises(MemoryConflict):
            await self.put()
        self.assertIn("rollback", self.db.events)

    async def test_deleted_source_refused(self):
        self.lock(("invalidated",))
        self.assertFalse(await self.put())
        self.assertEqual(len(self.db.calls), 2)

    async def test_missing_barrier_refused(self):
        self.lock(None)
        self.assertFalse(await self.put())

    async def test_no_authority_no_database(self):
        self.assertFalse(await self.put(allowed_sources=frozenset()))
        self.assertEqual(await self.read(allowed_sources=frozenset()), ())
        self.assertFalse(await self.put(reference=replace(self.ref, source=replace(self.source, revision=3))))
        self.assertFalse(await self.put(reference=replace(self.ref, source=replace(self.source, owner_id=uid(9)))))
        self.assertEqual(self.db.events, [])

    async def test_invalid_scope_no_database(self):
        with self.assertRaises(ValueError):
            await self.put(allowed_sources=None)
        with self.assertRaises(ValueError):
            await self.read(allowed_sources=frozenset({replace(self.source, owner_id=uid(9))}))
        self.assertEqual(self.db.events, [])

    async def test_read_scoped_ordered_bounded_and_barrier_filtered(self):
        self.db.steps.append(("AND c.invalidated_at IS NULL ORDER BY r.memory_id LIMIT %s",
                              Cursor(rows=[(UUID(uid(5)),)])))
        self.assertEqual(await self.read(limit=1), (self.ref,))
        self.assertEqual(self.db.calls[0][1], (UUID(uid(1)), UUID(uid(2)), UUID(uid(3)), 4, 1))
        self.assertIn("r.owner_id = %s", self.db.calls[0][0])
        self.assertIn("r.message_id = %s AND r.source_revision = %s", self.db.calls[0][0])

    async def test_read_invalid_limit(self):
        for value in (0, True, 21):
            with self.assertRaises(ValueError):
                await self.read(limit=value)
        self.assertEqual(self.db.events, [])

    async def test_driver_failure_rolls_back(self):
        self.lock()
        self.db.steps.append(("INSERT INTO ai_intelligence.memory_reference", RuntimeError("fixture")))
        with self.assertRaises(RuntimeError):
            await self.put()
        self.assertIn("rollback", self.db.events)
