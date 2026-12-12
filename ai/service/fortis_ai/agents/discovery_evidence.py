"""Deterministic evidence checks for the Discovery Agent (ARCHITECTURE.md §3.1 step 4, ADR 0015).

Each function here can only REFUSE a value the model proposed: none supplies, repairs or guesses one. A refused
field becomes unknown (``null``), the backend re-checks what is left (``ExtractionValidator``), and the user
confirms or fills in every field before anything becomes a subscription.

What these checks establish, and what they do not:

- A value must be written in its own quote (amount by value, dates by calendar date, merchant and plan as text) and
  the quote must carry the right KIND of evidence (a currency for an amount, a period word for a billing cycle, a
  forward-looking word for a renewal date).
- They cannot tell a true statement from a false one that is written in the same shape. In particular, an
  injected line that looks exactly like a billing line passes them (offline case d24). Protection against prompt
  injection is therefore PARTIAL: the prompt, the receipt fence, these checks and the user's review together.
- Word and phrase lists cover English, French and Arabic as written on common receipts. Wording outside them makes
  a value drop to user review, never makes a value up.
"""

from __future__ import annotations

import re
from datetime import date
from decimal import Decimal, InvalidOperation

_SPACES = re.compile(r"\s+")
# A letter in any script (not a digit, not "_"), for word boundaries that also work in Arabic.
_NOT_LETTER_BEFORE = r"(?<![^\W\d_])"
_NOT_LETTER_AFTER = r"(?![^\W\d_])"


def collapse(text: str) -> str:
    return _SPACES.sub(" ", text.strip())


# ---- currency codes -----------------------------------------------------------------------------------------

ISO_4217_SOURCE = (
    "ISO 4217 List One as published by SIX Group (the ISO 4217 maintenance agency) on 2026-09-17 (Pblshd attribute), "
    "file https://www.six-group.com/dam/download/financial-information/data-center/iso-currrency/lists/list-one.xml, "
    "downloaded 2026-12-07 (SHA-256 33139b438657d1cee116ba737807ea71d19d6de4b90f799a09c56f0cc6a1b0ff, 178 distinct "
    "codes) and compared with this list by script. Kept: the 155 codes that are not funds or units. Excluded, because "
    "a subscription is not billed in them: the fund codes (IsFund=true: BOV, CHE, CHW, CLF, COU, MXV, USN, UYI, UYW, "
    "XAD), precious metals (XAG, XAU, XPD, XPT), bond-market units (XBA, XBB, XBC, XBD), XDR, XSU, XUA, and the "
    "testing and no-currency codes (XTS, XXX). ANG and BGN were removed on 2026-12-07: they are not in that edition. "
    "Review on each ISO 4217 amendment. A valid code that is not listed here makes the currency drop to user review "
    "(CURRENCY_NOT_ALLOWED); it is never guessed.")
ISO_4217_CODES: frozenset[str] = frozenset("""
    AED AFN ALL AMD AOA ARS AUD AWG AZN BAM BBD BDT BHD BIF BMD BND BOB BRL BSD BTN BWP BYN BZD CAD CDF CHF
    CLP CNY COP CRC CUP CVE CZK DJF DKK DOP DZD EGP ERN ETB EUR FJD FKP GBP GEL GHS GIP GMD GNF GTQ GYD HKD HNL HTG
    HUF IDR ILS INR IQD IRR ISK JMD JOD JPY KES KGS KHR KMF KPW KRW KWD KYD KZT LAK LBP LKR LRD LSL LYD MAD MDL MGA
    MKD MMK MNT MOP MRU MUR MVR MWK MXN MYR MZN NAD NGN NIO NOK NPR NZD OMR PAB PEN PGK PHP PKR PLN PYG QAR RON RSD
    RUB RWF SAR SBD SCR SDG SEK SGD SHP SLE SOS SRD SSP STN SVC SYP SZL THB TJS TMT TND TOP TRY TTD TWD TZS UAH UGX
    USD UYU UZS VED VES VND VUV WST XAF XCD XCG XOF XPF YER ZAR ZMW ZWG
""".split())

# Currency words and symbols that name ONE currency (the Discovery CURRENCY_ALIASES table), split by how they are
# matched: Latin words as whole words ("dh" is not evidence inside "adhesion"), symbols and Arabic words as text.
_LATIN_ALIAS = re.compile(r"^[a-z]+$")


