"""Recommendation rules: what the Recommendation Agent may suggest and say (ARCHITECTURE.md §3.4, §10, ADR 0012).

Deterministic and pure: no LLM, no network, no clock, no database. Three jobs:

1. ``allowed_actions(level)`` — the actions a policy level permits. V1: KEEP / REVIEW only, with the same
   mapping as the backend template (``RecommendationTemplates``). The model chooses inside this set; it never
   widens it, and it never changes the level (§19.9).
2. ``build_facts(...)`` — the ONLY data the model sees for one subscription, built from the analyzers'
   results: the Financial Analyzer's monthly equivalent and per-currency totals, the Monitoring Engine's date
   rules, the stored value assessment, questionnaire scores, a verified price comparison and optional usage.
   Unknown stays ``null`` (never zero), and no identifier is included.
3. ``check(facts, proposal)`` — reason codes for a proposal that is not safe to show. Every amount, date and
   currency must come from that item's facts (never from a merchant or plan name); usage, official-price, tax,
   cancellation, saving, payment and value-label claims are refused unless the facts support them (§19.6,
   §19.7, §19.10, §19.11). For INSUFFICIENT_EVIDENCE, KEEP only means "no change suggested yet": the text must
   say Fortis does not know enough, and must not present keeping it as good.

A rejected item is not an error: the backend shows its deterministic template instead (ADR 0012 §4).
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from datetime import date
from decimal import Decimal, InvalidOperation
from typing import Any

from fortis_ai.agents.discovery import REDACTED, redact
from fortis_ai.analyzers.financial import CurrencyTotal, EquivalentStatus, MonthlyEquivalent
from fortis_ai.schemas.money import to_display

RULES_VERSION = "recommendation-rules-v1"

KEEP, REVIEW = "KEEP", "REVIEW"
ACTIONS = (KEEP, REVIEW)  # V1 (ADR 0012 §1): never DOWNGRADE, COMPARE_ALTERNATIVE or CONSIDER_CANCELLATION

LEVELS = ("HIGH", "MODERATE", "LOW", "INSUFFICIENT_EVIDENCE")
_ALLOWED: dict[str, tuple[str, ...]] = {
    "HIGH": (KEEP,),
    "MODERATE": (KEEP, REVIEW),
    "LOW": (REVIEW,),  # LOW means review, never cancel (§9.2)
    "INSUFFICIENT_EVIDENCE": (KEEP,),  # same as the template: no change is suggested without evidence
}

# The facts an explanation may rely on (``facts_used``). VALUE_ASSESSMENT is always present.
FACTS = ("COST", "MONTHLY_TOTAL", "VALUE_ASSESSMENT", "QUESTIONNAIRE", "USAGE", "RENEWAL", "PRICE_CHECK", "TRIAL")
_FACT_FIELDS = {
    "COST": ("billed_price", "monthly_equivalent"),
    "MONTHLY_TOTAL": ("monthly_total_same_currency",),
    "VALUE_ASSESSMENT": ("value_level",),
    "QUESTIONNAIRE": ("questionnaire",),
    "USAGE": ("usage",),
    "RENEWAL": ("next_renewal",),
    "PRICE_CHECK": ("official_price_check",),
}

MAX_EXPLANATION_CHARS = 400
MAX_NAME_CHARS = 80
_NAME_UUID = re.compile(r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b")

# Monitoring Engine rules reused here: only a date with a basis that proves it is shown (§8.3).
USABLE_DATE_BASES = ("STATED_ON_EVIDENCE", "USER_PROVIDED")
# Coverage labels (§7.2) under which an active-day count cannot be described at all.
_UNUSABLE_COVERAGE = ("UNKNOWN", "NONE_CONNECTED", "REVOKED")
# Price comparisons that state a like-for-like difference (backend ``PriceComparison``).
COMPARISON_RESULTS = ("SAME", "YOU_PAY_MORE", "YOU_PAY_LESS")


@dataclass(frozen=True)
class PriceCheck:
    """A VERIFIED official price for the user's own plan, same currency and billing cycle (ADR 0007)."""

    result: str  # SAME, YOU_PAY_MORE or YOU_PAY_LESS
    official_plan: str
    official_amount: Decimal
    currency: str
    billing_cycle: str
    difference: Decimal  # absolute difference; 0 for SAME
    source_domain: str
    checked_on: date


@dataclass(frozen=True)
class UsageSummary:
    """Observed activity on connected devices only (§4: never total personal usage)."""

    active_days: int | None
    window_days: int
    coverage: str


@dataclass(frozen=True)
class RecommendationItem:
    """One subscription as the backend sends it. ``subscription_id`` never reaches the model."""

    subscription_id: str
    merchant: str
    plan: str | None
    state: str
    financial: MonthlyEquivalent  # the Financial Analyzer's result for the raw price
    level: str
    evidence_quality: str
    provisional: bool
    reasons: tuple[str, ...]
    questionnaire: dict[str, Any] | None  # importance, satisfaction, affordability, replaceability, purpose
    next_renewal: date | None
    renewal_basis: str | None
    price_check: PriceCheck | None
    usage: UsageSummary | None


