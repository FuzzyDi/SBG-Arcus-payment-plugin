package uz.sbg.arcus.payment.arcus;

import uz.sbg.arcus.payment.util.AmountFormatter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ArcusCommand {

    public static final int DEFAULT_CURRENCY = 860;

    private final int operation;
    private final BigDecimal amount; // может быть null для операций без суммы
    private final int currency;
    private final String rrn; // может быть null

    private ArcusCommand(int operation, BigDecimal amount, int currency, String rrn) {
        this.operation = operation;
        this.amount = amount;
        this.currency = currency;
        this.rrn = rrn;
    }

    public static ArcusCommand sale(BigDecimal amount, int currency) {
        return new ArcusCommand(1, amount, currency, null);
    }

    public static ArcusCommand refund(BigDecimal amount, int currency, String rrn) {
        return new ArcusCommand(3, amount, currency, rrn);
    }

    public static ArcusCommand cancelLast(BigDecimal amount, int currency) {
        return new ArcusCommand(2, amount, currency, null);
    }

    /** Отмена последней операции (без суммы). */
    public static ArcusCommand cancelLast() {
        return cancelLast(null, DEFAULT_CURRENCY);
    }

    public static ArcusCommand cancelByRrn(BigDecimal amount, int currency, String rrn) {
        // универсальная отмена (по ops.ini обычно o4)
        return new ArcusCommand(4, amount, currency, rrn);
    }

    /** Универсальная отмена по RRN (без суммы). */
    public static ArcusCommand universalCancel(String rrn) {
        return cancelByRrn(null, DEFAULT_CURRENCY, rrn);
    }

    public List<String> toArgs(AmountFormatter formatter) {
        List<String> args = new ArrayList<>();
        args.add("/o" + operation);

        if (amount != null) {
            args.add("/a" + formatter.format(amount));
        }

        args.add("/c" + currency);

        if (rrn != null && !rrn.trim().isEmpty()) {
            args.add("/r" + rrn.trim());
        }

        return Collections.unmodifiableList(args);
    }

    public int getOperation() {
        return operation;
    }
}