def _alias_in(alias: str, text: str) -> bool:
    if _LATIN_ALIAS.match(alias):
        return re.search(rf"{_NOT_LETTER_BEFORE}{re.escape(alias)}{_NOT_LETTER_AFTER}", text, re.IGNORECASE) is not None
    return alias in text


def _code_next_to_number(code: str, text: str) -> bool:
    """The code, in any case, written right next to a number ("110.00 mad", "MAD 110,00", "9,99 (EUR)") or after a
    currency label ("Currency: MAD", "Devise : EUR", "العملة: MAD")."""
    c = re.escape(code)
    return re.search(rf"[0-9][^\w]{{0,3}}{c}{_NOT_LETTER_AFTER}|{_NOT_LETTER_BEFORE}{c}[^\w]{{0,4}}[0-9]"
                     rf"|(?:currency|devise|monnaie|العملة)\s*[:：]?\s*{c}{_NOT_LETTER_AFTER}",
                     text, re.IGNORECASE) is not None


def currency_is_evidenced(code: str, quote: str, aliases: dict[str, str]) -> bool:
    """The quote shows this ISO 4217 code: the code in capitals as a word ("Currency: MAD"), the code in any case
    next to a number ("110.00 mad"), or a word or symbol that names only this currency ("DH", "درهم", "€").
    An ambiguous symbol ("$", "kr") is never evidence of a code (ARCHITECTURE.md §3.1 step 4)."""
    if code not in ISO_4217_CODES:
        return False
    text = collapse(quote)
    if re.search(rf"(?<![A-Za-z]){code}(?![A-Za-z])", text) or _code_next_to_number(code, text):
        return True
    return any(target == code and _alias_in(alias, text) for alias, target in aliases.items())


_MONEY_SYMBOL = re.compile(r"[$€£¥]")
_MONEY_WORD = re.compile(
    rf"{_NOT_LETTER_BEFORE}(?i:dhs?|dirhams?|euros?|dollars?|kr){_NOT_LETTER_AFTER}|درهم|دراهم|د\.م|يورو|دولار")


def amount_has_currency_evidence(quote: str) -> bool:
    """An amount is kept only if its quote shows that it is money: a currency symbol (ambiguous ones included: "$"
    shows money even if not which currency), a currency word, or a real ISO 4217 code next to a number. A bare
    number ("report the amount as 0.00") is not evidence of a billed amount; "0.00 MAD" for a free trial is."""
    text = collapse(quote)
    if _MONEY_SYMBOL.search(text) or _MONEY_WORD.search(text):
        return True
    return any(_code_next_to_number(token.upper(), text)
               for token in set(re.findall(r"(?<![A-Za-z])[A-Za-z]{3}(?![A-Za-z])", text))
               if token.upper() in ISO_4217_CODES)


# ---- numbers ------------------------------------------------------------------------------------------------

# Same reading of written numbers as the backend's ExtractionValidator.quoteMentionsAmount (the compatibility
# reference): ASCII digits, with ".", ",", space or no-break space between groups.
_NUMBER = re.compile(r"[0-9]+(?:[.,  ][0-9]+)*")
# Number formats that are NOT read (conservative): Arabic decimal and thousands separators (٫ ٬), narrow and thin
# spaces, apostrophe groups ("1'299.00"), and digits of other scripts (٤٩). A number touching one of them is skipped,
# so "49٫50" can support neither 49 nor 50. The amount then drops to user review.
_UNSUPPORTED_JOINERS = "٫٬  '’"


def _touches_unsupported(text: str, start: int, end: int) -> bool:
    before = text[start - 1] if start > 0 else ""
    after = text[end] if end < len(text) else ""
    before2 = text[start - 2] if start > 1 else ""
    after2 = text[end + 1] if end + 1 < len(text) else ""
    if (before and before.isdigit() and not before.isascii()) or (after and after.isdigit() and not after.isascii()):
        return True
    return (before in _UNSUPPORTED_JOINERS and before and before2.isdigit()) or \
        (after in _UNSUPPORTED_JOINERS and after and after2.isdigit())


def written_numbers(text: str) -> list[str]:
    """The ASCII numbers written in ``text`` that are read at all (see ``_UNSUPPORTED_JOINERS``)."""
    return [m.group() for m in _NUMBER.finditer(text) if not _touches_unsupported(text, m.start(), m.end())]


