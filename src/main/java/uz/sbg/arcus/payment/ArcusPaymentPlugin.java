package uz.sbg.arcus.payment;

import org.slf4j.Logger;
import ru.crystals.pos.api.plugin.POSPlugin;
import ru.crystals.pos.api.plugin.PaymentPlugin;
import ru.crystals.pos.api.plugin.RefundPreparationPlugin;
import ru.crystals.pos.api.plugin.TransactionalRefundPlugin;
import ru.crystals.pos.api.plugin.payment.PaymentToRefundReplacement;
import ru.crystals.pos.api.plugin.payment.RefundPreparationResult;
import ru.crystals.pos.api.plugin.payment.TransactionalRefundResult;
import ru.crystals.pos.api.plugin.payment.PaymentResultData;
import ru.crystals.pos.api.plugin.payment.Payment;
import ru.crystals.pos.spi.IntegrationProperties;
import ru.crystals.pos.spi.ResBundle;
import ru.crystals.pos.spi.POS;
import ru.crystals.pos.spi.plugin.payment.*;
import ru.crystals.pos.spi.ui.UIForms;
import ru.crystals.pos.spi.ui.input.SumToPayFormListener;
import ru.crystals.pos.spi.ui.listener.CancelListener;
import ru.crystals.pos.spi.ui.listener.InputListener;
import uz.sbg.arcus.payment.arcus.*;
import uz.sbg.arcus.payment.util.AmountFormatter;

import javax.inject.Inject;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@POSPlugin(id = ArcusPaymentPlugin.PLUGIN_ID)
public class ArcusPaymentPlugin implements PaymentPlugin, TransactionalRefundPlugin, RefundPreparationPlugin {

    public static final String PLUGIN_ID = "uz.sbg.arcus.payment";

    // persisted fields (см. metainf.xml)
    public static final String KEY_RRN = "arcus.rrn";
    public static final String KEY_TERMINAL_ID = "arcus.terminal.id";
    public static final String KEY_MERCHANT_ID = "arcus.merchant.id";
    public static final String KEY_OPERATION_NUMBER = "arcus.operation.number";
    public static final String KEY_CARD_MASK = "arcus.card.mask";
    public static final String KEY_RC_CODE = "arcus.rc";
    public static final String KEY_RC_TEXT = "arcus.rc.text";

    // receipt-level marker (для fallback-логики в prepareRefund)
    public static final String KEY_REFUND_BY_PLUGIN_FAILED = "arcus.refund.by.plugin.failed";

    @Inject
    private UIForms ui;

    @Inject
    private IntegrationProperties props;

    @Inject
    private ResBundle res;

    @Inject
    private POS pos;

