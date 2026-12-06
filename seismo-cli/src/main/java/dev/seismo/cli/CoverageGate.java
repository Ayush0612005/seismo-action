package dev.seismo.cli;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The coverage gate (F1b, D40): the share of the candidate's registered endpoints that the tests called, and whether
 * it reaches {@code --min-coverage}. Below the minimum the comparison is blocking (exit 1), so a required check never
 * passes an upgrade that the tests barely exercised. {@code minimum} null means no gate.
 */
record CoverageGate(int registered, int exercised, Integer minimum) {

    static CoverageGate of(Observations b, Integer minimum) {
        return new CoverageGate(b.endpoints().size(), b.exercised().size(), minimum);
    }

    /** {@code --min-coverage}: a whole percent from 0 to 100, or null when absent or empty. */
    static Integer parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (!value.strip().matches("\\d{1,3}") || Integer.parseInt(value.strip()) > 100) {
            throw new Args.UsageException("--min-coverage must be a whole percent from 0 to 100 (got " + value + ")");
        }
        return Integer.parseInt(value.strip());
    }

    /** Percent of registered endpoints called, rounded down to one decimal; 0 when nothing is registered. */
    BigDecimal percent() {
        if (registered == 0) {
            return BigDecimal.ZERO.setScale(1);
        }
        return BigDecimal.valueOf(exercised * 100L).divide(BigDecimal.valueOf(registered), 1, RoundingMode.DOWN);
    }

    /** Null without a gate. Exact comparison, not the rounded percent: 79.96% does not pass 80. */
    Boolean passed() {
        return minimum == null ? null : exercised * 100L >= (long) minimum * registered && registered > 0
                || minimum == 0;
    }

    String percentText() {
        return percent().stripTrailingZeros().toPlainString() + "%";
    }

    /** The verdict sentence when the gate fails, else null. */
    String failure() {
        return Boolean.FALSE.equals(passed())
                ? "Coverage " + percentText() + " (" + exercised + " of " + registered + " endpoints called) is below "
                        + "the required " + minimum + "% (--min-coverage). Blocking."
                : null;
    }
}
