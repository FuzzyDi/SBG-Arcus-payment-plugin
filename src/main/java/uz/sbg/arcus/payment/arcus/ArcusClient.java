package uz.sbg.arcus.payment.arcus;

import org.slf4j.Logger;
import uz.sbg.arcus.payment.util.AmountFormatter;
import uz.sbg.arcus.payment.util.TextFileReader;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Минимальный клиент ARCUS cashreg (файловый протокол).<br/>
 * Важное ограничение: cashreg пишет rc.out/cheq.out в фиксированные имена файлов, поэтому операции должны быть строго последовательными.
 */
public final class ArcusClient {

    public static final int OP_SALE = 1;
    public static final int OP_CANCEL_LAST = 2;
    public static final int OP_REFUND = 3;
    public static final int OP_CANCEL_UNIVERSAL = 4;

    private static final ReentrantLock GLOBAL_LOCK = new ReentrantLock(true);

    /**
     * Глобальная ссылка на текущий запущенный процесс cashreg.
     * Нужна, чтобы CancelListener мог прервать операцию независимо от экземпляра клиента.
     */
    public static final class SharedProcessRef {
        private static final SharedProcessRef GLOBAL = new SharedProcessRef();
        private final java.util.concurrent.atomic.AtomicReference<Process> ref = new java.util.concurrent.atomic.AtomicReference<>();

        private SharedProcessRef() {
        }

        public static SharedProcessRef getGlobal() {
            return GLOBAL;
        }

        void set(Process p) {
            ref.set(p);
        }

        void clear(Process p) {
            ref.compareAndSet(p, null);
        }

        public void cancel() {
            Process p = ref.get();
            if (p == null) {
                return;
            }
            try {
                p.destroy();
                if (!p.waitFor(2, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (Exception ignore) {
            }
        }
    }

    private final Path workDir;
    private final Path cashregPath;
    private final AmountFormatter amountFormatter;
    private final long timeoutMs;
    private final Logger log;
    private final ArcusRcDictionary rcDict;
    private final SharedProcessRef sharedProcRef;

    public ArcusClient(Path workDir,
                      Path cashregPath,
                      AmountFormatter amountFormatter,
                      long timeoutMs,
                      Logger log) {
        this(cashregPath, workDir, 860, amountFormatter, timeoutMs, ArcusRcDictionary.load(workDir, log), log, SharedProcessRef.getGlobal());
    }

    /**
     * Основной конструктор (используется плагином).
     * @param cashregPath путь к исполняемому cashreg
     * @param workDir рабочий каталог ARCUS (где появляются rc.out/cheq.out)
     * @param currency код валюты (для логов; параметр /c берётся из ArcusCommand)
     * @param amountFormatter форматирование суммы (minor/decimal)
     * @param timeoutMs таймаут ожидания cashreg
     * @param rcDict словарь RC-кодов
     * @param log logger
     * @param sharedProcRef глобальная ссылка на процесс для CancelListener
     */
    public ArcusClient(Path cashregPath,
                       Path workDir,
                       int currency,
                       AmountFormatter amountFormatter,
                       long timeoutMs,
                       ArcusRcDictionary rcDict,
                       Logger log,
                       SharedProcessRef sharedProcRef) {
        this.workDir = workDir;
        this.cashregPath = cashregPath;
        this.amountFormatter = amountFormatter;
        this.timeoutMs = timeoutMs;
        this.log = log;
        this.rcDict = (rcDict == null) ? ArcusRcDictionary.load(workDir, log) : rcDict;
        this.sharedProcRef = (sharedProcRef == null) ? SharedProcessRef.getGlobal() : sharedProcRef;
    }

    public void cancelCurrentProcess() {
        sharedProcRef.cancel();
    }
            } catch (Exception ignore) {
            }
        }
    }

