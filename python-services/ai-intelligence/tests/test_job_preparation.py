import json
import unittest
from dataclasses import replace
from pathlib import Path
from uuid import UUID, uuid4

from ai_intelligence.job_preparation import VerifiedProfile, VerifiedSkill, prepare_job_draft


FIXTURE = (Path(__file__).resolve().parents[3]
           / "backend/task-automation/src/test/resources/jobs/preparation-v1.json")


class JobPreparationTests(unittest.TestCase):
    def setUp(self):
        self.contract = json.loads(FIXTURE.read_text(encoding="utf-8"))
        self.request = self.contract["request"]
        self.owner = uuid4()
        java = VerifiedSkill("java", UUID(self.contract["evidenceBySkill"]["java"]))
        self.profile = VerifiedProfile(self.owner, UUID(self.request["profileId"]),
                                       UUID(self.contract["profileVersion"]), (java, VerifiedSkill("go", uuid4())))

    def prepare(self, **changes):
        def read(owner, profile_id):
            self.assertEqual((owner, profile_id), (self.owner, UUID(self.request["profileId"])))
            return self.profile

        return prepare_job_draft(self.owner, {**self.request, **changes}, read)

    def test_application_matches_shared_java_contract_and_discloses_only_relevant_evidence(self):
        self.assertEqual(self.contract, self.prepare())

    def test_networking_drafts_bind_recipient_and_do_not_invent_a_relationship(self):
        recipient = str(uuid4())
        for kind, wording in [("RECRUITER_MESSAGE", "hiring process"), ("REFERRAL_REQUEST", "referral")]:
            with self.subTest(kind=kind):
                draft = self.prepare(kind=kind, recipientId=recipient)
                self.assertEqual(draft["request"]["recipientId"], recipient)
                self.assertIn(wording, draft["body"])
                self.assertNotIn("python", draft["body"])

    def test_empty_requirements_and_unmatched_requirements_make_no_skill_claim(self):
        for required in ([], ["javascript"]):
            draft = self.prepare(requiredSkills=required)
            self.assertEqual((draft["evidenceBySkill"], draft["missingSkills"]), ({}, required))
            self.assertNotIn("skills include", draft["body"])

    def test_caller_cannot_inject_evidence_execution_or_a_different_destination(self):
        for changes in ({"verifiedSkills": ["python"]}, {"send": True}, {"schemaVersion": True},
                        {"revision": False}, {"revision": 2**53}, {"opportunityId": "invalid"},
                        {"recipientId": str(uuid4())}, {"kind": "SUBMIT"}, {"kind": "REFERRAL_REQUEST"},
                        {"requiredSkills": ["Java"]}, {"requiredSkills": ["java", "java"]},
                        {"requiredSkills": ["python", "java"]}, {"title": "Engineer\nNew claim"}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.prepare(**changes)

    def test_unavailable_wrong_owner_or_wrong_profile_fails_closed(self):
        original = self.profile
        for profile in (None, replace(original, owner=uuid4()), replace(original, profile_id=uuid4())):
            self.profile = profile
            with self.assertRaises(PermissionError):
                self.prepare()

    def test_ambiguous_evidence_fails_closed(self):
        self.profile = replace(self.profile, skills=self.profile.skills + (VerifiedSkill("java", uuid4()),))
        with self.assertRaises(ValueError):
            self.prepare()
