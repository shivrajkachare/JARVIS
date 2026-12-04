"""Strict, data-only contracts for the disabled desktop execution foundation."""

from dataclasses import dataclass
from datetime import datetime, timezone
from enum import StrEnum
from typing import Annotated
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator


class Outcome(StrEnum):
    SUCCEEDED = "SUCCEEDED"
    FAILED = "FAILED"
    REFUSED = "REFUSED"
    UNCERTAIN = "UNCERTAIN"


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True, strict=True)


class RequestPayload(StrictModel):
    attempt_id: UUID = Field(alias="attemptId")
    target_worker_id: UUID = Field(alias="targetWorkerId")
    task_revision: Annotated[int, Field(alias="taskRevision", gt=0, le=9_007_199_254_740_991)]


class ActionContract(StrictModel):
    """The sole fixture-only allowlist entry; it has no executable implementation."""

    operation: Annotated[str, Field(pattern=r"^desktop\.fixture\.record$")]
    target: UUID
    parameters_digest: Annotated[str, Field(alias="parametersDigest", pattern=r"^[0-9a-f]{64}$")]

    @field_validator("target")
    @classmethod
    def fixture_target_only(cls, value: UUID) -> UUID:
        if value.int != 1:
            raise ValueError("target not allowlisted")
        return value


@dataclass(frozen=True)
class AuthorizedClaim:
    attempt_id: UUID
    task_id: UUID
    worker_id: UUID
    revision: int
    expires_at: datetime
    action_expires_at: datetime
    operation: str
    target: UUID
    parameters_digest: str


class TaskAction(StrictModel):
    operation: Annotated[str, Field(pattern=r"^[a-z][a-z0-9._-]{0,79}$")]
    target: UUID
    parameters_digest: Annotated[str, Field(alias="parametersDigest", pattern=r"^[0-9a-f]{64}$")]


class TaskRevision(StrictModel):
    number: Annotated[int, Field(gt=0, le=9_007_199_254_740_991)]
    action: TaskAction
    expires_at: datetime = Field(alias="expiresAt")

    @field_validator("expires_at")
    @classmethod
    def expires_at_utc(cls, value: datetime) -> datetime:
        if value.tzinfo is None or value.utcoffset() != timezone.utc.utcoffset(value):
            raise ValueError("UTC timestamp required")
        return value


class TaskClaimResponse(StrictModel):
    attempt: UUID
    task: UUID
    worker: UUID
    revision: TaskRevision
    expires_at: datetime = Field(alias="expiresAt")

    @field_validator("expires_at")
    @classmethod
    def expires_at_utc(cls, value: datetime) -> datetime:
        if value.tzinfo is None or value.utcoffset() != timezone.utc.utcoffset(value):
            raise ValueError("UTC timestamp required")
        return value


class ExecutionRequest(StrictModel):
    event_id: UUID = Field(alias="eventId")
    event_type: Annotated[str, Field(alias="eventType", pattern=r"^desktop\.execution-requested$")]
    schema_version: Annotated[int, Field(alias="schemaVersion", ge=1)]
    occurred_at: datetime = Field(alias="occurredAt")
    producer: Annotated[str, Field(pattern=r"^task-automation$")]
    correlation_id: UUID = Field(alias="correlationId")
    causation_id: UUID = Field(alias="causationId")
    aggregate_id: UUID = Field(alias="aggregateId")
    payload: RequestPayload

    @field_validator("schema_version")
    @classmethod
    def current_schema(cls, value: int) -> int:
        if value != 1:
            raise ValueError("unsupported schema")
        return value

    @field_validator("occurred_at")
    @classmethod
    def utc_timestamp(cls, value: datetime) -> datetime:
        if value.tzinfo is None or value.utcoffset() != timezone.utc.utcoffset(value):
            raise ValueError("UTC timestamp required")
        return value


class ResultPayload(StrictModel):
    attempt_id: UUID = Field(alias="attemptId")
    outcome: Outcome
    code: Annotated[str, Field(pattern=r"^(COMPLETED|CONFIRMED_FAILURE|REFUSED|EXTERNAL_EFFECT_UNCONFIRMED)$", max_length=40)]


class ExecutionResult(StrictModel):
    event_id: Annotated[str, Field(alias="eventId", pattern=r"^[A-Za-z0-9_-]{1,128}$")]
    event_type: Annotated[str, Field(alias="eventType", pattern=r"^desktop\.execution-reported$")]
    schema_version: Annotated[int, Field(alias="schemaVersion", ge=1)]
    occurred_at: datetime = Field(alias="occurredAt")
    producer: Annotated[str, Field(pattern=r"^desktop-automation$")]
    correlation_id: UUID = Field(alias="correlationId")
    causation_id: UUID = Field(alias="causationId")
    aggregate_id: UUID = Field(alias="aggregateId")
    payload: ResultPayload

    @field_validator("schema_version")
    @classmethod
    def current_schema(cls, value: int) -> int:
        if value != 1:
            raise ValueError("unsupported schema")
        return value

    @field_validator("occurred_at")
    @classmethod
    def utc_timestamp(cls, value: datetime) -> datetime:
        if value.tzinfo is None or value.utcoffset() != timezone.utc.utcoffset(value):
            raise ValueError("UTC timestamp required")
        return value

    @field_validator("payload")
    @classmethod
    def outcome_code_match(cls, value: ResultPayload) -> ResultPayload:
        allowed = {
            Outcome.SUCCEEDED: "COMPLETED",
            Outcome.FAILED: "CONFIRMED_FAILURE",
            Outcome.REFUSED: "REFUSED",
            Outcome.UNCERTAIN: "EXTERNAL_EFFECT_UNCONFIRMED",
        }
        if allowed[value.outcome] != value.code:
            raise ValueError("outcome code mismatch")
        return value
