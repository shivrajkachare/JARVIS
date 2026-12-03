import json
import unittest
from dataclasses import replace
from pathlib import Path
from uuid import UUID, uuid4

from ai_intelligence.job_preparation import VerifiedProfile, VerifiedSkill, prepare_job_draft


class JobMatchingTests(unittest.TestCase):
    def setUp(self):
        path = Path(__file__).resolve().parents[3] / "backend/task-automation/src/test/resources/jobs/preparation-v2.json"
        self.expected = json.loads(path.read_text(encoding="utf-8"))
        self.request = self.expected["request"]
        self.owner = uuid4()
        evidence = self.expected["resumeSuggestions"]
        self.profile = VerifiedProfile(self.owner, UUID(self.request["context"]["profileId"]),
                                       UUID(self.expected["profileVersion"]),
                                       tuple(VerifiedSkill(s["skill"], UUID(s["evidenceId"])) for s in evidence),
                                       18, UUID(self.expected["experienceEvidence"]))

    def run_draft(self, **options):
        return prepare_job_draft(self.owner, {**self.request, **options}, lambda owner, profile: self.profile)

    def test_shared_contract_and_truthful_tailoring(self):
        self.assertEqual(self.expected, self.run_draft())

    def test_experience_missing_below_equal_and_not_requested(self):
        self.assertEqual("MEETS_REQUIREMENT", self.run_draft(minimumMonths=18)["experienceStatus"])
        hidden = self.run_draft(minimumMonths=None)
        self.assertIsNone(hidden["experienceEvidence"])
        self.assertIsNone(hidden["verifiedMonths"])
        self.profile = replace(self.profile, verified_months=None, experience_evidence=None)
        self.assertEqual("MISSING_EVIDENCE", self.run_draft()["experienceStatus"])

    def test_refuses_unverified_experience_owner_and_malformed_requirements(self):
        for patch in ({"minimumMonths": True}, {"preferredSkills": ["java"]}, {"minimumMonths": -1},
                      {"preferredSkills": ["go", "go"]}, {"submit": True}):
            with self.subTest(patch=patch), self.assertRaises(ValueError):
                self.run_draft(**patch)
        self.profile = replace(self.profile, experience_evidence=None)
        with self.assertRaises(ValueError):
            self.run_draft()
        self.profile = replace(self.profile, owner=uuid4())
        with self.assertRaises(PermissionError):
            self.run_draft()

    def test_outreach_and_referral_match_their_destinations(self):
        for kind, phrase in (("RECRUITER_MESSAGE", "hiring process"), ("REFERRAL_REQUEST", "referral")):
            context = {**self.request["context"], "kind": kind, "recipientId": str(uuid4())}
            result = self.run_draft(context=context)
            self.assertEqual(context, result["request"]["context"])
            self.assertIn(phrase, result["body"])
            self.assertNotIn("python", result["body"])