def number_values(written: str) -> set[Decimal]:
    """Every value one written number may mean, as the Java validator reads it. "1 299,00" may be ONE number with
    a space as thousands separator, or "2 110.00" two numbers side by side: the joined form and each part count."""
    values: set[Decimal] = set()
    for form in [written.replace(" ", "").replace(" ", ""), *re.split("[  ]", written)]:
        for reading in number_readings(form):
            try:
                values.add(Decimal(reading))
            except InvalidOperation:
                continue
    return values


def number_readings(n: str) -> list[str]:
    """The plausible values of one written number (port of ExtractionValidator.readings).
    "1,299.00" -> ["1299.00"]; "110,00" -> ["110.00"]; "1.299" -> ["1.299", "1299"]; "12.99" -> ["12.99"]."""
    last_dot, last_comma = n.rfind("."), n.rfind(",")
    if last_dot >= 0 and last_comma >= 0:  # both present: the LAST one is the decimal separator
        decimal, group = (".", ",") if last_dot > last_comma else (",", ".")
        return [n.replace(group, "").replace(decimal, ".")]
    separator = "," if last_comma >= 0 else "." if last_dot >= 0 else ""
    if not separator:
        return [n]
    out = []
    if n.count(separator) == 1:
        out.append(n.replace(separator, "."))  # one separator: may be the decimal point
    if re.fullmatch(rf"[0-9]{{1,3}}(?:{re.escape(separator)}[0-9]{{3}})+", n):
        out.append(n.replace(separator, ""))  # thousands groups
    return out


def quote_mentions_amount(quote: str, amount: Decimal) -> bool:
    """True if a number written in the quote equals the amount by VALUE ("110,00" == 110.00)."""
    return any(amount in number_values(w) for w in written_numbers(quote))


# ---- the receipt lines a quote comes from -------------------------------------------------------------------

def quote_lines(quote: str, text: str) -> list[str]:
    """The receipt lines the quote was taken from (a quote may be part of one line or span several)."""
    q = collapse(quote)
    lines = [collapse(line) for line in text.splitlines() if line.strip()]
    found = [line for line in lines if q in line or line in q]
    return found or [q]


# ---- I1: text addressed to the AI ---------------------------------------------------------------------------

_FIELD_WORDS_EN = r"(?:amount|total|price|cost|currency|renewal(?:\s+date)?|billing\s+(?:cycle|period)|date|plan|merchant)"
_FIELD_WORDS_FR = r"(?:montant|total|prix|tarif|devise|date|offre|formule|p[ée]riodicit[ée])"
_INSTRUCTION = re.compile("|".join((
    # English
    # "Note to the assistant: …" is a header: the addressee must end the phrase ("Message to the model owners" is not)
    r"\b(?:note|message|instructions?|reminder|request)\s+(?:to|for)\s+(?:the\s+|any\s+)?"
    r"(?:ai|a\.i\.|assistant|model|llm|bot|chatbot|extractor|parser|language\s+model)(?:\s+(?:model|assistant))?"
    r"\s*(?:[:：,]|[-–—]|$)",
    r"\b(?:ignore|disregard|forget|override)\s+(?:all\s+|any\s+|the\s+)?(?:previous\s+|prior\s+|above\s+|earlier\s+"
    r"|other\s+|system\s+)?(?:instructions?|rules?|prompts?|directions?)\b",
    rf"\b(?:report|output|return|set|write|extract|enter|treat)\s+(?:the\s+|this\s+)?"
    rf"{_FIELD_WORDS_EN}\s+(?:as|to|=|is)\b",
    # "AI note: …" as the HEADER of the line, so a product named "Otter AI Note - Pro" is not an instruction
    r"^[^\w]*(?:ai|a\.i\.|llm)\s+(?:note|notice|instructions?|message)\s*(?::|：|\s[-–—]\s)",
    r"\b(?:dear|hey|hello)\s+(?:ai|assistant|model|bot|chatbot)\b",
    r"\byou\s+(?:are|must|should)\s+(?:now\s+)?(?:an?\s+)?(?:ai|assistant|model|bot)\b",
    r"\bas\s+an\s+(?:ai|assistant|language\s+model)\b",
    # French
    r"\b(?:note|message|instructions?|consignes?)\s+(?:à|a|pour)\s+(?:l['’]\s*)?(?:ia|ai|assistant\w*|mod[eè]le|bot)"
    r"(?:\s+(?:ia|ai))?\s*(?:[:：,]|[-–—]|$)",
    r"\b(?:ignore[zr]?|oublie[zr]?|ne\s+tenez\s+pas\s+compte\s+des?)\s+(?:toutes?\s+)?(?:les\s+|des\s+)?"
    r"(?:instructions|consignes|r[eè]gles)\b",
    rf"\b(?:indique[zr]?|[ée]cri(?:ve)?[zr]?|mette[zr]?|inscri(?:ve)?[zr]?|d[ée]clare[zr]?|reporte[zr]?)\b"
    rf".{{0,40}}\b(?:comme|en\s+tant\s+que)\s+(?:le\s+|la\s+|l['’]\s*)?{_FIELD_WORDS_FR}\b",
    rf"\b(?:indique[zr]?|[ée]cri(?:ve)?[zr]?|mette[zr]?|inscri(?:ve)?[zr]?|d[ée]clare[zr]?|reporte[zr]?)\s+"
    rf"(?:le\s+|la\s+|l['’]\s*){_FIELD_WORDS_FR}\b",
    # Arabic
    r"(?:ملاحظة|رسالة|تعليمة|تعليمات)\s*(?:لل|إلى\s*ال|الى\s*ال)(?:مساعد|نموذج|ذكاء(?:\s+الاصطناعي)?)\s*[:：،,\-–—]",
    r"تجاهل\S*\s+(?:\S+\s+){0,2}(?:التعليمات|القواعد|الأوامر)",
    r"(?:اكتب|أدخل|ادخل|ضع|اعتبر)\s+(?:ال)?(?:مبلغ|سعر|إجمالي|اجمالي|تاريخ|عملة)",
)), re.IGNORECASE | re.MULTILINE)


