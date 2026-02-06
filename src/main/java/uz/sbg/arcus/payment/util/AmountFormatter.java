package uz.sbg.arcus.payment.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class AmountFormatter {

    public enum Format {
        MINOR,  // в "копейках/тийинах": 70000.00 -> 7000000
        DECIMAL // с точкой и 2 знаками: 70000.00
    }

    private final Format format;

    public AmountFormatter(Format format) {
        this.format = format == null ? Format.MINOR : format;
    }

    public static Format parse(String value, Format dflt) {
        if (value == null) return dflt;
        String v = value.trim().toLowerCase();
        if (v.isEmpty()) return dflt;
        if (v.equals("minor") || v.equals("cents") || v.equals("tiyin")) return Format.MINOR;
        if (v.equals("decimal") || v.equals("money")) return Format.DECIMAL;
        return dflt;
    }

    public String format(BigDecimal amount) {
        if (amount == null) throw new IllegalArgumentException("amount is null");
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_UP);
        if (format == Format.DECIMAL) {
            return normalized.toPlainString();
        }
        // MINOR
        BigDecimal minor = normalized.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY);
        return minor.toPlainString();
    }
}
