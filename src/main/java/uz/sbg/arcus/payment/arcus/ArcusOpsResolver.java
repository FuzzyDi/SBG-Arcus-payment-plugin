package uz.sbg.arcus.payment.arcus;

import uz.sbg.arcus.payment.util.TextFileReader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Разрешает внешний OpCode (/oN) по семантической паре OpClass/OpId из ops.ini.
 *
 * Поддерживаются наиболее распространённые строки:
 *   1=1,1,ОПЛАТА
 *   1 = 1, 1, PURCHASE
 *   1;1;1;ОПЛАТА
 *   1 1 1 ОПЛАТА
 */
public final class ArcusOpsResolver {

    private static final Pattern KEY_VALUE = Pattern.compile(
            "^\\s*(\\d+)\\s*=\\s*(\\d+)\\s*,\\s*(\\d+)(?:\\s*,\\s*(.*))?$");
    private static final Pattern DELIMITED = Pattern.compile(
            "^\\s*(\\d+)\\s*[;,\\t ]+\\s*(\\d+)\\s*[;,\\t ]+\\s*(\\d+)(?:\\s*[;,\\t ]+\\s*(.*))?$");

    private final Path source;
    private final Map<ArcusOperation, List<Integer>> discovered;
    private final Map<ArcusOperation, Integer> overrides;
    private final boolean strict;

    private ArcusOpsResolver(Path source,
                             Map<ArcusOperation, List<Integer>> discovered,
                             Map<ArcusOperation, Integer> overrides,
                             boolean strict) {
        this.source = source;
        this.discovered = discovered;
        this.overrides = overrides;
        this.strict = strict;
    }

    public static ArcusOpsResolver load(Path workDir,
                                        Path explicitOpsFile,
                                        Map<ArcusOperation, Integer> overrides,
                                        boolean strict) throws ArcusException {
        if (workDir == null) {
            throw new ArcusException("ARCUS workDir is null");
        }

        Path opsFile = explicitOpsFile;
        if (opsFile == null) {
            opsFile = resolveOpsFileFromCashregIni(workDir);
        }
        if (opsFile == null) {
            opsFile = workDir.resolve("ops.ini");
        } else if (!opsFile.isAbsolute()) {
            opsFile = workDir.resolve(opsFile).normalize();
        }

        Map<ArcusOperation, List<Integer>> discovered = emptyDiscovered();
        if (Files.isRegularFile(opsFile)) {
            parse(TextFileReader.readBestEffort(opsFile), discovered);
        } else if (strict) {
            throw new ArcusException("ARCUS ops.ini not found: " + opsFile);
        }

        Map<ArcusOperation, Integer> safeOverrides = new EnumMap<ArcusOperation, Integer>(ArcusOperation.class);
        if (overrides != null) {
            safeOverrides.putAll(overrides);
        }

        ArcusOpsResolver resolver = new ArcusOpsResolver(opsFile, discovered, safeOverrides, strict);
        resolver.validateRequired();
        return resolver;
    }

    public int codeFor(ArcusOperation operation) throws ArcusException {
        Integer override = overrides.get(operation);
        if (override != null && override.intValue() > 0) {
            return override.intValue();
        }

        List<Integer> codes = discovered.get(operation);
        if (codes != null && codes.size() == 1) {
            return codes.get(0).intValue();
        }
        if (codes != null && codes.size() > 1) {
            throw new ArcusException("Ambiguous ARCUS op code for " + operation
                    + " (class=" + operation.getOperationClass()
                    + ", id=" + operation.getOperationId()
                    + "): " + codes
                    + ". Set arcus.op." + operation.getConfigKey());
        }

        if (strict) {
            throw new ArcusException("ARCUS operation not found in " + source + ": " + operation
                    + " (class=" + operation.getOperationClass()
                    + ", id=" + operation.getOperationId() + ")");
        }
        return operation.getLegacyDefaultCode();
    }

    public Path getSource() {
        return source;
    }

    public Map<ArcusOperation, List<Integer>> getDiscovered() {
        return discovered;
    }

    private void validateRequired() throws ArcusException {
        codeFor(ArcusOperation.SALE);
        codeFor(ArcusOperation.REFUND);
        codeFor(ArcusOperation.CANCEL_UNIVERSAL);
    }

    private static void parse(String text, Map<ArcusOperation, List<Integer>> out) {
        if (text == null) {
            return;
        }
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = stripComment(raw).trim();
            if (line.isEmpty() || line.startsWith("[")) {
                continue;
            }

            ParsedOperation parsed = parseLine(line);
            if (parsed == null) {
                continue;
            }

            ArcusOperation semantic = find(parsed.operationClass, parsed.operationId);
            if (semantic == null) {
                continue;
            }
            List<Integer> codes = out.get(semantic);
            if (!codes.contains(Integer.valueOf(parsed.operationCode))) {
                codes.add(Integer.valueOf(parsed.operationCode));
            }
        }

        for (Map.Entry<ArcusOperation, List<Integer>> e : out.entrySet()) {
            Collections.sort(e.getValue());
        }
    }

    private static ParsedOperation parseLine(String line) {
        Matcher m = KEY_VALUE.matcher(line);
        if (!m.matches()) {
            m = DELIMITED.matcher(line);
        }
        if (!m.matches()) {
            return null;
        }
        try {
            return new ParsedOperation(
                    Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Path resolveOpsFileFromCashregIni(Path workDir) {
        Path ini = workDir.resolve("cashreg.ini");
        if (!Files.isRegularFile(ini)) {
            return null;
        }
        try {
            String text = TextFileReader.readBestEffort(ini);
            for (String raw : text.split("\\r?\\n")) {
                String line = stripComment(raw).trim();
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq).trim().toUpperCase(Locale.ROOT);
                if (!"OPERATION_INI_FILE".equals(key)) {
                    continue;
                }
                String value = line.substring(eq + 1).trim();
                if (!value.isEmpty()) {
                    return java.nio.file.Paths.get(value);
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private static String stripComment(String line) {
        if (line == null) {
            return "";
        }
        int semicolon = line.indexOf(';');
        int hash = line.indexOf('#');
        int cut = -1;
        if (semicolon >= 0) {
            cut = semicolon;
        }
        if (hash >= 0 && (cut < 0 || hash < cut)) {
            cut = hash;
        }
        return cut >= 0 ? line.substring(0, cut) : line;
    }

    private static ArcusOperation find(int operationClass, int operationId) {
        for (ArcusOperation operation : ArcusOperation.values()) {
            if (operation.getOperationClass() == operationClass
                    && operation.getOperationId() == operationId) {
                return operation;
            }
        }
        return null;
    }

    private static Map<ArcusOperation, List<Integer>> emptyDiscovered() {
        Map<ArcusOperation, List<Integer>> out = new EnumMap<ArcusOperation, List<Integer>>(ArcusOperation.class);
        for (ArcusOperation operation : ArcusOperation.values()) {
            out.put(operation, new ArrayList<Integer>());
        }
        return out;
    }

    private static final class ParsedOperation {
        private final int operationCode;
        private final int operationClass;
        private final int operationId;

        private ParsedOperation(int operationCode, int operationClass, int operationId) {
            this.operationCode = operationCode;
            this.operationClass = operationClass;
            this.operationId = operationId;
        }
    }
}
