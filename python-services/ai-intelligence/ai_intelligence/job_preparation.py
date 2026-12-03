"""Offline job preparation v1. The caller supplies the verified owner and a private profile reader."""

import re
import unicodedata
from collections.abc import Callable
from dataclasses import dataclass, field
from uuid import UUID


@dataclass(frozen=True)
class VerifiedSkill:
    """A skill confirmed by the private profile source, with a reference to its evidence."""

    skill: str
    evidence_id: UUID


@dataclass(frozen=True)
class VerifiedProfile:
    owner: UUID
    profile_id: UUID
    version: UUID
    skills: tuple[VerifiedSkill, ...] = field(repr=False)


_FIELDS = {"schemaVersion", "opportunityId", "revision", "profileId", "kind", "recipientId",
           "employer", "title", "requiredSkills"}
_KINDS = ("APPLICATION", "RECRUITER_MESSAGE", "REFERRAL_REQUEST")
_SKILL = re.compile(r"[a-z0-9][a-z0-9 .+#/-]{0,47}")


def _uuid(value: object) -> UUID:
    if type(value) is not str:
        raise ValueError("Invalid reference")
    parsed = UUID(value)
    if str(parsed) != value:
        raise ValueError("Invalid reference")
    return parsed


def _label(value: object) -> str:
    if (type(value) is not str or not value or len(value) > 160 or value != value.strip()
            or "  " in value or any(unicodedata.category(c) in {"Cc", "Cf", "Cs", "Zl", "Zp"}
                                    or c.isspace() and c != " " for c in value)
            or len(value.encode("utf-16-le")) > 320):
        raise ValueError("Invalid listing label")
    return value


def _skill(value: object) -> str:
    if not isinstance(value, str) or not _SKILL.fullmatch(value) or value != value.strip() or "  " in value:
        raise ValueError("Invalid skill")
    return value


def prepare_job_draft(owner: UUID, request: dict,
                      read_verified: Callable[[UUID, UUID], VerifiedProfile | None]) -> dict:
    """Prepare private review text and a skill coverage breakdown using confirmed skills only."""
    if not isinstance(owner, UUID):
        raise PermissionError("Verified owner required")
    if (type(request) is not dict or request.keys() != _FIELDS or type(request["schemaVersion"]) is not int
            or request["schemaVersion"] != 1 or type(request["revision"]) is not int
            or not 1 <= request["revision"] <= 2**53 - 1):
        raise ValueError("Invalid job preparation request")
    _uuid(request["opportunityId"])
    profile_id = _uuid(request["profileId"])
    kind = request["kind"]
    if kind not in _KINDS or (kind == "APPLICATION") != (request["recipientId"] is None):
        raise ValueError("Invalid draft destination")
    if request["recipientId"] is not None:
        _uuid(request["recipientId"])
    company = _label(request["employer"])
    title = _label(request["title"])
    skills = request["requiredSkills"]
    if type(skills) is not list or len(skills) > 40 or skills != sorted({_skill(s) for s in skills}):
        raise ValueError("Expected sorted distinct required skills")

    profile = read_verified(owner, profile_id)
    if (not isinstance(profile, VerifiedProfile) or profile.owner != owner or profile.profile_id != profile_id
            or not isinstance(profile.version, UUID)):
        raise PermissionError("Verified profile unavailable")
    confirmed = {}
    for fact in profile.skills:
        key = _skill(fact.skill)
        if key in confirmed or not isinstance(fact.evidence_id, UUID):
            raise ValueError("Invalid verified profile evidence")
        confirmed[key] = str(fact.evidence_id)
    matched = {skill: confirmed[skill] for skill in skills if skill in confirmed}
    missing = [skill for skill in skills if skill not in confirmed]
    role = f"the {title} role at {company}"
    opening = {
        "APPLICATION": f"I would like to apply for {role}.",
        "RECRUITER_MESSAGE": f"I am interested in {role}. Could you share more about the hiring process?",
        "REFERRAL_REQUEST": f"Would you be comfortable considering a referral for {role}?",
    }[kind]
    facts = f" My relevant skills include {', '.join(matched)}." if matched else ""
    return {"request": {**request, "requiredSkills": list(skills)}, "profileVersion": str(profile.version),
            "evidenceBySkill": matched, "missingSkills": missing, "body": opening + facts}
