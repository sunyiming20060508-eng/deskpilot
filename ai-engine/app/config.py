from functools import lru_cache
from pathlib import Path
from urllib.parse import quote_plus

from pydantic import AliasChoices, Field
from pydantic_settings import BaseSettings, SettingsConfigDict


ROOT_ENV = Path(__file__).resolve().parents[2] / ".env"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=str(ROOT_ENV) if ROOT_ENV.exists() else None,
        env_file_encoding="utf-8",
        extra="ignore",
    )

    postgres_host: str = "127.0.0.1"
    postgres_port: int = 15432
    postgres_db: str = "deskpilot"
    postgres_user: str = "deskpilot"
    postgres_password: str = "deskpilot_dev_change_me"

    redis_host: str = "127.0.0.1"
    redis_port: int = 16379
    redis_password: str = ""

    internal_hmac_secret: str = "deskpilot-internal-hmac-secret-change-me"
    internal_hmac_allowed_skew_seconds: int = 300
    java_server_base_url: str = "http://127.0.0.1:8080"

    ai_engine_port: int = 8000
    llm_timeout_seconds: float = 45.0
    embedding_timeout_seconds: float = 30.0
    llm_max_retries: int = 2
    llm_mock_mode: bool = True
    llm_base_url: str = "https://api.deepseek.com/v1"
    llm_api_key: str = ""
    llm_model: str = Field(default="deepseek-chat", validation_alias=AliasChoices("LLM_MODEL", "LLM_CHAT_MODEL"))
    llm_fast_model: str = Field(
        default="deepseek-chat",
        validation_alias=AliasChoices("LLM_FAST_MODEL", "LLM_MODEL", "LLM_CHAT_MODEL"),
    )
    embedding_base_url: str = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    embedding_api_key: str = ""
    embedding_model: str = "text-embedding-v3"
    embedding_dim: int = 1024

    crag_min_score: float = 0.35
    faq_dedup_threshold: float = 0.90
    enable_stream_worker: bool = True

    @property
    def postgres_dsn(self) -> str:
        user = quote_plus(self.postgres_user)
        password = quote_plus(self.postgres_password)
        return f"postgresql://{user}:{password}@{self.postgres_host}:{self.postgres_port}/{self.postgres_db}"

    @property
    def redis_url(self) -> str:
        if self.redis_password:
            password = quote_plus(self.redis_password)
            return f"redis://:{password}@{self.redis_host}:{self.redis_port}/0"
        return f"redis://{self.redis_host}:{self.redis_port}/0"


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
