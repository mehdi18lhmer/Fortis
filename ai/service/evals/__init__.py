"""Fortis AI evaluations (ADR 0015).

Offline tier only (this package): synthetic, hand-labelled datasets are replayed through the REAL agent processing and
validation code, with the model's answers taken from the dataset instead of Groq. It measures the GUARDRAILS (what the
code keeps, drops, validates or refuses for a given model answer), not the quality of a real model. No API key, no
network, no cost. Live-model evaluation is a separate, later tier.

Not shipped with the service: ``pyproject.toml`` packages ``fortis_ai*`` only.
"""