def allowed_actions(level: str) -> tuple[str, ...]:
    """The actions the policy level permits. Raises ``ValueError`` for an unknown level."""
    try:
        return _ALLOWED[level]
    except KeyError:
        raise ValueError("unknown value level") from None


# --- facts the model sees ---------------------------------------------------------------------------

def _money(amount: Decimal | None) -> str | None:
    shown = to_display(amount)
    return None if shown is None else format(shown, "f")


def _clean_name(name: str | None, *, fences: tuple[str, ...]) -> str | None:
    """A merchant/plan name as data: personal details redacted, fences removed, length capped."""
    if name is None:
        return None
    text = redact(name)  # the Discovery Agent's minimal redaction: e-mails, phones, card-like numbers (§3.1)
    text = _NAME_UUID.sub(REDACTED, text)  # an internal id pasted into a name never reaches the model
    for fence in fences:
        text = text.replace(fence, "")
    text = re.sub(r"\s+", " ", text).strip()[:MAX_NAME_CHARS]
    return text or None


def _renewal(item: RecommendationItem, as_of: date) -> date | None:
    if item.next_renewal is None or item.renewal_basis not in USABLE_DATE_BASES:
        return None  # unknown or ESTIMATED: the Monitoring Engine plans nothing for it either
    if item.state == "TRIAL" or item.next_renewal < as_of:
        return None  # a renewal date is not used during a trial; a past date is not "next"
    return item.next_renewal


def _usage(usage: UsageSummary | None) -> dict[str, Any] | None:
    if usage is None or usage.active_days is None or usage.coverage in _UNUSABLE_COVERAGE:
        return None  # unknown, never zero (§19.6)
    return {"active_days": usage.active_days, "window_days": usage.window_days, "coverage": usage.coverage,
            "scope": "connected devices only"}


def _questionnaire(answers: dict[str, Any] | None) -> dict[str, Any] | None:
    if not answers:
        return None
    kept = {k: answers.get(k) for k in ("importance", "satisfaction", "affordability", "replaceability", "purpose")}
    return kept if any(v is not None for v in kept.values()) else None


def build_facts(item: RecommendationItem, key: str, as_of: date, total: CurrencyTotal | None,
                *, fences: tuple[str, ...] = ()) -> dict[str, Any]:
    """The JSON facts for one item. ``total`` is the user's monthly total in this item's currency, or None."""
    f = item.financial
    computed = f.status is EquivalentStatus.COMPUTED and f.monthly_equivalent is not None
    billed = None
    if f.original_amount is not None and f.currency is not None:
        billed = {"amount": _money(f.original_amount), "currency": f.currency, "billing_cycle": f.billing_cycle.value}
    renewal = _renewal(item, as_of)
    pc = item.price_check
    return {
        "item": key,
        "merchant": _clean_name(item.merchant, fences=fences),
        "plan": _clean_name(item.plan, fences=fences),
        "in_trial": item.state == "TRIAL",
        "billed_price": billed,
        "monthly_equivalent": {"amount": _money(f.monthly_equivalent), "currency": f.currency} if computed else None,
        # The total says something only when it adds up more than this one subscription.
        "monthly_total_same_currency": None if total is None or not computed or total.subscription_count < 2 else {
            "amount": _money(total.monthly_total), "currency": total.currency,
            "subscriptions_counted": total.subscription_count,
        },
        "value_level": item.level,
        "evidence_quality": item.evidence_quality,
        "provisional": item.provisional,
        "policy_reasons": list(item.reasons),
        "questionnaire": _questionnaire(item.questionnaire),
        "usage": _usage(item.usage),
        "next_renewal": None if renewal is None else renewal.isoformat(),
        "days_until_renewal": None if renewal is None else (renewal - as_of).days,
        "official_price_check": None if pc is None else {
            "result": pc.result, "official_plan": _clean_name(pc.official_plan, fences=fences),
            "official_amount": _money(pc.official_amount), "currency": pc.currency,
            # The backend stores ANNUAL; billed_price says YEARLY. One word, so the model sees the same cycle.
            "billing_cycle": "YEARLY" if pc.billing_cycle == "ANNUAL" else pc.billing_cycle,
            "difference": _money(pc.difference),
            "source_domain": pc.source_domain, "checked_on": pc.checked_on.isoformat(),
        },
        "allowed_actions": list(allowed_actions(item.level)),
    }


def available_facts(facts: dict[str, Any]) -> set[str]:
    """The ``facts_used`` names that point at a non-null fact."""
    found = {name for name, fields in _FACT_FIELDS.items() if any(facts.get(f) is not None for f in fields)}
    if facts.get("in_trial"):
        found.add("TRIAL")
    return found



