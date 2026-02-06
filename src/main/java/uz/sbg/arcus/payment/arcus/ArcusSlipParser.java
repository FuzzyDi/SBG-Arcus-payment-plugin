package uz.sbg.arcus.payment.arcus;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ArcusSlipParser {

    private static final Pattern RRN = Pattern.compile("\\bRRN\\s*[: ]?\\s*([0-9]{8,20})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_RRN = Pattern.compile("Ссылка\\s*[: ]\\s*([0-9]{8,20})\\b", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern OP_NUM = Pattern.compile("Номер\\s+операции\\s*[: ]\\s*(\\d+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern TERMINAL_ID = Pattern.compile("Терминал\\s*[: ]\\s*([0-9]+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern MERCHANT_ID = Pattern.compile("Торговец\\s*[: ]\\s*([0-9]+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SN = Pattern.compile("\\bSN\\s*[: ]\\s*([0-9]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATETIME_ISO = Pattern.compile("Дата\\s*[: ]\\s*([0-9]{4}-[0-9]{2}-[0-9]{2}\\s+[0-9]{2}:[0-9]{2}:[0-9]{2})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DATE_DMY = Pattern.compile("Дата\\s*[: ]\\s*([0-9]{2}/[0-9]{2}/[0-9]{2})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern TIME_HMS = Pattern.compile("Время\\s*[: ]\\s*([0-9]{2}:[0-9]{2}:[0-9]{2})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CARD_MASK = Pattern.compile("Карта\\s*[: ]\\s*([0-9*]{8,25})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CARD_TYPE = Pattern.compile("Тип\\s*[: ]\\s*([A-Z0-9_]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RESP_CODE = Pattern.compile("Код\\s+ответа\\s*[: ]\\s*([0-9]{2,4})", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private ArcusSlipParser() {
    }

    public static Map<String, String> parse(String slipText) {
        Map<String, String> out = new HashMap<>();
        if (slipText == null || slipText.trim().isEmpty()) {
            return out;
        }

        if (!putIfFound(out, "rrn", RRN, slipText)) {
            putIfFound(out, "rrn", LINK_RRN, slipText);
        }
        putIfFound(out, "operationNumber", OP_NUM, slipText);
        putIfFound(out, "terminalId", TERMINAL_ID, slipText);
        putIfFound(out, "merchantId", MERCHANT_ID, slipText);
        putIfFound(out, "sn", SN, slipText);
        if (!putIfFound(out, "datetime", DATETIME_ISO, slipText)) {
            String d = findFirstGroup(DATE_DMY, slipText);
            String t = findFirstGroup(TIME_HMS, slipText);
            if (d != null && t != null) {
                out.put("datetime", d + " " + t);
            }
        }
        putIfFound(out, "cardMask", CARD_MASK, slipText);
        putIfFound(out, "cardType", CARD_TYPE, slipText);
        putIfFound(out, "responseCode", RESP_CODE, slipText);

        return out;
    }

    private static boolean putIfFound(Map<String, String> out, String key, Pattern p, String text) {
        Matcher m = p.matcher(text);
        if (m.find()) {
            out.put(key, m.group(1));
            return true;
        }
        return false;
    }

    private static String findFirstGroup(Pattern p, String text) {
        Matcher m = p.matcher(text);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }
}
