"""Reading official PDFs for the VAT lookup (tools/page_fetch.py, ADR 0017). The PDFs are SYNTHETIC: built here, a few
lines of made-up text in the shape of a tax code. No network."""

from __future__ import annotations

import io
import time
from decimal import Decimal

import pytest

pytest.importorskip("pypdf")

from fortis_ai.agents import tax_lookup  # noqa: E402
from fortis_ai.agents.deadline import Deadline  # noqa: E402
from fortis_ai.tools import page_fetch  # noqa: E402

TAX_CODE_PAGE = ["CHAPITRE III TAUX DE LA TAXE", "Article 98.- Taux normal",
                 "Le taux normal de la taxe sur la valeur ajoutée est fixé à 20%.",
                 "Article 99.- Taux réduits", "Sont soumis à la taxe aux taux réduits de 7% et de 10%."]


def make_pdf(pages: list[list[str]]) -> bytes:
    """A minimal valid PDF: one Helvetica (WinAnsi) text line per string, one PDF page per list."""
    objects: list[bytes] = []
    page_ids = [4 + 2 * i for i in range(len(pages))]
    objects.append(b"<< /Type /Catalog /Pages 2 0 R >>")
    objects.append(b"<< /Type /Pages /Kids [" + b" ".join(b"%d 0 R" % i for i in page_ids) + b"] /Count %d >>" % len(pages))
    objects.append(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    for i, lines in enumerate(pages):
        ops = [b"BT /F1 11 Tf 14 TL 40 800 Td"]
        for line in lines:
            escaped = line.encode("cp1252").replace(b"\\", b"\\\\").replace(b"(", b"\\(").replace(b")", b"\\)")
            ops.append(b"(" + escaped + b") Tj T*")
        ops.append(b"ET")
        stream = b"\n".join(ops)
        objects.append(b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> "
                       b"/Contents %d 0 R >>" % (page_ids[i] + 1))
        objects.append(b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream")
    out = io.BytesIO()
    out.write(b"%PDF-1.4\n")
    offsets = []
    for number, body in enumerate(objects, start=1):
        offsets.append(out.tell())
        out.write(b"%d 0 obj\n" % number + body + b"\nendobj\n")
    xref = out.tell()
    out.write(b"xref\n0 %d\n0000000000 65535 f \n" % (len(objects) + 1))
    for offset in offsets:
        out.write(b"%010d 00000 n \n" % offset)
    out.write(b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, xref))
    return out.getvalue()


TAX_CODE = make_pdf([["CODE GÉNÉRAL DES IMPÔTS", "Impôt sur les sociétés : 20% du bénéfice."], TAX_CODE_PAGE])


def test_the_text_of_every_page_is_read_in_order():
    text = page_fetch.pdf_to_text(TAX_CODE)
    assert text is not None
    assert text.index("Impôt sur les sociétés") < text.index("Article 98")
    assert "\f" in text  # pages are separated
    assert "Le taux normal de la taxe sur la valeur ajoutée est fixé à 20%." in " ".join(text.split())


def test_the_vat_rate_in_a_tax_code_pdf_is_found_next_to_its_vat_wording():
    text = page_fetch.pdf_to_text(TAX_CODE)
    assert tax_lookup.rate_with_vat_words(Decimal("20"), text)
    assert tax_lookup.rate_with_vat_words(Decimal("7"), text)
    assert not tax_lookup.rate_with_vat_words(Decimal("15"), text)


def test_the_page_limit_is_kept():
    text = page_fetch.pdf_to_text(TAX_CODE, max_pages=1)
    assert "Impôt sur les sociétés" in text and "Article 98" not in text


@pytest.mark.parametrize("body", [b"", b"<html>not a pdf</html>", b"%PDF-1.4\nthis is not a real pdf"])
def test_anything_that_is_not_a_readable_pdf_gives_nothing(body):
    assert page_fetch.pdf_to_text(body) is None


def test_no_time_left_means_the_pdf_is_not_read():
    assert page_fetch.pdf_to_text(TAX_CODE, seconds=0) is None


def test_an_extraction_that_does_not_stop_is_killed(monkeypatch):
    # A malformed PDF can make a parser loop: the separate process is killed at its time limit plus a short grace.
    monkeypatch.setattr(page_fetch, "_PDF_SCRIPT", "import time\ntime.sleep(60)")
    monkeypatch.setattr(page_fetch, "PDF_KILL_GRACE_SECONDS", 0.5)
    started = time.monotonic()
    assert page_fetch.pdf_to_text(TAX_CODE, seconds=0.5) is None
    assert time.monotonic() - started < 10


class FakeResponse(io.BytesIO):
    def __init__(self, body: bytes, content_type: str):
        super().__init__(body)
        self.headers = {"Content-Type": content_type}


def _opener(body: bytes, content_type: str, seen: list | None = None):
    def opener(request, timeout):
        if seen is not None:
            seen.append(request.get_header("Accept"))
        return FakeResponse(body, content_type)
    return opener




def test_a_pdf_is_read_only_when_the_caller_accepts_pdfs():
    allowed = lambda host: host.endswith("tax.gov.ma")  # noqa: E731
    seen: list = []
    text = page_fetch.fetch_text("https://www.tax.gov.ma/cgi.pdf", allowed, opener=_opener(TAX_CODE, "application/pdf", seen),
                                 accept_pdf=True)
    assert text is not None and "Article 98" in text
    assert "application/pdf" in seen[0]
    # The price lookup does not ask for PDFs: same answer as before (nothing).
    assert page_fetch.fetch_text("https://www.tax.gov.ma/cgi.pdf", allowed, opener=_opener(TAX_CODE, "application/pdf")) is None


def test_a_pdf_sent_as_octet_stream_is_read_only_when_its_path_says_pdf():
    allowed = lambda host: True  # noqa: E731
    octet = "application/octet-stream"
    assert page_fetch.fetch_text("https://a.example/code.PDF", allowed, opener=_opener(TAX_CODE, octet), accept_pdf=True)
    assert page_fetch.fetch_text("https://a.example/download", allowed, opener=_opener(TAX_CODE, octet), accept_pdf=True) is None


def test_a_pdf_bigger_than_the_cap_gives_nothing(monkeypatch):
    monkeypatch.setattr(page_fetch, "PDF_MAX_BYTES", len(TAX_CODE) - 1)
    assert page_fetch.fetch_text("https://a.example/c.pdf", lambda h: True, opener=_opener(TAX_CODE, "application/pdf"),
                                 accept_pdf=True) is None


def test_the_pdf_time_is_asked_after_the_download():
    asked: list = []

    def seconds():
        asked.append(True)
        return 0.0  # no time left once downloaded: not read

    assert page_fetch.fetch_text("https://a.example/c.pdf", lambda h: True, opener=_opener(TAX_CODE, "application/pdf"),
                                 accept_pdf=True, pdf_seconds=seconds) is None
    assert asked == [True]


class Clock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now


def test_a_pdf_never_takes_the_time_the_extraction_call_needs():
    clock = Clock()
    deadline = Deadline(120, clock=clock)
    assert tax_lookup.pdf_seconds(deadline) == page_fetch.PDF_SECONDS
    clock.now = 120 - tax_lookup.EXTRACTION_RESERVE_SECONDS - page_fetch.PDF_KILL_GRACE_SECONDS - 4
    assert tax_lookup.pdf_seconds(deadline) == pytest.approx(4)
    clock.now = 110
    assert tax_lookup.pdf_seconds(deadline) == 0


def test_the_excerpt_of_a_long_document_keeps_the_vat_passages():
    # Hundreds of other percentages first (other taxes), then the VAT article: the excerpt must show the VAT one.
    other = [f"Article {i}.- Les sociétés paient {i % 30 + 1}% sur la base imposable." for i in range(400)]
    text = "\n".join(other + TAX_CODE_PAGE)
    excerpt = tax_lookup.vat_excerpt(text)
    assert "Le taux normal de la taxe sur la valeur ajoutée est fixé à 20%." in excerpt
    assert len(excerpt) <= tax_lookup.PAGE_CHARS
    assert excerpt.index("Article 98") < excerpt.index("Article 99")  # page order


def test_the_vat_lookup_has_its_own_longer_budget_below_the_backend_timeout(monkeypatch):
    from fortis_ai import config
    monkeypatch.delenv("RESEARCH_TAX_DEADLINE_SECONDS", raising=False)
    settings = config.get_settings(load_dotenv=False)
    assert settings.research_tax_deadline_seconds == 200.0 < 240.0  # fortis.research.tax-lookup-timeout
    assert settings.research_tax_deadline_seconds > settings.research_lookup_deadline_seconds
    monkeypatch.setenv("RESEARCH_TAX_DEADLINE_SECONDS", "150")
    assert config.get_settings(load_dotenv=False).research_tax_deadline_seconds == 150.0


@pytest.mark.parametrize("raw", ["5", "231", "240", "abc", "nan"])
def test_a_vat_budget_outside_the_safe_range_is_refused(monkeypatch, raw):
    from fortis_ai import config
    monkeypatch.setenv("RESEARCH_TAX_DEADLINE_SECONDS", raw)
    with pytest.raises(ValueError, match="RESEARCH_TAX_DEADLINE_SECONDS"):
        config.get_settings(load_dotenv=False)
