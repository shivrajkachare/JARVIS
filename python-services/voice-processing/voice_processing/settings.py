from typing import Literal

from pydantic import Field, ValidationError
from pydantic_settings import BaseSettings, SettingsConfigDict


SERVICE = "voice-processing"
VERSION = "0.1.0"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="JARVIS_", frozen=True, hide_input_in_errors=True
    )

    environment: Literal["local-foundation"] = "local-foundation"
    bind_address: Literal["127.0.0.1"] = "127.0.0.1"
    port: int = Field(default=8202, ge=0, le=65535)


def load_settings() -> Settings:
    try:
        settings = Settings()
    except ValidationError:
        raise ValueError("Invalid foundation configuration") from None
    return settings
