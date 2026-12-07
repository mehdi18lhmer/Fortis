package com.fortis.research;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Which VAT rate is shown: deterministic, and nothing when it is not certain (ADR 0017). Made-up rates. */
class VatChecksTest {

    private static final Instant AT = Instant.parse("2026-12-07T05:00:00Z");

    private static ResearchRepository.TaxRate rate(String percent, String kind) {
        return new ResearchRepository.TaxRate(percent, kind, "", "https://www.tax.gov.ma/tva", "www.tax.gov.ma", AT);
    }

    private static PriceCheckView.CountryVat choose(ResearchRepository.TaxRate... rates) {
        return VatChecks.choose("MA", List.of(rates), "official-tax-domains-v1-draft");
    }

    @Test
    void theRateForDigitalServicesWinsOverTheStandardRate() {
        var vat = choose(rate("20", "STANDARD"), rate("10", "REDUCED"), rate("21", "DIGITAL_SERVICES"));
        assertThat(vat.ratePercent()).isEqualTo("21");
        assertThat(vat.rateKind()).isEqualTo("DIGITAL_SERVICES");
    }

    @Test
    void otherwiseTheStandardRateWrittenPlainly() {
        var vat = choose(rate("20.00", "STANDARD"), rate("20", "STANDARD"), rate("7", "REDUCED"));
        assertThat(vat.ratePercent()).isEqualTo("20");
        assertThat(vat.rateKind()).isEqualTo("STANDARD");
        assertThat(vat.sourceDomain()).isEqualTo("www.tax.gov.ma");
        assertThat(vat.checkedAt()).isEqualTo(AT);
        assertThat(choose(rate("5.5", "STANDARD")).ratePercent()).isEqualTo("5.5");
    }

    @Test
    void twoDifferentRatesOfTheSameKindShowNothing() {
        assertThat(choose(rate("20", "STANDARD"), rate("19", "STANDARD"))).isNull();
        // An uncertain digital rate is not replaced by the standard one: that would be a guess too.
        assertThat(choose(rate("20", "STANDARD"), rate("21", "DIGITAL_SERVICES"), rate("5", "DIGITAL_SERVICES"))).isNull();
    }

    @Test
    void reducedOrUnknownKindsAloneShowNothing() {
        assertThat(choose(rate("10", "REDUCED"), rate("20", "OTHER"))).isNull();
        assertThat(choose()).isNull();
    }

    @Test
    void noMerchantCanTakeTheReservedVatKey() {
        assertThat(ResearchService.providerKey("VAT")).isEmpty();
        assertThat(ResearchService.providerKey("V.A.T.")).isEmpty();
        assertThat(ResearchService.providerKey("VAT Calculator")).isEqualTo("vatcalculator");
    }
}
