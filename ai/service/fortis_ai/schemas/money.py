"""Money primitives: amounts, currencies, billing cycles.

Rules (ARCHITECTURE.md §6 schema rules, §11.3, §19 rule 8; ADR 0003 defaults):

- Amounts are ``Decimal``. Floats are rejected because most decimal prices
  (e.g. 0.1) cannot be represented exactly in binary floating point.
- Currencies are kept exactly as given. Nothing in this module converts or
  combines currencies.
- Unknown is ``None`` — never ``0``.
- Rounding happens only for display (``to_display``), never on intermediate values.
- All arithmetic uses the explicit contexts below, never the caller's thread-local
  ``decimal`` context, so results don't depend on ``getcontext()`` settings.

Input limits (temporary defaults, ADR 0003)
--------------------------------------------
- ``MAX_AMOUNT`` = 999,999,999,999.9999 (12 integer digits). Well above any
  consumer subscription, including currencies with a high nominal value.
- ``MAX_FRACTION_DIGITS`` = 4: the largest ISO 4217 minor unit (e.g. CLF). Trailing
  zeros don't count (``"110.000000"`` is accepted; ``"0.00001"`` is not).
- ``MAX_AMOUNT_STRING_LENGTH`` = 32 characters, to bound parsing work.

Why 34 digits is enough (and why these limits make it so)
-----------------------------------------------------------
- The largest annual equivalent is 52 x MAX_AMOUNT ≈ 5.2e13: at most 14 integer
  and 4 fraction digits (18 significant digits). Multiplications and sums of such
  values are **exact** in 34 digits; ``EXACT_CONTEXT`` traps ``Inexact`` so an
  exactness violation raises instead of rounding silently.
- The only inexact step is a division (by 3 or 12). Its 34-digit result is off by
  less than 1e-19 for values below 1e14. An input with ≤ 4 fraction digits divided
  by 12 is a multiple of 1/120000, and so is every half-cent boundary; a value is
  therefore either exactly on a boundary (its quotient terminates and is computed
  exactly) or at least 1/120000 ≈ 8.3e-6 away from it. A 1e-19 error can't move
  it across, so ``ROUND_HALF_UP`` display rounding is always the correct one.

Not handled here (application layer)
------------------------------------
- **Zero prices are rejected** in this milestone. Free plans, free trials, and
  discounts/promotions need their own representation in the application layer
  (e.g. subscription state ``TRIAL``, a separate discount record with its own
  evidence), not a 0.00 price passed through this analyzer.
- **Currency minor units:** display always uses 2 decimals, as approved for this
  milestone, even for currencies whose minor unit is 0 (JPY) or 3 (KWD, TND).
"""

from __future__ import annotations

import re
from decimal import (
    ROUND_HALF_EVEN,
    ROUND_HALF_UP,
    Context,
    Decimal,
    DivisionByZero,
    Inexact,
    InvalidOperation,
    Overflow,
)
from enum import Enum

__all__ = [
    "BillingCycle",
    "COMPUTE_CONTEXT",
    "DISPLAY_CONTEXT",
    "DISPLAY_QUANTUM",
    "EXACT_CONTEXT",
    "InvalidMoneyError",
    "MAX_AMOUNT",
    "MAX_AMOUNT_STRING_LENGTH",
    "MAX_FRACTION_DIGITS",
    "parse_amount",
    "parse_billing_cycle",
    "parse_currency",
    "to_display",
]


class BillingCycle(str, Enum):
    """How often a plan is billed. ``UNKNOWN`` is explicit: no cycle is ever guessed."""

    WEEKLY = "WEEKLY"
    MONTHLY = "MONTHLY"
    QUARTERLY = "QUARTERLY"
    YEARLY = "YEARLY"
    UNKNOWN = "UNKNOWN"


class InvalidMoneyError(ValueError):
    """Raised when an amount, currency or billing cycle is not valid input."""


# Plain decimal strings only: "110", "110.00", "0.30".
# ASCII digits only — Python's Decimal would otherwise accept e.g. Arabic-Indic digits.
# No sign, exponent, whitespace or thousands separator: parsing locale formats such as
# "1 320,50" is the extractor's job, not the analyzer's.
_AMOUNT_PATTERN = re.compile(r"[0-9]+(?:\.[0-9]+)?")
_CURRENCY_PATTERN = re.compile(r"[A-Z]{3}")

MAX_AMOUNT = Decimal("999999999999.9999")
MAX_FRACTION_DIGITS = 4
MAX_AMOUNT_STRING_LENGTH = 32

_SIGNALS = [InvalidOperation, DivisionByZero, Overflow]

#: Context for divisions (34 significant digits, IEEE decimal128). Never rounded to cents.
COMPUTE_CONTEXT = Context(prec=34, rounding=ROUND_HALF_EVEN, traps=_SIGNALS)

#: Context for multiplications and sums that must be exact; any rounding raises ``Inexact``.
EXACT_CONTEXT = Context(prec=34, rounding=ROUND_HALF_EVEN, traps=[*_SIGNALS, Inexact])

#: Context for display rounding. Explicit so the caller's thread context can't change it.
DISPLAY_CONTEXT = Context(prec=34, rounding=ROUND_HALF_UP, traps=_SIGNALS)

#: Displayed monetary equivalents use two decimal places.
DISPLAY_QUANTUM = Decimal("0.01")