    public ArcusResult execute(ArcusCommand command) throws ArcusException {
        if (!Files.isDirectory(workDir)) {
            throw new ArcusException("ARCUS workDir not found: " + workDir);
        }
        if (!Files.exists(cashregPath)) {
            throw new ArcusException("cashreg not found: " + cashregPath);
        }

        if (!GLOBAL_LOCK.tryLock()) {
            throw new ArcusBusyException("busy");
        }
        try {
            return doExecuteLocked(command);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private ArcusResult doExecuteLocked(ArcusCommand command) throws ArcusException {
        cleanupOutputs();

        List<String> args = command.toArgs(amountFormatter);
        String exe = cashregPath.toAbsolutePath().toString();

        log.info("ARCUS exec: {} {}", exe, String.join(" ", args));

        ProcessBuilder pb = new ProcessBuilder();
        pb.command(buildCommand(exe, args));
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);

        Process p;
        try {
            p = pb.start();
            sharedProcRef.set(p);
        } catch (IOException e) {
            throw new ArcusException("Failed to start cashreg: " + e.getMessage(), e);
        }

        int exitCode;
        try {
            boolean finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroyForcibly();
                throw new ArcusTimeoutException("timeout");
            }
            exitCode = p.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            throw new ArcusException("Interrupted", e);
        } finally {
            sharedProcRef.clear(p);
        }

        // На всякий — дадим файловой подсистеме дописать rc.out/cheq.out
        sleepSilently(150);

        Path rcFile = workDir.resolve("rc.out");
        Path cheqFile = workDir.resolve("cheq.out");

        String rcText = readFileWithSmallRetry(rcFile, 10, 50);
        String slipText = readFileWithSmallRetry(cheqFile, 10, 50);

        Map<String, String> rcFields = parseRcOut(rcText);
        String rcCode = findRcCode(rcFields, rcText);
        String rcHuman = rcDict.messageFor(rcCode);

        Map<String, String> slipFields = ArcusSlipParser.parse(slipText);

        return new ArcusResult(exitCode, rcCode, rcHuman, slipText, rcFields, slipFields);
    }

    private void cleanupOutputs() {
        deleteIfExists(workDir.resolve("rc.out"));
        deleteIfExists(workDir.resolve("cheq.out"));
        // иногда cashreg пишет доп. файлы
        deleteIfExists(workDir.resolve("rc.log"));
        deleteIfExists(workDir.resolve("cheq.log"));
    }

    private static List<String> buildCommand(String exe, List<String> args) {
        // ProcessBuilder на Windows любит отделять exe, но у нас Linux POS. Всё равно — норм.
        List<String> cmd = new java.util.ArrayList<>();
        cmd.add(exe);
        cmd.addAll(args);
        return cmd;
    }

    private static void deleteIfExists(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (Exception ignore) {
        }
    }

    private static void sleepSilently(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String readFileWithSmallRetry(Path file, int attempts, long sleepMs) {
        for (int i = 0; i < attempts; i++) {
            if (Files.exists(file) && Files.isRegularFile(file)) {
                try {
                    return TextFileReader.readBestEffort(file);
                } catch (Exception ignore) {
                    return "";
                }
            }
            sleepSilently(sleepMs);
        }
        return "";
    }

    private static Map<String, String> parseRcOut(String rcText) {
        Map<String, String> m = new HashMap<>();
        if (rcText == null) {
            return m;
        }
        for (String raw : rcText.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (!k.isEmpty()) {
                    m.put(k, v);
                }
            } else {
                // формат "RC 000" или "RC:000"
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim();
                    String v = line.substring(colon + 1).trim();
                    if (!k.isEmpty()) {
                        m.put(k, v);
                    }
                } else {
                    String[] parts = line.split("\\s+", 2);
                    if (parts.length == 2) {
                        m.put(parts[0].trim(), parts[1].trim());
                    }
                }
            }
        }
        return m;
    }

    private static String findRcCode(Map<String, String> rcFields, String rcText) {
        if (rcFields.containsKey("RC")) {
            return rcFields.get("RC");
        }
        if (rcFields.containsKey("rc")) {
            return rcFields.get("rc");
        }
        if (rcFields.containsKey("RESULT")) {
            return rcFields.get("RESULT");
        }
        // fallback: первая группа цифр
        if (rcText != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b([0-9]{1,4})\\b").matcher(rcText);
            if (m.find()) {
                return m.group(1);
            }
        }
        return null;
    }
}
