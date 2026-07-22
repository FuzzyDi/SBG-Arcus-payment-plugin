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
    private final Integer currency;  // null, когда ARCUS-команда не принимает /c
    private final String rrn; // может быть null

    private ArcusCommand(int operation, BigDecimal amount, Integer currency, String rrn) {
        this.operation = operation;
        this.amount = amount;
        this.currency = currency;
        this.rrn = rrn;
    }

    public static ArcusCommand sale(BigDecimal amount, int currency) {
        return new ArcusCommand(1, amount, currency, null);
    }

    public static ArcusCommand refund(BigDecimal amount, int currency, String rrn) {
        // Возврат вне текущей банковской смены или частичный возврат:
        // /o3 /a<сумма в минимальных единицах> /c<валюта> /r<RRN>
        return new ArcusCommand(3, amount, currency, rrn);
    }

    public static ArcusCommand cancelLast(BigDecimal amount, int currency) {
        return new ArcusCommand(2, amount, currency, null);
    }

    /** Отмена последней операции (без суммы). */
    public static ArcusCommand cancelLast() {
        return cancelLast(null, DEFAULT_CURRENCY);
    }

    /**
     * Универсальная отмена исходной операции по RRN в текущей банковской смене.
     *
     * Параметры amount/currency оставлены в сигнатуре для обратной совместимости
     * с существующим вызовом из doPaymentCancel(), но намеренно не передаются
     * в cashreg. Правильный формат команды: /o4 /r<RRN>.
     */
    public static ArcusCommand cancelByRrn(BigDecimal ignoredAmount, int ignoredCurrency, String rrn) {
        return universalCancel(rrn);
    }

    /** Универсальная отмена по RRN: строго /o4 /r<RRN>. */
    public static ArcusCommand universalCancel(String rrn) {
        return new ArcusCommand(4, null, null, rrn);
    }

    public List<String> toArgs(AmountFormatter formatter) {
        List<String> args = new ArrayList<>();
        args.add("/o" + operation);

        if (amount != null) {
            args.add("/a" + formatter.format(amount));
        }

        if (currency != null) {
            args.add("/c" + currency);
        }

        if (rrn != null && !rrn.trim().isEmpty()) {
            args.add("/r" + rrn.trim());
        }

        return Collections.unmodifiableList(args);
    }

    public int getOperation() {
        return operation;
    }
}
