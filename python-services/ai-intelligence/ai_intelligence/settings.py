from typing import Literal

from pydantic import Field, ValidationError
from pydantic_settings import BaseSettings, SettingsConfigDict


SERVICE = "ai-intelligence"
VERSION = "0.1.0"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="JARVIS_", frozen=True, hide_input_in_errors=True
    )

    environment: Literal["local-foundation"] = "local-foundation"
    bind_address: Literal["127.0.0.1"] = "127.0.0.1"
    port: int = Field(default=8201, ge=0, le=65535)
    feature_cloud_ai: bool = False


def load_settings() -> Settings:
    try:
        settings = Settings()
    except ValidationError:
        raise ValueError("Invalid foundation configuration") from None
    if settings.feature_cloud_ai:
        raise ValueError("Cloud AI requires an authenticated implementation")
    return settings