    @Inject
    private Logger log;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sbg-arcus-plugin");
        t.setDaemon(true);
        return t;
    });

    @Override
    public boolean isAvailable() {
        try {
            PluginConfig cfg = PluginConfig.from(props);
            return cfg.isSane();
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void doPayment(PaymentRequest paymentRequest) {
        try {
            PluginConfig cfg = PluginConfig.from(props);

            BigDecimal defaultSum = safeMoney(paymentRequest.getReceipt().getSurchargeSum());
            if (defaultSum.compareTo(BigDecimal.ZERO) <= 0) {
                showErrorThen(() -> paymentRequest.getPaymentCallback().paymentNotCompleted(null),
                        res.getString("internal.error"));
                return;
            }

            if (cfg.askSumToPay) {
                ui.showSumToPayForm(res.getString("enter.sum.to.pay"), defaultSum,
                        paymentRequest.getSumToPayMin(),
                        paymentRequest.getSumToPayMax(),
                        new SumToPayFormListener() {
                            @Override
                            public void eventSumEntered(BigDecimal sumToPay) {
                                BigDecimal sum = safeMoney(sumToPay);
                                startSale(paymentRequest, cfg, sum);
                            }

                            @Override
                            public void eventCanceled() {
                                paymentRequest.getPaymentCallback().paymentNotCompleted(null);
                            }
                        });
            } else {
                startSale(paymentRequest, cfg, defaultSum);
            }

        } catch (Exception e) {
            log.error("ARCUS: doPayment failed", e);
            showErrorThen(() -> paymentRequest.getPaymentCallback().paymentNotCompleted(null),
                    res.getString("internal.error") + " " + e.getMessage());
        }
    }

    @Override
    public void doPaymentCancel(CancelRequest cancelRequest) {
        PluginConfig cfg = buildConfigOrFail(cancelRequest.getPaymentCallback());
        if (cfg == null) {
            return;
        }

        final String rrn = safeGetString(cancelRequest.getPayment().getData().get(KEY_RRN));

        ui.showSpinnerFormWithCancel(res.getString("connecting"), new CancelListener() {
            @Override
            public void eventCanceled() {
                cfg.cancelCurrentProcess();
                cancelRequest.getPaymentCallback().paymentNotCompleted();
            }
        });

        executor.submit(() -> {
            try {
                ArcusClient client = cfg.buildClient(log);

                ArcusCommand cmd = (rrn != null)
                        ? ArcusCommand.cancelByRrn(cancelRequest.getPayment().getSum(), cfg.currency, rrn)
                        : ArcusCommand.cancelLast(null, cfg.currency);

                ArcusResult r = client.execute(cmd);

                if (cfg.isOkRc(r.getRcCode())) {
                    Payment payment = cancelRequest.getPayment();
                    PaymentResultData prd = cfg.dataFromResult(r);
                    for (Map.Entry<String, String> e : prd.getData().entrySet()) {
                        payment.setData(e.getKey(), e.getValue());
                    }
                    payment.getExtendedReceiptAttributesMap().putAll(prd.getExtendedReceiptAttributes());
                    if (r.getSlip() != null && !r.getSlip().trim().isEmpty()) {
                        payment.getSlips().add(r.getSlip());
                    }
                    cancelRequest.getPaymentCallback().paymentCompleted(payment);
                    return;
                }

                // Ошибка/не подтверждено. Для отмены часто допустимо продолжить без подтверждения терминала.
                String msg = buildRcMessage(r);
                showErrorThen(() -> cancelRequest.getPaymentCallback().paymentCompleted(cancelRequest.getPayment()),
                        msg + "\n\n" +
                                "Отмена терминала не подтверждена. Если вы уверены, что операция отменена на пин-паде, нажмите OK и продолжайте.\n" +
                                "Иначе выполните отмену вручную на терминале.");

            } catch (ArcusBusyException e) {
                showErrorThen(cancelRequest.getPaymentCallback()::paymentNotCompleted, res.getString("terminal.busy"));
            } catch (ArcusTimeoutException e) {
                showErrorThen(cancelRequest.getPaymentCallback()::paymentNotCompleted, res.getString("operation.timeout"));
            } catch (ArcusCanceledException e) {
                showErrorThen(cancelRequest.getPaymentCallback()::paymentNotCompleted, res.getString("operation.canceled"));
            } catch (ArcusException e) {
                showErrorThen(cancelRequest.getPaymentCallback()::paymentNotCompleted, res.getString("operation.failed") + "\n" + e.getMessage());
            } catch (Exception e) {
                showErrorThen(cancelRequest.getPaymentCallback()::paymentNotCompleted, res.getString("internal.error") + "\n" + e.getMessage());
            }
        });
    }

    @Override
    public void doRefund(RefundRequest refundRequest) {
        // НЕ-транзакционный возврат: RRN нужно вводить вручную.
        PluginConfig cfg;
        try {
            cfg = PluginConfig.from(props);
        } catch (Exception e) {
            refundRequest.getPaymentCallback().paymentNotCompleted(null);
            return;
        }

        if (!cfg.allowManualRrnInput) {
            showErrorThen(() -> refundRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("manual.rrn.disabled"));
            return;
        }

        BigDecimal sum = safeMoney(refundRequest.getSumToRefund());
        if (sum.compareTo(BigDecimal.ZERO) <= 0) {
            showErrorThen(() -> refundRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("internal.error"));
            return;
        }

        requestRrnAndRunRefund(cfg, sum, new RrnCallback() {
            @Override
            public void rrnProvided(String rrn) {
                startRefundNonTransactional(refundRequest, cfg, sum, rrn);
            }

            @Override
            public void canceled() {
                refundRequest.getPaymentCallback().paymentNotCompleted(null);
            }
        });
    }

    @Override
    public void doTransactionalRefund(TransactionalRefundRequest request) {
        PluginConfig cfg;
        try {
            cfg = PluginConfig.from(props);
        } catch (Exception e) {
            request.getOperationCallback().refundNotCompleted(null);
            return;
        }

        List<PaymentToRefund> list = request.getPaymentsToRefund();
        if (list == null || list.isEmpty()) {
            request.getOperationCallback().refundNotCompleted(null);
            return;
        }

        if (list.size() != 1 && !cfg.allowCombinedRefund) {
            showErrorThen(() -> request.getOperationCallback().refundNotCompleted(null), res.getString("combined.refund.not.supported"));
            return;
        }

        // В "правильной" схеме — один платеж -> один возврат.
        PaymentToRefund payment = list.get(0);
        BigDecimal sum = safeMoney(payment.getSumToRefund());

        String rrn = cfg.tryExtractRrnFromPayment(payment.getOriginalPayment());
        if (rrn != null) {
            startRefundTransactional(request, cfg, sum, rrn);
            return;
        }

        if (!cfg.allowManualRrnInput) {
            // помечаем, что возврат этим плагином не удался -> prepareRefund сможет разрешить fallback
            PaymentResultData d = new PaymentResultData(sum, new HashMap<>(), Collections.<String>emptyList(),
                    Collections.<String, Object>singletonMap(KEY_REFUND_BY_PLUGIN_FAILED, true));
            request.getOperationCallback().refundNotCompleted(new TransactionalRefundResult(d));
            return;
        }

        requestRrnAndRunRefund(cfg, sum, new RrnCallback() {
            @Override
            public void rrnProvided(String rrn) {
                startRefundTransactional(request, cfg, sum, rrn);
            }

            @Override
            public void canceled() {
                request.getOperationCallback().refundNotCompleted(null);
            }
        });
    }

    @Override
    public RefundPreparationResult prepareRefund(RefundPreparationRequest request) {
        PluginConfig cfg;
        try {
            cfg = PluginConfig.from(props);
        } catch (Exception e) {
            return new RefundPreparationResult(Collections.<PaymentToRefundReplacement>emptyList());
        }

        boolean failed = false;
        try {
            Object v = request.getRefundReceipt().getData().get(KEY_REFUND_BY_PLUGIN_FAILED);
            if (v instanceof Boolean) failed = (Boolean) v;
        } catch (Exception ignored) {
        }

        List<PaymentToRefundReplacement> replacements = new ArrayList<>();
        for (PaymentToRefund p : request.getPaymentsToRefund()) {
            String rrn = cfg.tryExtractRrnFromPayment(p.getOriginalPayment());
            String desc = rrn != null ? "RRN " + rrn : "RRN ?";

            PaymentToRefundReplacement r = PaymentToRefundReplacement.forPayments(Collections.singletonList(p), request.getPaySystemId())
                    .withDescription(res.getString("refund.arcus.name") + " (" + desc + ")")
                    .withRestrictRefundByPlugin(!(failed && cfg.allowCashFallbackOnFailedRefund));
            replacements.add(r);
        }

        return new RefundPreparationResult(replacements);
    }

    private void startSale(PaymentRequest paymentRequest, PluginConfig cfg, BigDecimal sum) {
        if (sum.compareTo(BigDecimal.ZERO) <= 0) {
            showErrorThen(() -> paymentRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("internal.error"));
            return;
        }

        ui.showSpinnerForm(res.getString("connecting"), res.getString("cancel"), new CancelListener() {
            @Override
            public void eventCanceled() {
                // просим клиента завершиться, но итог всё равно может быть неясен
                cfg.cancelCurrentProcess();
                paymentRequest.getPaymentCallback().paymentNotCompleted(null);
            }
        });

        executor.execute(() -> {
            try {
                ArcusClient client = cfg.buildClient(log);

                ArcusResult r = client.execute(ArcusCommand.sale(sum, cfg.currency));
                if (!cfg.isOkRc(r.getRcCode())) {
                    String msg = cfg.humanMessage(r);
                    showErrorThen(() -> paymentRequest.getPaymentCallback().paymentNotCompleted(null), msg);
                    return;
                }

                Payment payment = cfg.paymentFromResult(sum, r);
                paymentRequest.getPaymentCallback().paymentCompleted(payment);

            } catch (ArcusBusyException e) {
                showErrorThen(() -> paymentRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("terminal.busy"));
            } catch (ArcusTimeoutException e) {
                showErrorThen(() -> paymentRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("operation.timeout"));
            } catch (Exception e) {
                log.error("ARCUS: sale failed", e);
                showErrorThen(() -> paymentRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("internal.error"));
            }
        });
    }

    private void startRefundNonTransactional(RefundRequest refundRequest, PluginConfig cfg, BigDecimal sum, String rrn) {
        ui.showSpinnerForm(res.getString("connecting"), res.getString("cancel"), new CancelListener() {
            @Override
            public void eventCanceled() {
                cfg.cancelCurrentProcess();
                refundRequest.getPaymentCallback().paymentNotCompleted(null);
            }
        });

        executor.execute(() -> {
            try {
                ArcusClient client = cfg.buildClient(log);
                ArcusResult r = client.execute(ArcusCommand.refund(sum, cfg.currency, rrn));

                if (!cfg.isOkRc(r.getRcCode())) {
                    showErrorThen(() -> refundRequest.getPaymentCallback().paymentNotCompleted(null), cfg.humanMessage(r));
                    return;
                }

                Payment payment = cfg.paymentFromResult(sum, r);
                refundRequest.getPaymentCallback().paymentCompleted(payment);

            } catch (ArcusBusyException e) {
                showErrorThen(() -> refundRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("terminal.busy"));
            } catch (ArcusTimeoutException e) {
                showErrorThen(() -> refundRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("operation.timeout"));
            } catch (Exception e) {
                log.error("ARCUS: refund (non-transactional) failed", e);
                showErrorThen(() -> refundRequest.getPaymentCallback().paymentNotCompleted(null), res.getString("internal.error"));
            }
        });
    }

    private void startRefundTransactional(TransactionalRefundRequest request, PluginConfig cfg, BigDecimal sum, String rrn) {
        ui.showSpinnerForm(res.getString("connecting"), res.getString("cancel"), new CancelListener() {
            @Override
            public void eventCanceled() {
                cfg.cancelCurrentProcess();
                request.getOperationCallback().refundNotCompleted(null);
            }
        });

        executor.execute(() -> {
            try {
                ArcusClient client = cfg.buildClient(log);

                ArcusResult r = client.execute(ArcusCommand.refund(sum, cfg.currency, rrn));
                if (!cfg.isOkRc(r.getRcCode())) {
                    PaymentResultData d = new PaymentResultData(sum,
                            cfg.dataFromResult(r),
                            cfg.slipsFromResult(r),
                            Collections.<String, Object>singletonMap(KEY_REFUND_BY_PLUGIN_FAILED, true));
                    showErrorThen(() -> request.getOperationCallback().refundNotCompleted(new TransactionalRefundResult(d)),
                            cfg.humanMessage(r));
                    return;
                }

                PaymentResultData d = new PaymentResultData(sum,
                        cfg.dataFromResult(r),
                        cfg.slipsFromResult(r),
                        Collections.<String, Object>emptyMap());

                request.getOperationCallback().refundCompleted(new TransactionalRefundResult(d));

            } catch (ArcusBusyException e) {
                showErrorThen(() -> request.getOperationCallback().refundNotCompleted(null), res.getString("terminal.busy"));
            } catch (ArcusTimeoutException e) {
                showErrorThen(() -> request.getOperationCallback().refundNotCompleted(null), res.getString("operation.timeout"));
            } catch (Exception e) {
                log.error("ARCUS: transactional refund failed", e);
                showErrorThen(() -> request.getOperationCallback().refundNotCompleted(null), res.getString("internal.error"));
            }
        });
    }

    private void requestRrnAndRunRefund(PluginConfig cfg, BigDecimal sum, RrnCallback cb) {
        ui.showInputNumberForm(res.getString("rrn.input.title"),
                res.getString("rrn.input.hint"),
                "", // default
                20,
                true,
                new InputListener() {
                    @Override
                    public void eventInputComplete(String value) {
                        String rrn = (value == null) ? "" : value.trim();
                        if (!rrn.matches("[0-9]{8,20}")) {
                            showErrorThen(cb::canceled, res.getString("rrn.input.invalid"));
                            return;
                        }
                        cb.rrnProvided(rrn);
                    }

                    @Override
                    public void eventCanceled() {
                        cb.canceled();
                    }
                });
    }

    private interface RrnCallback {
        void rrnProvided(String rrn);

        void canceled();
    }

    private void showErrorThen(Runnable afterOk, String message) {
        ui.showMessageForm(message, "OK", new CancelListener() {
            @Override
            public void eventCanceled() {
                afterOk.run();
            }


    private static String safeGetString(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String buildRcMessage(ArcusResult r) {
        String rc = (r.getRcCode() == null) ? "?" : r.getRcCode();
        String txt = (r.getRcText() == null) ? "" : (" — " + r.getRcText());
        return "Код ответа: " + rc + txt + " (exitCode=" + r.getExitCode() + ")";
    }
        });
    }

    private static BigDecimal safeMoney(BigDecimal v) {
        if (v == null) return BigDecimal.ZERO;
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Вынесена отдельно, чтобы не размазывать чтение свойств по всему плагину.
     */
    static final class PluginConfig {
        final Path workdir;
        final Path cashreg;
        final int currency;
        final AmountFormatter amountFormatter;
        final long timeoutMs;
        final boolean askSumToPay;
        final boolean allowManualRrnInput;
        final boolean allowCombinedRefund;
        final boolean allowCashFallbackOnFailedRefund;

        // shared cancel hook
        private final ArcusClient.SharedProcessRef sharedProcRef;

        private PluginConfig(Path workdir, Path cashreg, int currency, AmountFormatter formatter, long timeoutMs,
                             boolean askSumToPay, boolean allowManualRrnInput, boolean allowCombinedRefund,
                             boolean allowCashFallbackOnFailedRefund, ArcusClient.SharedProcessRef sharedProcRef) {
            this.workdir = workdir;
            this.cashreg = cashreg;
            this.currency = currency;
            this.amountFormatter = formatter;
            this.timeoutMs = timeoutMs;
            this.askSumToPay = askSumToPay;
            this.allowManualRrnInput = allowManualRrnInput;
            this.allowCombinedRefund = allowCombinedRefund;
            this.allowCashFallbackOnFailedRefund = allowCashFallbackOnFailedRefund;
            this.sharedProcRef = sharedProcRef;
        }

        static PluginConfig from(IntegrationProperties props) {
            String workdirStr = props.getServiceProperties().get("arcus.workdir");
            String cashregStr = props.getServiceProperties().get("arcus.cashreg.path");

            if (workdirStr == null || workdirStr.trim().isEmpty()) {
                throw new IllegalArgumentException("arcus.workdir is empty");
            }
            if (cashregStr == null || cashregStr.trim().isEmpty()) {
                throw new IllegalArgumentException("arcus.cashreg.path is empty");
            }

            int currency = parseInt(props.getServiceProperties().get("arcus.currency"), 860);
            String fmt = safeStr(props.getServiceProperties().get("arcus.amount.format"), "minor");
            AmountFormatter.Format f = "decimal".equalsIgnoreCase(fmt) ? AmountFormatter.Format.DECIMAL : AmountFormatter.Format.MINOR;
            AmountFormatter formatter = new AmountFormatter(f);

            long timeoutMs = parseLong(props.getServiceProperties().get("arcus.timeout.ms"), 120_000L);

            boolean askSum = parseBool(props.getPluginProperties().get("arcus.ui.ask.sum"), false);
            boolean allowManual = parseBool(props.getPluginProperties().get("allow.manual.rrn.input"), true);
            boolean allowCombined = parseBool(props.getPluginProperties().get("allow.combined.refund"), false);
            String cashFallbackRaw = props.getPluginProperties().get("allow.cash.fallback");
            if (cashFallbackRaw == null) cashFallbackRaw = props.getPluginProperties().get("allow.cash.fallback.on.failed.refund");
            boolean allowCashFallback = parseBool(cashFallbackRaw, false);

            Path workdir = Paths.get(workdirStr);
            Path cashreg = Paths.get(cashregStr);

            // Общая ссылка на текущий процесс (для CancelListener)
            ArcusClient.SharedProcessRef ref = ArcusClient.SharedProcessRef.getGlobal();

            return new PluginConfig(workdir, cashreg, currency, formatter, timeoutMs, askSum, allowManual, allowCombined, allowCashFallback, ref);
        }

        boolean isSane() {
            return workdir != null && cashreg != null;
        }

        ArcusClient buildClient(Logger log) {
            ArcusRcDictionary dict = ArcusRcDictionary.load(workdir, log);
            return new ArcusClient(cashreg, workdir, currency, amountFormatter, timeoutMs, dict, log, sharedProcRef);
        }

        void cancelCurrentProcess() {
            sharedProcRef.cancel();
        }

        boolean isOkRc(String rc) {
            if (rc == null) return false;
            String c = rc.trim();
            return "0".equals(c) || "000".equals(c) || "00".equals(c);
        }

        String humanMessage(ArcusResult r) {
            if (r == null) return "";
            String rc = r.getRcCode();
            String text = r.getRcText();
            if (text == null || text.trim().isEmpty()) {
                text = "RC=" + rc;
            } else {
                text = text + " (RC=" + rc + ")";
            }
            return resSafe(text);
        }

        Payment paymentFromResult(BigDecimal sum, ArcusResult r) {
            Payment p = new Payment();
            p.setSum(sum);
            p.setPaySystemId(PLUGIN_ID);
            p.setData(dataFromResult(r));
            p.setSlips(slipsFromResult(r));

            // дублируем ключевое в ext receipt attrs (чтобы печатать/видеть без экспорта)
            Map<String, Object> ext = new HashMap<>();
            if (r.getSlipFields().get("rrn") != null) {
                ext.put(KEY_RRN, r.getSlipFields().get("rrn"));
            }
            if (!ext.isEmpty()) {
                p.setExtendedReceiptAttributesMap(ext);
            }
            return p;
        }

        Map<String, Object> dataFromResult(ArcusResult r) {
            Map<String, Object> data = new HashMap<>();

            if (r.getRcCode() != null) data.put(KEY_RC_CODE, r.getRcCode());
            if (r.getRcText() != null) data.put(KEY_RC_TEXT, r.getRcText());

            String rrn = r.getSlipFields().get("rrn");
            if (rrn != null) data.put(KEY_RRN, rrn);

            String terminalId = r.getSlipFields().get("terminalId");
            if (terminalId != null) data.put(KEY_TERMINAL_ID, terminalId);

            String merchantId = r.getSlipFields().get("merchantId");
            if (merchantId != null) data.put(KEY_MERCHANT_ID, merchantId);

            String opNum = r.getSlipFields().get("operationNumber");
            if (opNum != null) data.put(KEY_OPERATION_NUMBER, opNum);

            String cardMask = r.getSlipFields().get("cardMask");
            if (cardMask != null) data.put(KEY_CARD_MASK, cardMask);

            return data;
        }

        List<String> slipsFromResult(ArcusResult r) {
            if (r.getSlip() == null || r.getSlip().trim().isEmpty()) {
                return Collections.emptyList();
            }
            return Collections.singletonList(r.getSlip());
        }

        String tryExtractRrnFromPayment(ru.crystals.pos.spi.receipt.ProcessedPayment payment) {
            if (payment == null) return null;

            // 1) Пытаемся взять из сохранённых данных платежа (надежнее и быстрее)
            try {
                if (payment.getData() != null) {
                    String v = payment.getData().get(KEY_RRN);
                    if (v != null) {
                        String s = v.trim();
                        if (s.matches("[0-9]{8,20}")) return s;
                    }
                }
            } catch (Exception ignored) {
            }

            // 2) Фоллбек: парсим банковский слип (часто RRN хранится только там)
            try {
                List<String> slips = payment.getBankSlip();
                if (slips != null) {
                    for (String slip : slips) {
                        if (slip == null) continue;
                        Map<String, String> m = ArcusSlipParser.parse(slip);
                        String rrn = m.get("rrn");
                        if (rrn != null) {
                            String s = rrn.trim();
                            if (s.matches("[0-9]{8,20}")) return s;
                        }
                    }
                }
            } catch (Exception ignored) {
            }

            return null;
        }

        private static String safeStr(String s, String def) {
            if (s == null) return def;
            String t = s.trim();
            return t.isEmpty() ? def : t;
        }

        private static int parseInt(String s, int def) {
            try {
                return Integer.parseInt(safeStr(s, String.valueOf(def)));
            } catch (Exception e) {
                return def;
            }
        }

        private static long parseLong(String s, long def) {
            try {
                return Long.parseLong(safeStr(s, String.valueOf(def)));
            } catch (Exception e) {
                return def;
            }
        }

        private static boolean parseBool(String s, boolean def) {
            if (s == null) return def;
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (t.equals("true") || t.equals("1") || t.equals("yes") || t.equals("y")) return true;
            if (t.equals("false") || t.equals("0") || t.equals("no") || t.equals("n")) return false;
            return def;
        }

        private static String resSafe(String msg) {
            return msg == null ? "" : msg;
        }
    }
}
