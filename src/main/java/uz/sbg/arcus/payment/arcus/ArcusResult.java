package uz.sbg.arcus.payment.arcus;

import java.util.Collections;
import java.util.Map;

public final class ArcusResult {

    private final int exitCode;
    private final String rcCode;
    private final String rcText;
    private final String slip;
    private final Map<String, String> rcFileFields;
    private final Map<String, String> slipFields;

    public ArcusResult(int exitCode, String rcCode, String rcText, String slip,
                       Map<String, String> rcFileFields,
                       Map<String, String> slipFields) {
        this.exitCode = exitCode;
        this.rcCode = rcCode;
        this.rcText = rcText;
        this.slip = slip;
        this.rcFileFields = rcFileFields == null ? Collections.emptyMap() : Collections.unmodifiableMap(rcFileFields);
        this.slipFields = slipFields == null ? Collections.emptyMap() : Collections.unmodifiableMap(slipFields);
    }

    public int getExitCode() {
        return exitCode;
    }

    public String getRcCode() {
        return rcCode;
    }

    public String getRcText() {
        return rcText;
    }

    public String getSlip() {
        return slip;
    }

    public Map<String, String> getRcFileFields() {
        return rcFileFields;
    }

    public Map<String, String> getSlipFields() {
        return slipFields;
    }

    public boolean isApproved() {
        // В реальности коды могут отличаться. Базово считаем успехом "000" либо "0".
        return "000".equals(rcCode) || "0".equals(rcCode);
    }
}
