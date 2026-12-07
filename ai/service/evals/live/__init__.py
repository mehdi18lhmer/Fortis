"""Fortis AI evaluations, LIVE tier V1 (ADR 0015 §"Live tier").

Runs a few synthetic, labelled cases through the PRODUCTION entry points of Discovery, Recommendation and Fori
(``discover``, ``recommend``, ``chat_step``) against the real Groq model. The only change is that the Groq client is
metered: every call is counted BEFORE it is sent, and the run stops at 10 calls, 10 cases, the token budget, or the
first API failure.

It measures the model AND the guardrails together, on a handful of synthetic cases, at one moment, for one model
version. It is not production accuracy, and its numbers are not comparable to the offline guardrail scores
(``evals.offline``), which replay recorded answers.

Off by default: a real call needs ``FORTIS_EVAL_LIVE=1``, ``GROQ_API_KEY`` in the process environment and
``--execute``. Never run in CI. Research is not in V1 (it needs SearXNG in Docker or a paid Exa key).
"""
