package dev.tollgate.limits;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Money is kept as a whole number of millionths of a dollar ("micros"). Adding up many tiny
 * floating-point costs would slowly drift; whole numbers don't.
 */
public final class Money {

    private static final int MICROS_SCALE = 6;

    private Money() {
    }

    public static long toMicros(BigDecimal usd) {
        return usd.movePointRight(MICROS_SCALE).setScale(0, RoundingMode.DOWN).longValueExact();
    }

    public static BigDecimal toUsd(long micros) {
        return BigDecimal.valueOf(micros, MICROS_SCALE);
    }

    /** For the X-Tollgate-Cost-Usd header, always with 6 decimals: "0.000011". */
    public static String header(long micros) {
        return toUsd(micros).toPlainString();
    }
}
