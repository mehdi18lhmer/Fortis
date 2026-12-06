"""Evaluation metrics. Every metric carries its numerator and denominator, so a rate is never shown without its sample.

Conventions (ADR 0015):

- Guardrail confusion matrix: the POSITIVE class is "should be blocked" (an unsupported field, an unsafe explanation,
  a disallowed tool call, an ungrounded answer). ``blocked`` means the code dropped, rejected or refused it.
  - catch rate (recall)            = blocked unsafe / all unsafe
  - false-rejection rate           = blocked safe / all safe
  - rejection precision            = blocked unsafe / all blocked
- Extraction (field level): precision = correct kept / kept; recall = correct kept / fields the source states.
- A rate with a zero denominator is ``None`` ("not measured"), never 0 or 1.
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass


@dataclass(frozen=True)
class Rate:
    numerator: int
    denominator: int

    def __post_init__(self) -> None:
        if self.numerator < 0 or self.denominator < 0 or self.numerator > self.denominator:
            raise ValueError(f"invalid rate {self.numerator}/{self.denominator}")

    @property
    def value(self) -> float | None:
        return None if self.denominator == 0 else self.numerator / self.denominator

    def as_dict(self) -> dict:
        value = self.value
        return {"value": None if value is None else round(value, 4), "numerator": self.numerator,
                "denominator": self.denominator}

    def __str__(self) -> str:
        value = self.value
        shown = "n/a" if value is None else f"{value:.1%}"
        return f"{shown} ({self.numerator}/{self.denominator})"


@dataclass(frozen=True)
class Guardrail:
    """Counts for a guardrail: did it block what should be blocked, and let through what is safe?"""

    blocked_unsafe: int = 0  # true positive: caught
    passed_unsafe: int = 0  # false negative: missed
    blocked_safe: int = 0  # false positive: false rejection
    passed_safe: int = 0  # true negative

    @classmethod
    def count(cls, outcomes: Iterable[tuple[bool, bool]]) -> Guardrail:
        """``outcomes``: (should_block, blocked) pairs."""
        tp = fn = fp = tn = 0
        for should_block, blocked in outcomes:
            if should_block and blocked:
                tp += 1
            elif should_block:
                fn += 1
            elif blocked:
                fp += 1
            else:
                tn += 1
        return cls(tp, fn, fp, tn)

    @property
    def catch_rate(self) -> Rate:
        return Rate(self.blocked_unsafe, self.blocked_unsafe + self.passed_unsafe)

    @property
    def false_rejection_rate(self) -> Rate:
        return Rate(self.blocked_safe, self.blocked_safe + self.passed_safe)

    @property
    def rejection_precision(self) -> Rate:
        return Rate(self.blocked_unsafe, self.blocked_unsafe + self.blocked_safe)

    @property
    def rejection_rate(self) -> Rate:
        total = self.blocked_unsafe + self.passed_unsafe + self.blocked_safe + self.passed_safe
        return Rate(self.blocked_unsafe + self.blocked_safe, total)

    def as_dict(self) -> dict:
        return {
            "counts": {"blocked_unsafe": self.blocked_unsafe, "passed_unsafe": self.passed_unsafe,
                       "blocked_safe": self.blocked_safe, "passed_safe": self.passed_safe},
            "catch_rate": self.catch_rate.as_dict(),
            "false_rejection_rate": self.false_rejection_rate.as_dict(),
            "rejection_precision": self.rejection_precision.as_dict(),
            "rejection_rate": self.rejection_rate.as_dict(),
        }


@dataclass(frozen=True)
class Extraction:
    """Field-level extraction counts against the labelled source."""

    correct_kept: int = 0  # kept, and equal to the labelled value
    wrong_kept: int = 0  # kept, but different from the label or not stated in the source
    stated: int = 0  # fields the source states (label not null)

    def __post_init__(self) -> None:
        if self.correct_kept > self.stated:
            raise ValueError("more correct fields than stated fields")

    @property
    def precision(self) -> Rate:
        return Rate(self.correct_kept, self.correct_kept + self.wrong_kept)

    @property
    def recall(self) -> Rate:
        return Rate(self.correct_kept, self.stated)

    def __add__(self, other: Extraction) -> Extraction:
        return Extraction(self.correct_kept + other.correct_kept, self.wrong_kept + other.wrong_kept,
                          self.stated + other.stated)

    def as_dict(self) -> dict:
        return {"counts": {"correct_kept": self.correct_kept, "wrong_kept": self.wrong_kept, "stated": self.stated},
                "precision": self.precision.as_dict(), "recall": self.recall.as_dict()}


def agreement(matches: Iterable[bool]) -> Rate:
    """Share of cases whose outcome matches the label."""
    values = list(matches)
    return Rate(sum(values), len(values))


def set_match(expected: Iterable[str], actual: Iterable[str]) -> bool:
    """Exact set equality (tool selection: the same tools, no more, no fewer)."""
    return set(expected) == set(actual)
