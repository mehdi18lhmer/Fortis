"""Shared LLM client (Groq, OpenAI-compatible API). See ADR 0004."""

from fortis_ai.llm.groq import groq_client

__all__ = ["groq_client"]
