package uz.sbg.arcus.payment.arcus;

import org.slf4j.Logger;
import uz.sbg.arcus.payment.util.TextFileReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Маппинг RC-кодов ARCUS в человекочитаемые сообщения.
 * По возможности читает rc_res.ini из каталога ARCUS (если он есть), иначе — fallback.
 */
public final class ArcusRcDictionary {

    private final Map<String, String> map;

    private ArcusRcDictionary(Map<String, String> map) {
        this.map = map;
    }

    public static ArcusRcDictionary load(Path workDir) {
        return load(workDir, null);
    }

    public static ArcusRcDictionary load(Path workDir, Logger log) {
        Map<String, String> m = new HashMap<>();
        // fallback — минимальный набор
        m.put("000", "Одобрено");
        m.put("00", "Одобрено");
        m.put("0", "Одобрено");
        m.put("001", "Отказано");
        m.put("003", "Отказано");
        m.put("006", "Связь с банком отсутствует");
        m.put("100", "Отменено пользователем");
        m.put("101", "Неверная команда/параметры");

        if (workDir != null) {
            Path rcIni = workDir.resolve("rc_res.ini");
            if (Files.exists(rcIni) && Files.isRegularFile(rcIni)) {
                try {
                    String txt = TextFileReader.readBestEffort(rcIni);
                    parseIniInto(txt, m);
                } catch (Exception ignore) {
                    // fallback остаётся
                }
            }
        }

        return new ArcusRcDictionary(m);
    }

    public String messageFor(String rcCode) {
        if (rcCode == null) {
            return null;
        }
        String code = rcCode.trim();
        if (code.isEmpty()) {
            return null;
        }
        String msg = map.get(code);
        if (msg != null) {
            return msg;
        }
        // иногда код приходит как "RC=000" — попытаемся вытащить цифры
        String digits = code.replaceAll("[^0-9]", "");
        if (!digits.isEmpty()) {
            msg = map.get(digits);
        }
        return msg;
    }

    private static void parseIniInto(String iniText, Map<String, String> target) {
        if (iniText == null) {
            return;
        }
        for (String rawLine : iniText.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#") || line.startsWith("[")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = line.substring(0, eq).trim();
            String v = line.substring(eq + 1).trim();
            if (!k.isEmpty() && !v.isEmpty()) {
                // обычно ключи вида res0, res000, res-1 — нормализуем до цифр/знака
                String norm = k;
                if (k.startsWith("res")) {
                    norm = k.substring(3);
                }
                target.put(norm, v);
            }
        }
    }
}