def _fraction_digits(value: Decimal) -> int:
    """Number of decimal places in ``value``, ignoring trailing zeros. Exact, context-free."""
    _, digits, exponent = value.as_tuple()
    assert isinstance(exponent, int)  # finite values only
    count = len(digits)
    stripped = 0
    while stripped < count - 1 and digits[count - 1 - stripped] == 0:
        stripped += 1
    return max(0, -(exponent + stripped))


def parse_amount(value: object) -> Decimal:
    """Validate a billed amount and return it as a ``Decimal`` (unchanged, no rounding).

    Accepts ``Decimal``, ``int`` or a plain decimal string. The amount must be
    finite, greater than zero, at most ``MAX_AMOUNT``, and have at most
    ``MAX_FRACTION_DIGITS`` decimal places (trailing zeros ignored).

    Raises:
        InvalidMoneyError: for floats, booleans, NaN/Infinity, malformed or overlong
            strings, zero or negative amounts, out-of-range magnitude or precision,
            and any other type.
    """
    # bool is a subclass of int; reject it explicitly.
    if isinstance(value, bool):
        raise InvalidMoneyError("Amount must be a Decimal, int or decimal string, not a bool.")
    if isinstance(value, float):
        raise InvalidMoneyError(
            "Amount must not be a float (inexact). Pass a Decimal or a decimal string such as '110.00'."
        )

    if isinstance(value, Decimal):
        amount = value
    elif isinstance(value, int):
        amount = Decimal(value)  # exact for any int, independent of context
    elif isinstance(value, str):
        if len(value) > MAX_AMOUNT_STRING_LENGTH:
            raise InvalidMoneyError(f"Amount string is longer than {MAX_AMOUNT_STRING_LENGTH} characters.")
        if not _AMOUNT_PATTERN.fullmatch(value):
            raise InvalidMoneyError(
                f"Amount string {value!r} is not a plain decimal such as '110.00' "
                "(no sign, exponent, spaces or thousands separators)."
            )
        amount = Decimal(value)  # exact: string construction ignores context precision
    else:
        raise InvalidMoneyError(f"Amount must be a Decimal, int or decimal string, not {type(value).__name__}.")

    # Check finiteness before comparing: comparisons with signalling NaN raise.
    if not amount.is_finite():
        raise InvalidMoneyError("Amount must be finite (NaN and Infinity are not amounts).")
    if amount <= 0:
        raise InvalidMoneyError("Amount must be greater than zero (free plans and trials are not prices here).")
    if amount > MAX_AMOUNT:
        raise InvalidMoneyError(f"Amount exceeds the supported maximum of {MAX_AMOUNT}.")
    if _fraction_digits(amount) > MAX_FRACTION_DIGITS:
        raise InvalidMoneyError(f"Amount has more than {MAX_FRACTION_DIGITS} decimal places.")
    return amount


def parse_currency(value: object) -> str:
    """Validate the *format* of a currency code: exactly three uppercase ASCII letters.

    This checks the ISO 4217 **shape only, not membership**: ``"MAD"`` and ``"EUR"``
    pass, but so do codes that are not real currencies (``"ABC"``) and ISO's
    special codes (``"XXX"`` = no currency, ``"XTS"`` = testing). Callers must not
    treat a passing code as a verified currency.

    No dependency was added for membership checks: the standard library has no
    ISO 4217 table, and a third-party list (e.g. ``pycountry``) adds a runtime
    dependency whose data changes over time. The preferred fix is an explicit,
    versioned allowlist in the shared contract (today ``MAD``, ``EUR``, ``USD``);
    that choice is open question 4 in ADR 0003.

    The code is returned unchanged. Lowercase or padded codes are rejected rather
    than silently normalized, so the caller's data is never rewritten here.
    """
    if not isinstance(value, str) or not _CURRENCY_PATTERN.fullmatch(value):
        raise InvalidMoneyError(f"Currency must be a 3-letter uppercase ISO 4217 code such as 'MAD', got {value!r}.")
    return value


def parse_billing_cycle(value: object) -> BillingCycle:
    """Return a ``BillingCycle`` from an enum member or its exact string name.

    ``None`` is rejected: an unknown cycle must be passed explicitly as ``UNKNOWN``.
    """
    if isinstance(value, BillingCycle):
        return value
    if isinstance(value, str):
        try:
            return BillingCycle(value)
        except ValueError:
            pass
    allowed = ", ".join(c.value for c in BillingCycle)
    raise InvalidMoneyError(f"Billing cycle must be one of {allowed}; got {value!r}.")


def to_display(amount: Decimal | None) -> Decimal | None:
    """Round a monetary value for display: two decimals, ``ROUND_HALF_UP``.

    Uses ``DISPLAY_CONTEXT`` explicitly, so the result is the same whatever the
    caller's ``decimal`` context (precision, rounding mode or enabled traps).
    ``ROUND_HALF_UP`` rounds halves away from zero (``-0.125`` -> ``-0.13``).
    ``None`` (unknown) stays ``None``.

    Raises:
        InvalidMoneyError: for non-Decimal input, NaN/Infinity, or a value too
            large to show with two decimals in 34 significant digits.
    """
    if amount is None:
        return None
    if not isinstance(amount, Decimal):
        raise InvalidMoneyError(f"to_display expects a Decimal or None, not {type(amount).__name__}.")
    if not amount.is_finite():
        raise InvalidMoneyError("Cannot display NaN or Infinity.")
    try:
        return amount.quantize(DISPLAY_QUANTUM, rounding=ROUND_HALF_UP, context=DISPLAY_CONTEXT)
    except InvalidOperation as error:
        raise InvalidMoneyError("Value is too large to display with two decimal places.") from error
