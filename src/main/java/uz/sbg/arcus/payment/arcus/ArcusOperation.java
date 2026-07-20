package uz.sbg.arcus.payment.arcus;

/**
 * Семантические операции ARCUS. OpClass/OpId считаются стабильными,
 * а внешний OpCode (/oN) разрешается из ops.ini или явной настройки.
 */
public enum ArcusOperation {
    SALE(1, 1, 1, "sale"),
    REFUND(1, 11, 3, "refund"),
    CANCEL_UNIVERSAL(1, 5, 4, "cancel.universal"),
    CANCEL_LAST(2, 3, 2, "cancel.last"),
    CONFIRM(1, 4, 6, "confirm");

    private final int operationClass;
    private final int operationId;
    private final int legacyDefaultCode;
    private final String configKey;

    ArcusOperation(int operationClass, int operationId, int legacyDefaultCode, String configKey) {
        this.operationClass = operationClass;
        this.operationId = operationId;
        this.legacyDefaultCode = legacyDefaultCode;
        this.configKey = configKey;
    }

    public int getOperationClass() {
        return operationClass;
    }

    public int getOperationId() {
        return operationId;
    }

    public int getLegacyDefaultCode() {
        return legacyDefaultCode;
    }

    public String getConfigKey() {
        return configKey;
    }
}
