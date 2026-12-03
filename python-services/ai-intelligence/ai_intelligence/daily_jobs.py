"""Private, offline Phase 12 preparation. Inputs are authorized by the Java caller."""

from datetime import date
from uuid import UUID

from .job_preparation import VerifiedProfile, _label, prepare_job_draft


JAVA_ROLES = {
    "Java Backend Developer": 1, "Java Software Engineer": 1, "Spring Boot Developer": 1,
    "Full Stack Java Developer": 2, "Backend Developer": 2, "Backend Software Engineer": 2,
    "Microservices Developer": 2, "Software Engineer": 3, "Application Developer": 3,
}


def _priorities(groups):
    if type(groups) is not dict or len(groups) > 40:
        raise ValueError("Invalid role groups")
    priorities = {}
    for role, aliases in groups.items():
        if type(aliases) is not dict or len(aliases) > 80:
            raise ValueError("Invalid role aliases")
        for title, priority in [(role, 1), *aliases.items()]:
            key = _label(title).casefold()
            if type(priority) is not int or not 1 <= priority <= 3:
                raise ValueError("Invalid role priority")
            priorities[key] = min(priority, priorities.get(key, priority))
    return priorities


def rank_applications(owner, requests, read_verified, *, groups=None, mode="ROLE", prioritize_skills=False):
    """Rank Java's deduplicated application contexts. All opportunities remain manually reviewable."""
    if not isinstance(owner, UUID):
        raise PermissionError("Verified owner required")
    if mode not in ("ROLE", "SKILL", "COMBINED") or type(prioritize_skills) is not bool:
        raise ValueError("Invalid matching preferences")
    priorities = _priorities({"Java Developer": JAVA_ROLES} if groups is None else groups)
    ranked = []
    seen = set()
    for request in requests:
        result = prepare_job_draft(owner, request, read_verified)
        if request["schemaVersion"] != 2 or request["context"]["kind"] != "APPLICATION":
            raise ValueError("Expected application v2")
        context = request["context"]
        opportunity = context["opportunityId"]
        if opportunity in seen:
            raise ValueError("Duplicate vacancy in Java batch")
        seen.add(opportunity)
        priority = priorities.get(context["title"].casefold(), 4)
        matches = len(result["resumeSuggestions"])
        count = len(context["requiredSkills"]) + len(request["preferredSkills"])
        coverage = matches / count if count else 0
        role_match = priority < 4
        if not role_match and (mode == "ROLE" or not matches):
            continue
        if mode == "SKILL":
            order = (-coverage, priority)
        else:
            order = (priority, -coverage if prioritize_skills or mode == "COMBINED" else 0)
        ranked.append((order, opportunity, result))
    return [result for _, _, result in sorted(ranked, key=lambda row: row[:2])]


def profile_wording_plan(owner, profile_id, as_of, read_verified):
    """Only template selectors cross this boundary. Verified wording slots are resolved by Task."""
    if not isinstance(owner, UUID) or not isinstance(profile_id, UUID):
        raise PermissionError("Verified profile required")
    if type(as_of) is not date:
        raise ValueError("Expected local preparation date")
    profile = read_verified(owner, profile_id)
    if (not isinstance(profile, VerifiedProfile) or profile.owner != owner or profile.profile_id != profile_id
            or not isinstance(profile.version, UUID)):
        raise PermissionError("Verified profile unavailable")
    variant = (as_of - date(1970, 1, 1)).days % 3
    return {"schemaVersion": 1, "profileVersion": str(profile.version), "day": as_of.isoformat(),
            "variant": variant}
