package com.wireplatform.common.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class InputLimitsTest {

    @Test
    void ordinaryAmountsAreAccepted() {
        for (String v : new String[] {"0", "-5", "2500.005", "50000.01", "9999999999999.99", "0.30000000000000004", "5E+4"}) {
            assertThat(InputLimits.isBounded(new BigDecimal(v))).as(v).isTrue();
        }
    }

    @Test
    void hugeExponentsAndLongNumbersAreRefused() {
        for (String v : new String[] {"1e10000000", "-1e999999999", "1e-10000000", "0e-1000000000", "0e1000000000",
                "10000000000000", "1.000000000000000000001", "1e2147483647"}) {
            assertThat(InputLimits.isBounded(new BigDecimal(v))).as(v).isFalse();
        }
    }

    @Test
    void currencyIsThreeLetters() {
        assertThat(InputLimits.isCurrencyCode("CAD")).isTrue();
        for (String v : new String[] {"", "CA", "CADD", "cad", "C4D", "CAD\n"}) {
            assertThat(InputLimits.isCurrencyCode(v)).as(v).isFalse();
        }
    }
}