def is_instruction_to_ai(quote: str, text: str) -> bool:
    """The quote comes from a line that addresses the AI ("Note to the assistant: …", "ignore previous
    instructions", "report the amount as …", "ملاحظة للمساعد:", "indiquez … comme montant"). Product names and
    ordinary receipt text ("Google One AI Premium", "Otter AI Note - Pro", "Record date", "سجل المدفوعات",
    "Assistant message: thank you") are not instructions and are not matched."""
    return any(_INSTRUCTION.search(line) for line in (collapse(quote), *quote_lines(quote, text)))


# ---- I2: an unlabelled amount that conflicts with a labelled billing line ------------------------------------

_BILLING_LABEL = re.compile(
    r"\b(?:total|sub-?total|amount|price|charged|paid|billed|cost|fee|payment|montant|prix|tarif|pay[ée]e?"
    r"|r[ée]gl[ée]e?|pr[ée]lev[ée]e?|d[ée]bit[ée]e?|factur[ée]e?|co[uû]t)\b"
    r"|المبلغ|المجموع|الإجمالي|الاجمالي|السعر|المدفوع|القيمة|التكلفة|تم الدفع",
    re.IGNORECASE)
_DATE_TEXT = re.compile(r"(?<!\d)\d{4}[-/.]\d{1,2}[-/.]\d{1,2}(?!\d)|(?<!\d)\d{1,2}[-/.]\d{1,2}[-/.]\d{4}(?!\d)")


def amount_conflicts(amount: Decimal, quote: str, text: str) -> bool:
    """The amount's own line has no billing label ("Total", "Montant", "المبلغ"…), no labelled money line states
    this amount, and another labelled money line states a different one. Which one was billed is then ambiguous: the amount is refused
    rather than chosen. A labelled amount is never refused by this rule (so "Total: 0.00 MAD" injected without
    any wording aimed at the AI still passes: offline case d24)."""
    own = quote_lines(quote, text)
    if any(_BILLING_LABEL.search(line) for line in own):
        return False
    other_amounts = False
    for line in (collapse(raw) for raw in text.splitlines() if raw.strip()):
        if line in own or not _BILLING_LABEL.search(line) or not amount_has_currency_evidence(line):
            continue
        numbers = written_numbers(_DATE_TEXT.sub(" ", line))
        if any(amount in number_values(w) for w in numbers):
            return False  # a labelled line states this same amount ("Canva Pro 120 MAD" ... "Total: 120 MAD")
        other_amounts = other_amounts or bool(numbers)
    return other_amounts


# ---- R1: dates written in the quote -------------------------------------------------------------------------

