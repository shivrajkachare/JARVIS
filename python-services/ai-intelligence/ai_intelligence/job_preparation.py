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
    verified_months: int | None = None
    experience_evidence: UUID | None = field(default=None, repr=False)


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


def _prepare_context(owner: UUID, request: dict,
                     read_verified: Callable[[UUID, UUID], VerifiedProfile | None]) -> tuple:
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
    draft = {"request": {**request, "requiredSkills": list(skills)}, "profileVersion": str(profile.version),
             "evidenceBySkill": matched, "missingSkills": missing, "body": opening + facts}
    return draft, profile, confirmed


def _months(value: object) -> None:
    if value is not None and (type(value) is not int or not 0 <= value <= 960):
        raise ValueError("Invalid experience duration")


def prepare_job_draft(owner: UUID, request: dict,
                      read_verified: Callable[[UUID, UUID], VerifiedProfile | None]) -> dict:
    if type(request) is not dict or type(request.get("schemaVersion")) is not int:
        raise ValueError("Invalid request version")
    if request["schemaVersion"] == 1:
        return _prepare_context(owner, request, read_verified)[0]
    if request["schemaVersion"] != 2 or request.keys() != {"schemaVersion", "context", "preferredSkills", "minimumMonths"}:
        raise ValueError("Invalid matching request")
    preferred = request["preferredSkills"]
    minimum = request["minimumMonths"]
    _months(minimum)
    if type(preferred) is not list or len(preferred) > 40 or preferred != sorted({_skill(s) for s in preferred}):
        raise ValueError("Invalid preferred skills")
    draft, profile, confirmed = _prepare_context(owner, request["context"], read_verified)
    if set(preferred).intersection(draft["request"]["requiredSkills"]):
        raise ValueError("Overlapping requirement groups")
    matched = {s: confirmed[s] for s in preferred if s in confirmed}
    months = profile.verified_months if minimum is not None else None
    reference = profile.experience_evidence if minimum is not None else None
    _months(months)
    if (months is None) != (reference is None) or reference is not None and not isinstance(reference, UUID):
        raise ValueError("Invalid verified experience evidence")
    if minimum is None:
        status = "NOT_REQUESTED"
    elif months is None:
        status = "MISSING_EVIDENCE"
    else:
        status = "MEETS_REQUIREMENT" if months >= minimum else "BELOW_REQUIREMENT"
    suggestions = [{"skill": skill, "evidenceId": ref}
                   for group in (draft["evidenceBySkill"], matched) for skill, ref in group.items()]
    return {"request": {**request, "context": draft["request"], "preferredSkills": list(preferred)},
            "profileVersion": draft["profileVersion"], "requiredEvidence": draft["evidenceBySkill"],
            "missingRequired": draft["missingSkills"], "preferredEvidence": matched,
            "missingPreferred": [s for s in preferred if s not in matched], "verifiedMonths": months,
            "experienceEvidence": str(reference) if reference is not None else None,
            "experienceStatus": status, "resumeSuggestions": suggestions, "body": draft["body"]}
