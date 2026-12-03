"""Validate proposed parameters against an exact digest; no execution authority."""
from uuid import UUID

from .application_launch import APPLICATION_LAUNCH_OPERATION, LaunchPlan, plan_application_launch
from .file_operations import CREATE_EMPTY_TEXT_FILE, CREATE_FOLDER, FileOperationPlan, plan_file_operation
from .screen_capture import SCREEN_CAPTURE_OPERATION, CapturePlan, plan_screen_capture


def prepare_action(*, operation: str, target: UUID, parameters_digest: str,
                   parameters: dict) -> LaunchPlan | FileOperationPlan | CapturePlan:
    """Pure candidate planning; never accepts a claim or runs an OS operation."""
    if type(operation) is not str or type(target) is not UUID or type(parameters) is not dict:
        raise ValueError("invalid desktop action")
    if operation in (APPLICATION_LAUNCH_OPERATION, SCREEN_CAPTURE_OPERATION):
        if parameters:
            raise ValueError("unexpected parameters")
        planner = plan_application_launch if operation == APPLICATION_LAUNCH_OPERATION else plan_screen_capture
        return planner(operation=operation, target=target, parameters_digest=parameters_digest)
    if operation in (CREATE_FOLDER, CREATE_EMPTY_TEXT_FILE):
        if set(parameters) != {"relativePath"}:
            raise ValueError("unexpected parameters")
        return plan_file_operation(operation=operation, target=target,
                                   relative_path=parameters["relativePath"],
                                   parameters_digest=parameters_digest)
    raise ValueError("unsupported desktop action")