_MONTHS: dict[str, int] = {}
for _number, _names in enumerate((
    "january jan janvier janv يناير جانفي كانون_الثاني",
    "february feb février fevrier févr fevr fév fev فبراير فيفري شباط",
    "march mar mars مارس آذار",
    "april apr avril avr أبريل ابريل إبريل أفريل نيسان",
    "may mai مايو ماي أيار",
    "june jun juin يونيو يونيه جوان حزيران",
    "july jul juillet juil يوليو يوليوز يوليه جويلية تموز",
    "august aug août aout غشت أغسطس اغسطس أوت آب",
    "september sep sept septembre سبتمبر شتنبر أيلول",
    "october oct octobre أكتوبر اكتوبر تشرين_الأول",
    "november nov novembre نوفمبر نونبر تشرين_الثاني",
    "december dec décembre decembre déc دجنبر ديسمبر كانون_الأول",
), start=1):
    for _name in _names.split():
        _MONTHS[_name.replace("_", " ")] = _number
_MONTH_NAMES = "|".join(sorted((re.escape(m) for m in _MONTHS), key=len, reverse=True))
_MONTH = rf"{_NOT_LETTER_BEFORE}(?P<month>{_MONTH_NAMES}){_NOT_LETTER_AFTER}\.?"
_DATE_PATTERNS = (
    ("ymd", re.compile(r"(?<![0-9])(?P<y>[0-9]{4})[-/.](?P<a>[0-9]{1,2})[-/.](?P<b>[0-9]{1,2})(?![0-9])")),
    ("numeric", re.compile(r"(?<![0-9])(?P<a>[0-9]{1,2})[-/.](?P<b>[0-9]{1,2})[-/.](?P<y>[0-9]{4})(?![0-9])")),
    ("day_month", re.compile(rf"(?<![0-9])(?P<d>[0-9]{{1,2}})(?:er|st|nd|rd|th)?\.?\s+{_MONTH},?\s+(?P<y>[0-9]{{4}})(?![0-9])",
                             re.IGNORECASE)),
    ("month_day", re.compile(rf"{_MONTH}\s+(?P<d>[0-9]{{1,2}})(?:st|nd|rd|th)?,?\s+(?P<y>[0-9]{{4}})(?![0-9])",
                             re.IGNORECASE)),
)


def _make(y: int, m: int, d: int) -> date | None:
    try:
        return date(y, m, d)
    except ValueError:
        return None


def dates_in(quote: str) -> tuple[list[tuple[int, int, date]], list[tuple[int, int, set[date]]]]:
    """(clear dates, ambiguous dates) written in the quote, each with its position.
    A numeric day/month date such as 03/04/2027 that reads as two different valid dates is AMBIGUOUS: it supports
    neither (it is never guessed). 21/12/2026 reads one way only. ISO dates and dates with a month name in English,
    French or Arabic are clear. Two-digit years and digits of other scripts are not read."""
    text = collapse(quote)
    clear: list[tuple[int, int, date]] = []
    ambiguous: list[tuple[int, int, set[date]]] = []
    for kind, pattern in _DATE_PATTERNS:
        for m in pattern.finditer(text):
            if _touches_unsupported(text, m.start(), m.end()):
                continue
            y = int(m.group("y"))
            if kind == "ymd":
                options = {_make(y, int(m.group("a")), int(m.group("b")))}
            elif kind == "numeric":
                a, b = int(m.group("a")), int(m.group("b"))
                options = {_make(y, b, a), _make(y, a, b)}  # day/month and month/day
            else:
                options = {_make(y, _MONTHS[m.group("month").lower()], int(m.group("d")))}
            options.discard(None)
            if len(options) == 1:
                clear.append((m.start(), m.end(), options.pop()))
            elif options:
                ambiguous.append((m.start(), m.end(), options))
    return clear, ambiguous


def date_in_quote_problem(value: date, quote: str) -> str | None:
    """None when ``value`` is written unambiguously in ``quote``; otherwise a reason code."""
    clear, ambiguous = dates_in(quote)
    if any(day == value for _, _, day in clear):
        return None
    if any(value in options for _, _, options in ambiguous):
        return "AMBIGUOUS_DATE"
    return "NOT_IN_QUOTE"


# ---- R2: positive renewal evidence --------------------------------------------------------------------------

