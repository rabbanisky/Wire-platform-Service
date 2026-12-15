package com.wireplatform.clearance;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CurrencyLabelTest {

    @Test
    void onlyKnownCurrenciesBecomeLabelValues() {
        assertThat(ClearanceController.currencyLabel("CAD")).isEqualTo("CAD");
        assertThat(ClearanceController.currencyLabel("XQZ-123")).isEqualTo("other");
        assertThat(ClearanceController.currencyLabel(null)).isEqualTo("other");
    }
}
