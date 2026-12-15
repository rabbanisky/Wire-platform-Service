package com.wireplatform.common.validation;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * Size limits on values that arrive in requests. A short JSON number such as 1e10000000 costs seconds of CPU once it
 * is rounded or printed, so a number is checked here before any arithmetic on it.
 */
public final class InputLimits {

    public static final int MAX_CUSTOMER_ID = 64;
    public static final int MAX_CITY = 100;
    public static final int MAX_TIMESTAMP = 40;

    private static final int MAX_INTEGER_DIGITS = 13;
    private static final int MAX_DECIMAL_PLACES = 20;
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    private InputLimits() {
    }

    /** At most 13 digits before the decimal point and 20 after it. Cheap whatever the exponent is. */
    public static boolean isBounded(BigDecimal value) {
        return value.scale() <= MAX_DECIMAL_PLACES && (long) value.precision() - value.scale() <= MAX_INTEGER_DIGITS;
    }

    /** Three upper-case letters, the shape of an ISO 4217 code. */
    public static boolean isCurrencyCode(String currency) {
        return CURRENCY.matcher(currency).matches();
    }
}