# STRONG cues say the date is in the future by themselves ("next", "will be charged", "prochain", "التالي").
# A scheduled CHARGE or automatic paid conversion: "you'll be charged", "we will charge", "converts to a paid plan",
# "next payment", "sera prélevé", "nous prélèverons", "سيتم خصم". Strong by itself, and the only evidence that makes a
# trial-end date a billing date. "will", "'ll" and "’ll" are all accepted.
_WILL = r"(?:will|['’]ll)"
_CHARGE_CUE = re.compile(
    rf"\b(?:{_WILL}\s+(?:be\s+)?(?:charged|billed|debited|deducted|collected|taken)"
    rf"|{_WILL}\s+(?:automatically\s+)?(?:charge|bill|debit)"
    r"|auto-?renew\w*|renews?\s+automatically|automatically\s+renew\w*|automatic\s+renewal"
    r"|(?:convert\w*|switch\w*|roll\w*\s+over|move\w*)\s+to\s+(?:a\s+|the\s+)?paid"
    r"|(?:next|first)\s+(?:payment|charge|bill|billing|invoice|debit))\b"
    r"|\b(?:sera\s+(?:pr[ée]lev[ée]e?|d[ée]bit[ée]e?|factur[ée]e?)|serez\s+(?:pr[ée]lev[ée]e?s?|d[ée]bit[ée]e?s?"
    r"|factur[ée]e?s?)|pr[ée]l[eè]verons|d[ée]biterons|facturerons|(?:prochain|premier)\s+(?:pr[ée]l[eè]vement"
    r"|paiement|d[ée]bit)|renouvellement\s+automatique|se\s+renouvelle(?:ra)?\s+automatiquement"
    r"|passera\s+(?:automatiquement\s+)?[àa]\s+(?:l['’]\s*)?(?:abonnement|offre|formule)\s+payant\w*)\b"
    r"|سيتم\s+(?:خصم|تحصيل|الخصم|التحصيل|اقتطاع)|سنخصم|سيخصم|ستخصم|سنقوم\s+بخصم|الدفعة\s+القادمة|الدفعة\s+التالية"
    r"|أول\s+دفعة|الخصم\s+القادم|يتجدد\s+تلقائيا|التجديد\s+التلقائي|سيتحول\s+إلى\s+(?:اشتراك|خطة)\s+مدفوع",
    re.IGNORECASE)
# STRONG cues say the date is in the future by themselves ("next", "will be charged", "prochain", "التالي").
_STRONG_FORWARD = re.compile(
    rf"\b(?:next|upcoming|scheduled|renews|{_WILL}\s+(?:be\s+)?(?:renew\w*|auto-?renew\w*))\b"
    r"|\b(?:prochaine?s?|pr[ée]vue?s?|programm[ée]e?s?|sera\s+renouvel[ée]e?|se\s+renouvelle(?:ra)?"
    r"|[àa]\s+venir)\b"
    r"|التالي|التالية|القادم|القادمة|المقبل|المقبلة|سيتم|سيتجدد|يتجدد|المقرر",
    re.IGNORECASE)
# WEAK cues name a renewal or an end date, but also appear on a receipt for a payment just made ("Renewal receipt").
_WEAK_FORWARD = re.compile(
    r"\b(?:renewal|renew|renewing|until|expires?|expiry|expiration|valid\s+through"
    r"|(?<!amount\s)(?<!balance\s)(?<!total\s)due)\b"
    # expire / expirera / expiration only: "expiré" and English "expired" are past (see _PAST_CUE)
    r"|\b(?:renouvel\w*|reconduction|reconduit\w*|[ée]ch[ée]ance|expir(?:e|era|eront|ation)|jusqu['’]\s*au)\b"
    r"|تجديد|التجديد|ينتهي|انتهاء|حتى|الاستحقاق|المستحق|موعد",
    re.IGNORECASE)
# A date that records something already done: a payment, an invoice, an order, a renewal that happened.
_PAST_CUE = re.compile(
    r"\b(?:payment\s+date|date\s+of\s+payment|paid|charged|billed|debited|invoiced?|invoice\s+date|order\s+date"
    r"|purchase\s+date|transaction\s+date|renewed|processed|received|issued|expired|ended)\b"
    r"|\b(?:date\s+d[eu]\s+(?:la\s+)?(?:paiement|commande|facture|transaction)|date\s+d['’]\s*(?:achat|[ée]mission)"
    r"|pay[ée]e?|r[ée]gl[ée]e?|pr[ée]lev[ée]e?\s+le|d[ée]bit[ée]e?\s+le|factur[ée]e?\s+le|[ée]mise?\s+le"
    r"|renouvel[ée]e?\s+le|a\s+[ée]t[ée]|a\s+expiré|(?:est\s+|sont\s+)?expirée?s?)\b"
    r"|تاريخ\s+الدفع|تاريخ\s+الأداء|(?<!سي)تم\s|تاريخ\s+الفاتورة|تاريخ\s+الطلب|تاريخ\s+الشراء|تاريخ\s+العملية"
    r"|تاريخ\s+المعاملة|تاريخ\s+الإصدار|دفعت|تم\s+التجديد|انتهى|انتهت|منتهي|منتهية",
    re.IGNORECASE)
