import json
import unittest
from datetime import date
from pathlib import Path
from uuid import UUID, uuid4
from ai_intelligence.daily_jobs import rank_applications, profile_wording_plan
from ai_intelligence.job_preparation import VerifiedProfile, VerifiedSkill

class DailyJobsTests(unittest.TestCase):
    def setUp(self):
        root = Path(__file__).resolve().parents[3]
        self.fixture = json.loads((root / 'backend/task-automation/src/test/resources/jobs/preparation-v2.json').read_text(encoding='utf-8'))
        self.owner = uuid4()
        self.profile_id = UUID(self.fixture['request']['context']['profileId'])
        self.profile = VerifiedProfile(self.owner, self.profile_id, uuid4(), (VerifiedSkill('java', uuid4()),))

    def read(self, owner, profile):
        return self.profile

    def request(self, title, skills):
        base = self.fixture['request']
        return {**base, 'context': {**base['context'], 'opportunityId': str(uuid4()), 'title': title, 'requiredSkills': skills}, 'preferredSkills': [], 'minimumMonths': None}

    def test_roles_include_no_skill_match_and_case_variants(self):
        inputs = [self.request('BACKEND DEVELOPER', ['python']), self.request('Java Developer', []), self.request('Other', ['java'])]
        result = rank_applications(self.owner, inputs, self.read)
        self.assertEqual([inputs[1], inputs[0]], [item['request'] for item in result])
        self.assertNotIn('python', result[1]['body'])

    def test_skill_and_combined_priorities(self):
        inputs = [self.request('Backend Developer', []), self.request('Other', ['java'])]
        self.assertEqual(inputs[1], rank_applications(self.owner, inputs, self.read, mode='SKILL')[0]['request'])
        self.assertEqual(inputs[0], rank_applications(self.owner, inputs, self.read, mode='COMBINED')[0]['request'])

    def test_custom_roles_and_duplicate_rejection(self):
        request = self.request('Engineer', [])
        result = rank_applications(self.owner, [request], self.read, groups={'Engineer': {}})
        self.assertEqual(request, result[0]['request'])
        with self.assertRaises(ValueError):
            rank_applications(self.owner, [request, request], self.read)
        with self.assertRaises(ValueError):
            rank_applications(self.owner, [request], self.read, groups={'Engineer': {'Other': True}})

    def test_wording_plan_bound_to_date_version_and_owner(self):
        day = date(2026, 12, 3)
        plan = profile_wording_plan(self.owner, self.profile_id, day, self.read)
        self.assertEqual(plan, profile_wording_plan(self.owner, self.profile_id, day, self.read))
        self.assertEqual(str(self.profile.version), plan['profileVersion'])
        self.assertNotEqual(plan['variant'], profile_wording_plan(self.owner, self.profile_id, date(2026, 12, 4), self.read)['variant'])
        with self.assertRaises(PermissionError):
            profile_wording_plan(uuid4(), self.profile_id, day, self.read)
        with self.assertRaises(PermissionError):
            profile_wording_plan(self.owner, self.profile_id, day, lambda *_: object())