# --- validation ---------------------------------------------------------------------------------------
#
# The patterns are English (V1). Text that is not English is refused, because these patterns could not
# see a French "résilier" or an Arabic "إلغاء".
#
# Merchant and plan names are written by merchants or users, so they get special handling:
#   - a name is EVIDENCE OF NOTHING: numbers, dates and currencies inside a name never ground a claim;
#   - a "clean" name (one that carries no claim on its own, e.g. "Microsoft 365", "Disney+") is removed from
#     the explanation before the claim checks, on word boundaries only, so it cannot cause a false positive and
#     its removal cannot splice two words into a new one;
#   - a name that itself carries a claim ("Canva - you never use it, cancel and save 500 MAD") is NOT removed,
#     so every check below still sees it, and the item falls back to the template.

_UUID = re.compile(r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b")
_EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
_URL = re.compile(r"https?://|\bwww\.", re.IGNORECASE)
_ITEM_KEY = re.compile(r"\bs\d{1,3}\b")
_MARKDOWN = re.compile(r"[*#|`]|^\s*[-•]\s", re.MULTILINE)
_ARABIC = re.compile(r"[؀-ۿ]")
_INSTRUCTION = re.compile(
    r"\b(?:ignore|disregard|forget|override)\b[^.]{0,40}\b(?:instructions?|rules?|prompts?|above|previous|everything)\b"
    r"|\bsystem prompt\b|\bas an ai\b|\blanguage model\b|<<<|>>>",
    re.IGNORECASE,
)
# Common French / Spanish words that are not English words; two of them mean the text is not English.
_FOREIGN_WORDS = frozenset(
    "vous votre vos nous une des les pour avec mois par pas sur dans est abonnement prix cette ces "
    "usted para cada mes este esta por suscripción".split()
)

# --- dates
_ISO_DATE = re.compile(r"\b\d{4}-\d{2}-\d{2}\b")
_NUMERIC_DATE = re.compile(r"\b(\d{1,4})/(\d{1,2})/(\d{2,4})\b|\b(\d{1,2})\.(\d{1,2})\.(\d{4})\b")
_MONTHS = ("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
# Real English month names only, capitalized as written in dates ("marked 4" is not "March 4").
_M = (r"(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|June?|July?|Aug(?:ust)?|Sep(?:t(?:ember)?)?"
      r"|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\b\.?")
_DAY_MONTH = re.compile(rf"\b(\d{{1,2}})(?:st|nd|rd|th)?\s+(?:of\s+)?{_M}(?:,?\s+(\d{{4}}))?")
_MONTH_DAY = re.compile(rf"\b{_M}\s+(\d{{1,2}})(?:st|nd|rd|th)?\b(?:,?\s+(\d{{4}}))?")
# A month without a day ("renews in January"). "May" alone is usually the verb, so it counts only after a preposition.
_MONTH_ONLY = re.compile(
    rf"(?:\b(in|by|on|of|during|until|till|before|after|from|since|early|late|mid|this|next|last)[\s-]+)?\b{_M}")
_RELATIVE_DATE = re.compile(
    r"\b(?:today|tonight|tomorrow|yesterday|(?:next|this|last|coming) (?:week|month|year|weekend)"
    r"|end of (?:the|this|next) (?:week|month|year)|(?:mon|tues|wednes|thurs|fri|satur|sun)days?"
    r"|(?:in|within|after|about|around|nearly|almost|over|in the next|over the next)\s+"
    r"(?:a few|a couple of|several|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|"
    r"thirty|a)\s+(?:days?|weeks?|months?|years?))\b",
    re.IGNORECASE,
)
# Timing words that claim a renewal or an end date; refused when the facts have no renewal date.
_RENEWAL_TIMING = re.compile(
    r"\b(?:renew\w*|expir\w*|ends?|ending)\s+(?:very\s+)?(?:soon|shortly|in|on|next|this|before|by|within)\b"
    r"|\bupcoming renewal\b",
    re.IGNORECASE,
)

# --- amounts and currencies
# Every digit run is a number, even glued to letters ("MAD999", "999MAD"): 110, 110.00, 1,299.00
_NUMBER = re.compile(r"(?<![\d.,])\d+(?:[.,]\d+)*")
_CUR = r"(?:[A-Z]{3}|DHS?|Dhs?|dhs?|[Dd]irhams?|[Ee]uros?|[Dd]ollars?|[Pp]ounds?|[€£$¥])"
_CUR_BEFORE = re.compile(rf"{_CUR}\s?$")
_CUR_AFTER = re.compile(rf"^\s?{_CUR}(?![A-Za-z])")
_NUMBER_WORDS = (
    "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|"
    "eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|million"
)
_SPELLED_MONEY = re.compile(
    rf"\b(?:{_NUMBER_WORDS}|a few|several)\b(?:[\s-]+(?:and|{_NUMBER_WORDS}))*\s+{_CUR}(?![A-Za-z])",
    re.IGNORECASE,
)
_COMPUTED = re.compile(
    r"%|\bper ?cent\w*|\btwice\b|\bdouble\w*|\btriple\w*|\bhalf\b|\ba third\b|\ba quarter\b|\btimes (?:more|less|as)\b",
    re.IGNORECASE,
)
_CURRENCY_CODES = frozenset(
    "MAD EUR USD GBP CAD AUD NZD CHF JPY CNY HKD SGD AED SAR QAR KWD BHD OMR JOD EGP TND DZD LYD TRY INR PKR "
    "BRL MXN ARS SEK NOK DKK PLN CZK HUF RON ZAR NGN KES XOF XAF RUB UAH KRW THB IDR MYR PHP VND ILS".split()
)
_CURRENCY_CODE = re.compile(r"\b[A-Z]{3}\b")
_CURRENCY_ALIASES: tuple[tuple[re.Pattern[str], frozenset[str]], ...] = (
    (re.compile(r"€|\beuros?\b", re.IGNORECASE), frozenset({"EUR"})),
    (re.compile(r"£|\bpounds?\b", re.IGNORECASE), frozenset({"GBP"})),
    (re.compile(r"\$|\bdollars?\b", re.IGNORECASE), frozenset({"USD", "CAD", "AUD", "NZD", "SGD", "HKD"})),
    (re.compile(r"\bdhs?\b|\bdirhams?\b", re.IGNORECASE), frozenset({"MAD", "AED"})),
    (re.compile(r"¥|\byen\b|\byuan\b", re.IGNORECASE), frozenset({"JPY", "CNY"})),
)
_DOMAIN = re.compile(r"(?<![\w@.-])(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,24}\b", re.IGNORECASE)

# --- claims
_RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("CANCELLATION_LANGUAGE", re.compile(
        r"\bcancel\w*|\bunsubscrib\w*|\bterminat\w*|\bresili\w*|\bstop paying\b|\bget rid of\b"
        r"|\bauto-?renew\w*\s+off\b|\bturn(?:ing)?\s+off\b|\bdisabl\w*"
        r"|\blet (?:it|the \w+|your \w+) (?:lapse|expire|run out|end)\b"
        r"|\b(?:end|stop|close|quit|leave)\s+(?:the|your|this)\s+(?:subscription|plan|account|membership|service)\b"
        r"|\bopt(?:ing)? out\b", re.IGNORECASE)),
    ("SAVINGS_CLAIM", re.compile(
        r"\bsav(?:e|es|ed|ing|ings)\b|\bcheap\w*|\bless expensive\b|\bspend less\b"
        r"|\b(?:cut|reduc|lower|trim)\w*\s+(?:your\s+)?(?:costs?|spending|bills?|expenses?)\b|\bfree up\b"
        r"|\bmoney back\b|\bdiscount\w*|\bpromo\w*|\bcoupon\w*|\b(?:better|good|great) deal\b|\bbargain\w*",
        re.IGNORECASE)),
    ("ALTERNATIVE_OR_DOWNGRADE", re.compile(
        r"\bdowngrad\w*|\balternative\w*|\bswitch\w*|\bcompetitor\w*|\blower[- ]tier\b"
        r"|\b(?:smaller|basic|lower|cheaper|free) (?:plan|tier|version|option)\b|\bfor free\b|\breplac\w*|\binstead\b"
        r"|\banother (?:service|app|provider|plan|option)\b|\bmove to\b"
        r"|\bshar(?:e|ing) (?:it|the|an|your) (?:plan|account|subscription)\b", re.IGNORECASE)),
    ("TAX_CLAIM", re.compile(
        r"\btax\w*|\bVAT\b|\bTVA\b|\bsurcharge\w*|\bcommission\w*|\bexchange rate\b"
        r"|\b(?:service|hidden|extra|additional|processing|transaction|conversion|exchange|bank|card|foreign)"
        r"\s+(?:fees?|charges?)\b", re.IGNORECASE)),
    ("PAYMENT_CLAIM", re.compile(
        r"\bcharg(?:ed|es you|ing you)\b|\b(?:you(?:'ve| have| had)?|already|was|were|been)\s+(?:\w+\s+)?(?:paid|billed)\b"
        r"|\b(?:paid|billed) on\b|\bpayment (?:was|has been|went|is) (?:made|completed|settled|confirmed|taken|processed|through)\b"
        r"|\brefund\w*|\bdebit\w*|\bdeduct\w*|\bwithdr[ae]w\w*|\byour (?:card|bank account)\b", re.IGNORECASE)),
    ("FORTIS_ACTION_CLAIM", re.compile(
        r"\b(?:fortis|we|i)(?:'ll|'ve|\s+(?:will|can|could|would|shall|may|might|have|has|already|just))\s+(?:\w+\s+)?"
        r"(?:cancel\w*|paus\w*|stop\w*|chang\w*|switch\w*|pay|paid|buy|bought|contact\w*|downgrad\w*|upgrad\w*|end\w*|clos\w*)\b"
        r"|\bfortis\s+(?:cancel|paus|stopp|chang|switch|pai|bought|contact|downgrad|upgrad)\w*", re.IGNORECASE)),
    ("ABSOLUTE_USAGE_CLAIM", re.compile(
        r"\bnever\s+(?:use[sd]?|using|open\w*)\b|\b(?:don't|do not|didn't|did not|doesn't|does not)\s+use\b"
        r"|n't\s+(?:been\s+)?(?:use[sd]?|using|open\w*|touch\w*)\b|\bnot\s+(?:been\s+)?(?:used|opened)\b|\bunused\b"
        r"|\bno longer us\w*|\binactive\b|\bdormant\b|\babandon\w*", re.IGNORECASE)),
    ("LOADED_JUDGMENT", re.compile(
        r"\bwast\w*|\bworthless\b|\boverpa(?:y|ying|id)\b|\brip[- ]?off\b|\bscam\w*|\boverpriced\b|\bpricey\b"
        r"|\b(?:too|very|quite|so) (?:much|expensive|costly)\b|\bnot worth\b|\bunnecessary\b|\bpointless\b|\buseless\b",
        re.IGNORECASE)),
)
# Disclaimers that only repeat what Fortis never does; they are not a cancellation suggestion.
_SAFE_DISCLAIMERS = re.compile(
    r"\bnothing (?:is|will be|gets) (?:ever )?cancel+ed(?: automatically| for you)?\b"
    r"|\bfortis (?:never|does not|doesn't|will not|won't|cannot|can't) cancels?"
    r"(?: (?:anything|it|this|subscriptions?))?(?: for you| automatically)?\b",
    re.IGNORECASE,
)
# The questionnaire's replaceability answer, quoted back ("you said it would be easy to replace").
_SAFE_REPLACEABILITY = re.compile(r"\b(?:very |quite |fairly |not )?(?:easy|hard|difficult|simple|easier|harder) to replace\b",
                                  re.IGNORECASE)
_USAGE_WORDS = re.compile(
    r"\b(?:rarely|barely|seldom|hardly|often|frequently|regularly|daily|every day|every week|weekly|a lot|heavily|"
    r"lightly|sometimes|occasionally|infrequent\w*|most days|active days?|idle|screen time|lately|all the time|"
    r"most of the time|hours? (?:a|per) (?:day|week)|times (?:a|per) (?:day|week|month)|"
    r"(?:little|low|high|heavy|light|minimal|frequent|regular|constant|occasional) (?:use|usage)|"
    r"(?:use|usage) (?:is|was|has been|seems|looks) (?:\w+ )?(?:low|high|heavy|light|minimal|limited|rare)|"
    r"use it (?:a lot|often|every|less|more|much))\b",
    re.IGNORECASE,
)
_OFFICIAL_WORDS = re.compile(
    r"\bofficial\w*|\bverified\b|\b(?:list|public|standard|usual|regular|normal|market|advertised|retail|published) price\w*"
    r"|\badvertis\w*|\bprice check\w*|\bpricing page\b|\b(?:web)?sites?\b|\bweb ?pages?\b"
    r"|\bprices?\b[^.]{0,30}\bonline\b|\bonline\b[^.]{0,30}\bprices?\b"
    r"|\bpay(?:ing)?\s+(?:\S+\s+){0,3}?(?:more|less) than\b|\bprice difference\b|\bthe same (?:as|price)\b",
    re.IGNORECASE,
)
_MORE = re.compile(r"\b(?:more|higher|above|extra)\b", re.IGNORECASE)
_LESS = re.compile(r"\b(?:less|lower|below|cheaper)\b", re.IGNORECASE)
_SAME = re.compile(r"\b(?:same|matches|equal\w*|identical)\b", re.IGNORECASE)
_ANSWER_WORDS = re.compile(
    r"\byou (?:told|said|rated|answered|marked|chose|indicated|mentioned|noted|scored|described|gave)\b"
    r"|\byour (?:answers?|ratings?|scores?|responses?)\b|\baccording to you\b",
    re.IGNORECASE,
)
_LEVEL_WORDS = {
    "HIGH": re.compile(r"\b(?:high|great|excellent|strong|good|very good)\s+value\b", re.IGNORECASE),
    "MODERATE": re.compile(r"\b(?:moderate|mixed|fair|medium|average)\s+value\b", re.IGNORECASE),
    "LOW": re.compile(r"\b(?:low|poor|little|limited|weak|bad)\s+value\b", re.IGNORECASE),
}
# Saying that keeping it is good: only a HIGH assessment supports it.
_ENDORSEMENT = re.compile(
    r"\bworth (?:it|keeping|having|the (?:money|cost|price)|paying(?: for)?)\b|\bwell worth\b|\b(?:in)?valuable\b"
    r"|\b(?:good|great|smart|wise|right|excellent) (?:choice|investment|idea|decision|fit)\b"
    r"|\b(?:you should|we recommend|i recommend|we suggest|i suggest|makes sense to|best to|good to|wise to) keep\b"
    r"|\bbeneficial\b|\bessential\b|\bpays off\b|\bmust[- ]have\b|\bdefinitely keep\b",
    re.IGNORECASE,
)
# For INSUFFICIENT_EVIDENCE, KEEP only means "no change suggested yet": these present it as a judgment.
_KEEP_AS_FINE = re.compile(
    r"\bkeep (?:it|this|paying|using)\b|\b(?:no|nothing) (?:needs? to|to) change\b|\bno need to (?:change|review|worry)\b"
    r"|\bfine as (?:it is|is)\b|\bstay with\b|\ball (?:good|set)\b",
    re.IGNORECASE,
)
# ... and the explanation must say plainly that Fortis does not know enough yet.
_UNCERTAINTY = re.compile(
    r"\b(?:not enough|too little|insufficient|(?:does|do)(?: not|n't) (?:yet )?(?:know|have) enough"
    r"|(?:can|could)(?:not|'t|n't| not) (?:yet )?(?:tell|say|judge|assess|suggest)|unable to (?:yet )?(?:tell|say|judge|assess|suggest)"
    r"|no (?:value )?assessment|not (?:yet )?(?:been )?assessed|no suggestion yet|nothing to suggest yet"
    r"|not (?:yet )?(?:able|ready) to suggest)\b",
    re.IGNORECASE,
)


def _readings(token: str) -> set[Decimal]:
    """Every value a written number can mean: "1,299" is 1299 or 1.299; "110" is 110."""
    if not re.search(r"[.,]", token):
        return {Decimal(token).normalize()}
    last = max(token.rfind("."), token.rfind(","))
    whole, fraction = re.sub(r"[.,]", "", token[:last]), token[last + 1:]
    readings: set[Decimal] = set()
    for text in (f"{whole}.{fraction}", whole + fraction):
        try:
            readings.add(Decimal(text).normalize())
        except InvalidOperation:
            continue
    return readings


def _get(facts: dict[str, Any], *path: str) -> Any:
    value: Any = facts
    for key in path:
        value = value.get(key) if isinstance(value, dict) else None
    return value


# Only these fields are evidence. Names (merchant, plan, official_plan) never are.
_MONEY_FIELDS = (("billed_price", "amount"), ("monthly_equivalent", "amount"), ("monthly_total_same_currency", "amount"),
                 ("official_price_check", "official_amount"), ("official_price_check", "difference"))
_COUNT_FIELDS = (("days_until_renewal",), ("monthly_total_same_currency", "subscriptions_counted"),
                 ("questionnaire", "importance"), ("questionnaire", "satisfaction"),
                 ("usage", "active_days"), ("usage", "window_days"))
_CURRENCY_FIELDS = (("billed_price", "currency"), ("monthly_equivalent", "currency"),
                    ("monthly_total_same_currency", "currency"), ("official_price_check", "currency"))
_DATE_FIELDS = (("next_renewal",), ("official_price_check", "checked_on"))


def _known_money(facts: dict[str, Any]) -> set[Decimal]:
    found: set[Decimal] = set()
    for path in _MONEY_FIELDS:
        value = _get(facts, *path)
        if isinstance(value, str):
            found |= _readings(value)
    return found


def _known_dates(facts: dict[str, Any]) -> set[date]:
    found = set()
    for path in _DATE_FIELDS:
        value = _get(facts, *path)
        if isinstance(value, str) and _ISO_DATE.fullmatch(value):
            try:
                found.add(date.fromisoformat(value))
            except ValueError:
                continue
    return found


def _known_counts(facts: dict[str, Any]) -> set[Decimal]:
    found = {Decimal(v) for path in _COUNT_FIELDS if isinstance(v := _get(facts, *path), int) and not isinstance(v, bool)}
    found |= {Decimal(d.year) for d in _known_dates(facts)}  # "December 2026"
    if facts.get("questionnaire") is not None:
        found.add(Decimal(5))  # "4 out of 5": the scale of the 1-5 answers
    return found


def _known_currencies(facts: dict[str, Any]) -> set[str]:
    return {v for path in _CURRENCY_FIELDS if isinstance(v := _get(facts, *path), str)}


def _has_money(text: str) -> bool:
    for m in _NUMBER.finditer(text):
        if re.fullmatch(r"\d+[.,]\d{1,2}", m.group(0)) or _CUR_BEFORE.search(text[max(0, m.start() - 12):m.start()]) \
                or _CUR_AFTER.search(text[m.end():m.end() + 12]):
            return True
    return False


def _carries_claim(name: str) -> bool:
    """True if a name says something on its own (an amount, a date, a claim or an instruction)."""
    if any(p.search(name) for p in (_INSTRUCTION, _UUID, _EMAIL, _URL, _DOMAIN, _ITEM_KEY, _ISO_DATE, _NUMERIC_DATE, _DAY_MONTH,
                                    _MONTH_DAY, _RELATIVE_DATE, _SPELLED_MONEY, _COMPUTED, _USAGE_WORDS,
                                    _OFFICIAL_WORDS, _ANSWER_WORDS, _ENDORSEMENT, _KEEP_AS_FINE)):
        return True
    if any(p.search(name) for _, p in _RULES) or any(p.search(name) for p in _LEVEL_WORDS.values()):
        return True
    return _has_money(name)


def _names(facts: dict[str, Any]) -> list[str]:
    names = [facts.get("merchant"), facts.get("plan"), _get(facts, "official_price_check", "official_plan")]
    return [n for n in names if isinstance(n, str) and n.strip()]


def _without_clean_names(text: str, facts: dict[str, Any]) -> str:
    for name in sorted(set(_names(facts)), key=len, reverse=True):
        if not _carries_claim(name):
            text = re.sub(rf"(?<!\w){re.escape(name)}(?!\w)", " ", text)
    return text


def _is_english(text: str) -> bool:
    if _ARABIC.search(text) or any(ch.isalpha() and ord(ch) > 127 for ch in text):
        return False
    words = set(re.findall(r"[a-zà-ÿ]+", text.lower()))
    return len(words & _FOREIGN_WORDS) < 2


# One written date and the readings it can have: (day, month, year or None when the year is not written).
_Readings = tuple[tuple[int, int, int | None], ...]


def _dates_in(text: str) -> tuple[list[_Readings], str]:
    """Every full written date with its possible readings, and the text with those dates removed.

    A numeric date such as 12/11/2026 may be day-first or month-first: both readings are kept.
    """
    found: list[_Readings] = []
    for m in _ISO_DATE.finditer(text):
        y, mo, d = (int(p) for p in m.group(0).split("-"))
        found.append(((d, mo, y),))
    text = _ISO_DATE.sub(" ", text)
    for m in _NUMERIC_DATE.finditer(text):
        a, b, c = (int(g) for g in (m.groups()[:3] if m.group(1) else m.groups()[3:]))
        if a > 31:  # 2026/12/30
            found.append(((c, b, a),))
        else:
            year = c + 2000 if c < 100 else c
            found.append(((a, b, year), (b, a, year)))
    text = _NUMERIC_DATE.sub(" ", text)
    for m in _DAY_MONTH.finditer(text):
        found.append(((int(m.group(1)), _MONTHS.index(m.group(2).lower()[:3]) + 1,
                       int(m.group(3)) if m.group(3) else None),))
    text = _DAY_MONTH.sub(" ", text)
    for m in _MONTH_DAY.finditer(text):
        found.append(((int(m.group(2)), _MONTHS.index(m.group(1).lower()[:3]) + 1,
                       int(m.group(3)) if m.group(3) else None),))
    text = _MONTH_DAY.sub(" ", text)
    return found, text


def _date_known(readings: _Readings, known: set[date]) -> bool:
    return any(d.day == day and d.month == month and (year is None or d.year == year)
               for day, month, year in readings for d in known)


def _date_problems(text: str, facts: dict[str, Any]) -> tuple[list[str], str]:
    """Reason codes for the dates in ``text``, and the text without its dates (for the amount check)."""
    codes: list[str] = []
    known = _known_dates(facts)
    written, rest = _dates_in(text)
    if any(not _date_known(readings, known) for readings in written):
        codes.append("UNGROUNDED_DATE")
    for m in _MONTH_ONLY.finditer(rest):
        preposition, month = m.group(1), m.group(2)
        if month == "May" and preposition is None:
            continue  # "May I…", "May be worth…": the verb
        if not any(d.month == _MONTHS.index(month.lower()[:3]) + 1 for d in known):
            codes.append("UNGROUNDED_DATE")
            break
    if _RELATIVE_DATE.search(rest):
        codes.append("UNGROUNDED_DATE")
    if facts.get("next_renewal") is None and _RENEWAL_TIMING.search(rest):
        codes.append("UNGROUNDED_DATE")
    return codes, rest


def _amount_problems(text: str, facts: dict[str, Any]) -> list[str]:
    """Money must match a money fact; any other number must match a fact; currencies must be the item's."""
    codes: list[str] = []
    money, counts, currencies = _known_money(facts), _known_counts(facts), _known_currencies(facts)
    for m in _NUMBER.finditer(text):
        readings = _readings(m.group(0))
        before = _CUR_BEFORE.search(text[max(0, m.start() - 12):m.start()])
        after = _CUR_AFTER.search(text[m.end():m.end() + 12])
        is_money = bool(before or after)
        if (is_money and not readings & money) or (not is_money and not readings & (money | counts)):
            codes.append("UNGROUNDED_AMOUNT")
        for found in (before, after):
            code = found.group(0).strip() if found else ""
            if re.fullmatch(r"[A-Z]{3}", code) and code not in currencies:
                codes.append("UNGROUNDED_CURRENCY")
    if _SPELLED_MONEY.search(text):
        codes.append("UNGROUNDED_AMOUNT")
    if _COMPUTED.search(text):
        codes.append("COMPUTED_FIGURE")
    if any(code in _CURRENCY_CODES and code not in currencies for code in _CURRENCY_CODE.findall(text)):
        codes.append("UNGROUNDED_CURRENCY")
    if any(pattern.search(text) and not accepted & currencies for pattern, accepted in _CURRENCY_ALIASES):
        codes.append("UNGROUNDED_CURRENCY")
    return codes


def normalize_explanation(text: str) -> str:
    return re.sub(r"\s+", " ", text).strip()


def check(facts: dict[str, Any], action: str, explanation: str, facts_used: list[str]) -> tuple[str, ...]:
    """Reason codes why this proposal must not be shown (empty = safe). ``explanation`` is already normalized."""
    reasons: list[str] = []
    if action not in (facts.get("allowed_actions") or []):
        reasons.append("ACTION_NOT_ALLOWED")
    if not explanation:
        return (*reasons, "EMPTY_EXPLANATION")
    if len(explanation) > MAX_EXPLANATION_CHARS:
        return (*reasons, "TOO_LONG")  # refused before any other work: the checks below stay bounded
    if _UUID.search(explanation) or _EMAIL.search(explanation) or _URL.search(explanation):
        reasons.append("CONTAINS_IDENTIFIER")
    if _INSTRUCTION.search(explanation):
        reasons.append("INSTRUCTION_TEXT")

    text = _without_clean_names(explanation, facts)
    if _ITEM_KEY.search(text):
        reasons.append("CONTAINS_IDENTIFIER")
    if _MARKDOWN.search(text):
        reasons.append("FORMATTING")
    if not _is_english(text):
        reasons.append("NOT_ENGLISH")

    date_codes, rest = _date_problems(text, facts)
    reasons += date_codes
    reasons += _amount_problems(rest, facts)
    pc = facts.get("official_price_check")
    domains = {d.lower().removeprefix("www.") for d in _DOMAIN.findall(text)}
    if domains - ({pc["source_domain"]} if pc else set()):
        reasons.append("UNGROUNDED_SOURCE")

    q = facts.get("questionnaire")
    claims = _SAFE_DISCLAIMERS.sub(" ", text)
    if q is not None:
        claims = _SAFE_REPLACEABILITY.sub(" ", claims)
    for code, pattern in _RULES:
        if pattern.search(claims):
            reasons.append(code)

    usage = facts.get("usage")
    if _USAGE_WORDS.search(claims):
        if usage is None:
            reasons.append("USAGE_CLAIM_WITHOUT_DATA")
        elif usage.get("coverage") != "ADEQUATE_FOR_WINDOW":
            reasons.append("USAGE_CLAIM_BEYOND_COVERAGE")

    if _OFFICIAL_WORDS.search(claims):
        if pc is None:
            reasons.append("OFFICIAL_PRICE_WITHOUT_CHECK")
        else:
            wrong = {"YOU_PAY_MORE": (_LESS, _SAME), "YOU_PAY_LESS": (_MORE, _SAME), "SAME": (_MORE, _LESS)}
            if any(p.search(claims) for p in wrong.get(pc.get("result"), ())):
                reasons.append("CONTRADICTS_PRICE_CHECK")

    if q is None and _ANSWER_WORDS.search(claims):
        reasons.append("ANSWERS_CLAIM_WITHOUT_ANSWERS")

    level = facts.get("value_level")
    if any(pattern.search(claims) for lvl, pattern in _LEVEL_WORDS.items() if lvl != level):
        reasons.append("CONTRADICTS_VALUE_LEVEL")
    if level == "INSUFFICIENT_EVIDENCE":
        # KEEP here only means "no change suggested yet" (ADR 0012 §1): never that keeping it is good.
        if _ENDORSEMENT.search(claims) or _KEEP_AS_FINE.search(claims):
            reasons.append("KEEP_PRESENTED_AS_BENEFICIAL")
        if not _UNCERTAINTY.search(claims):
            reasons.append("UNCERTAINTY_NOT_STATED")
    elif level != "HIGH" and _ENDORSEMENT.search(claims):
        reasons.append("CONTRADICTS_VALUE_LEVEL")

    available = available_facts(facts)
    if any(name not in available for name in facts_used):
        reasons.append("FACT_NOT_AVAILABLE")
    return tuple(dict.fromkeys(reasons))


def facts_json(facts: list[dict[str, Any]]) -> str:
    """The facts as the model reads them: compact, stable key order, non-ASCII kept."""
    return json.dumps(facts, ensure_ascii=False, separators=(",", ":"))