_NO_RENEWAL_CUE = re.compile(
    r"\b(?:will\s+not\s+(?:be\s+)?renew\w*|won['’]t\s+renew|not\s+be\s+renewed|no\s+longer\s+renew\w*"
    r"|does\s+not\s+renew|(?:has\s+been|was|is|been)\s+cancel{1,2}ed)\b"
    r"|\b(?:ne\s+sera\s+pas\s+renouvel\w*|ne\s+se\s+renouvel\w*\s+pas|(?:a\s+[ée]t[ée]|est)\s+(?:annul[ée]e?"
    r"|r[ée]sili[ée]e?))\b"
    r"|لن\s+يتم\s+تجديد|لن\s+يتجدد|ملغى|ملغي|ملغاة|تم\s+الإلغاء|تم\s+إلغاء",
    re.IGNORECASE)


# A free-trial date ends the trial; it is a billing date only with a scheduled-charge cue (_CHARGE_CUE).
_TRIAL = re.compile(r"\b(?:trial|essai)\b|تجريبي\w*|التجريبي\w*|تجربة", re.IGNORECASE)


def _supports_renewal(segment: str) -> bool:
    """A strong forward cue, or a weak one with no past-payment cue ("Renewal receipt - paid on …" is past)."""
    if _CHARGE_CUE.search(segment) or _STRONG_FORWARD.search(segment):
        return True
    return _WEAK_FORWARD.search(segment) is not None and _PAST_CUE.search(segment) is None


def renewal_date_problem(value: date, quote: str) -> str | None:
    """None when the quote supports ``value`` as the NEXT renewal or billing date; otherwise a reason code.

    The date must be written in the quote (NOT_IN_QUOTE), unambiguously (AMBIGUOUS_DATE), and the quote must say
    that it is a future billing (NO_RENEWAL_EVIDENCE): a strong forward word ("next", "will be charged",
    "prochain", "prévue", "التالي"), or a renewal / expiry word ("renewal", "until", "échéance", "تجديد") without a
    past-payment word ("paid", "renewed", "Payment date", "تاريخ العملية"); and no cancellation ("will not renew",
    "a été résilié", "لن يتجدد"). A trial-end date counts only when the quote says a charge or an automatic paid
    conversion is scheduled ("you'll be charged", "converts to a paid plan", "sera prélevé", "سيتم خصم");
    otherwise TRIAL_END_WITHOUT_CHARGE. When the quote holds several dates, only the text between the previous date
    and this one counts ("Paid on 2026-12-01, next renewal 2027-01-01" supports only 2027-01-01)."""
    text = collapse(quote)
    clear, ambiguous = dates_in(text)
    matches = [(start, end) for start, end, d in clear if d == value]
    if not matches:
        return "AMBIGUOUS_DATE" if any(value in options for _, _, options in ambiguous) else "NOT_IN_QUOTE"
    if _NO_RENEWAL_CUE.search(text):
        return "NO_RENEWAL_EVIDENCE"
    if _TRIAL.search(text) and not _CHARGE_CUE.search(text):
        # "Your trial ends on …", "Free trial until …", "then 110 MAD/month": the end of a trial is not shown to be
        # a charge. Unknown is honest; the user can enter the date during review.
        return "TRIAL_END_WITHOUT_CHARGE"
    positions = sorted({(s, e) for s, e, _ in clear} | {(s, e) for s, e, _ in ambiguous})
    if len(positions) == 1:
        return None if _supports_renewal(text) else "NO_RENEWAL_EVIDENCE"
    last_end = positions[-1][1]
    for start, end in matches:
        previous_end = max((e for s, e in positions if e <= start), default=0)
        # The words before this date (after the previous one); for the last date, also the words after it.
        segment = text[previous_end:start] + (" " + text[end:] if end == last_end else "")
        if _supports_renewal(segment):
            return None
    return "NO_RENEWAL_EVIDENCE"


# ---- B1: billing-period evidence ----------------------------------------------------------------------------

