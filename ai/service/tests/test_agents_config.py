"""Settings, .env loading and credential errors for the agent layer. No network, no real keys."""

from __future__ import annotations

import pytest

from fortis_ai.config import MissingCredentialError, get_settings, load_env, parse_env_file

ENV_VARS = ["GROQ_API_KEY", "EXA_API_KEY", "GROQ_MODEL_DISCOVERY", "GROQ_MODEL_RESEARCH", "GROQ_MODEL_RECOMMENDATION", "GROQ_MODEL_CHAT"]


@pytest.fixture(autouse=True)
def clean_env(monkeypatch):
    for name in ENV_VARS:
        monkeypatch.delenv(name, raising=False)


def test_parse_env_file_handles_comments_quotes_and_export():
    text = '# comment\n\nGROQ_API_KEY="abc"\nexport EXA_API_KEY=xyz\nEMPTY=\nnot a line\n'
    assert parse_env_file(text) == {"GROQ_API_KEY": "abc", "EXA_API_KEY": "xyz", "EMPTY": ""}


def test_load_env_never_overrides_existing_environment(tmp_path, monkeypatch):
    env = tmp_path / ".env"
    env.write_text("GROQ_API_KEY=from-file\nEXA_API_KEY=from-file\n", encoding="utf-8")
    monkeypatch.setenv("GROQ_API_KEY", "from-environment")
    load_env(env)
    settings = get_settings(load_dotenv=False)
    assert settings.groq_api_key == "from-environment"
    assert settings.exa_api_key == "from-file"


def test_empty_values_count_as_missing(tmp_path):
    env = tmp_path / ".env"
    env.write_text("GROQ_API_KEY=\nEXA_API_KEY=\n", encoding="utf-8")
    load_env(env)
    settings = get_settings(load_dotenv=False)
    assert settings.groq_api_key is None
    with pytest.raises(MissingCredentialError, match="GROQ_API_KEY"):
        settings.require_groq_key()
    with pytest.raises(MissingCredentialError, match="EXA_API_KEY"):
        settings.require_exa_key()


def test_missing_key_error_never_contains_a_value(monkeypatch):
    monkeypatch.setenv("EXA_API_KEY", "secret-value")
    settings = get_settings(load_dotenv=False)
    try:
        settings.require_groq_key()
    except MissingCredentialError as error:
        assert "secret-value" not in str(error)


def test_model_ids_come_from_configuration(monkeypatch):
    settings = get_settings(load_dotenv=False)
    assert settings.model_for("research") == "openai/gpt-oss-120b"
    assert settings.model_for("chat") == "openai/gpt-oss-20b"
    monkeypatch.setenv("GROQ_MODEL_RESEARCH", "some/other-model")
    assert get_settings(load_dotenv=False).model_for("research") == "some/other-model"