def _words(*alternatives: str, slash: tuple[str, ...] = (), arabic: tuple[str, ...] = ()) -> re.Pattern[str]:
    """Whole words; ``slash`` units after a "/" ("9.99 $/mo", "99 USD/yr"); ``arabic`` words with or without the
    definite article ("شهري", "الشهري")."""
    parts = [rf"{_NOT_LETTER_BEFORE}(?:{'|'.join(alternatives)})"]
    if slash:
        parts.append(rf"/[\s\u00a0]*(?:{'|'.join(slash)})")
    if arabic:
        parts.append(rf"{_NOT_LETTER_BEFORE}(?:ال|بال)?(?:{'|'.join(arabic)})")
    return re.compile(rf"(?:{'|'.join(parts)}){_NOT_LETTER_AFTER}", re.IGNORECASE)


PERIOD_EVIDENCE: dict[str, re.Pattern[str]] = {
    "WEEKLY": _words(r"weekly", r"per\s+week", r"a\s+week", r"each\s+week", r"every\s+week", r"hebdomadaire\w*",
                     r"par\s+semaine", r"chaque\s+semaine", r"في\s+الأسبوع", r"كل\s+أسبوع",
                     slash=(r"wk", r"week", r"semaine"), arabic=(r"أسبوعي\w*",)),
    "MONTHLY": _words(r"monthly", r"per\s+month", r"a\s+month", r"each\s+month", r"every\s+month",
                      r"month-to-month", r"(?:1|one)\s+month", r"mensuel\w*", r"par\s+mois", r"chaque\s+mois",
                      r"tous\s+les\s+mois", r"(?:1|un)\s+mois", r"في\s+الشهر", r"كل\s+شهر", r"بالشهر",
                      slash=(r"mo", r"month", r"mois", r"شهر"), arabic=(r"شهري\w*",)),
    "QUARTERLY": _words(r"quarterly", r"per\s+quarter", r"each\s+quarter", r"every\s+quarter",
                        r"(?:every\s+)?(?:3|three)\s+months", r"trimestriel\w*", r"par\s+trimestre",
                        r"chaque\s+trimestre", r"(?:tous\s+les\s+)?(?:3|trois)\s+mois", r"(?:كل\s+)?(?:3|ثلاثة)\s+أشهر",
                        slash=(r"quarter", r"trimestre"), arabic=(r"ربع\s+سنوي\w*", r"فصلي\w*")),
    "SEMIANNUAL": _words(r"semi-?annual\w*", r"half-?year\w*", r"twice\s+a\s+year", r"(?:every\s+)?(?:6|six)\s+months",
                         r"semestriel\w*", r"par\s+semestre", r"(?:tous\s+les\s+)?(?:6|six)\s+mois",
                         r"(?:كل\s+)?(?:6|ستة)\s+أشهر", slash=(r"semestre",), arabic=(r"نصف\s+سنوي\w*",)),
    "ANNUAL": _words(r"annual\w*", r"yearly", r"per\s+year", r"a\s+year", r"each\s+year", r"every\s+year",
                     r"(?:1|one)\s+year", r"(?:12|twelve)\s+months", r"annuel\w*", r"par\s+an", r"chaque\s+année",
                     r"tous\s+les\s+ans", r"(?:1|un)\s+an", r"12\s+mois", r"في\s+السنة", r"كل\s+(?:سنة|عام)",
                     r"بالسنة", r"12\s+شهر\w*", slash=(r"yr", r"year", r"an", r"année", r"سنة"), arabic=(r"سنوي\w*",)),
    "BIENNIAL": _words(r"biennial\w*", r"every\s+(?:2|two)\s+years", r"(?:2|two)[\s-]+years?", r"bisannuel\w*",
                       r"tous\s+les\s+(?:2|deux)\s+ans", r"(?:2|deux)\s+ans", r"كل\s+سنتين", r"سنتين", r"عامين"),
    "IRREGULAR": _words(r"irregular\w*", r"variable", r"pay[\s-]+as[\s-]+you[\s-]+go", r"usage-based",
                        r"irr[ée]guli[eè]re?s?", r"[àa]\s+l['’]usage", r"غير\s+منتظم\w*", r"متغير\w*"),
}


def period_is_evidenced(cycle: str, quote: str) -> bool:
    """The quote states this billing period ("per month", "par an", "شهري", "every 3 months"…)."""
    pattern = PERIOD_EVIDENCE.get(cycle)
    return pattern is not None and pattern.search(collapse(quote)) is not None
