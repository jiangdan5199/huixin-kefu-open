package com.huixin.outbound.ui.crm;

import android.content.Context;
import android.net.Uri;

import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.CsvCharsetParser;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 客户批量导入公共逻辑：CSV 解析（SAF + 自动编码）、按手机号反查 id、导入并回填可入队 id。
 *
 * <p>外呼任务新建页与客户管理导入弹窗共用，保证两条链路的表头映射与去重规则完全一致。
 */
public final class CustomerBatchHelper {

    private static final String TAG = "CustomerBatch";
    private static final int RESOLVE_PAGE_SIZE = 10000;

    private static final String[] NAME_HEADERS = {"姓名", "客户姓名", "客户名", "name"};
    private static final String[] PHONE_HEADERS = {"手机号", "电话", "联系电话", "手机", "号码", "phone", "mobile"};
    private static final String[] CITY_HEADERS = {"城市", "city"};
    private static final String[] BUDGET_HEADERS = {"预算", "budget"};
    private static final String[] SOURCE_HEADERS = {"来源", "source"};
    private static final String[] TAG_HEADERS = {"标签", "分组", "tag"};

    private CustomerBatchHelper() {
    }

    /** CSV 解析结果。 */
    public static final class ParsedCsv {
        /** 姓名与手机号均合法的行 */
        public final List<CustomerEntity> rows = new ArrayList<>();
        /** 数据行总数（不含表头） */
        public int totalRows;
        /** 姓名或手机号不合法的行数 */
        public int invalidRows;
        public String nameHeader = "";
        public String phoneHeader = "";
        public boolean headerRecognized;
    }

    /** 导入并反查 id 的结果。 */
    public static final class ImportOutcome {
        public CustomerRepository.ImportResult result = new CustomerRepository.ImportResult();
        /** 本批客户在库中的 id（含原本已存在的重复号码） */
        public final List<Long> customerIds = new ArrayList<>();
    }

    /** 在 IO 线程读取并解析 CSV（自动识别 UTF-8 / GBK），结果回主线程。 */
    public static void parseCsv(Context context, Uri uri, RepositoryCallback<ParsedCsv> cb) {
        Context app = context.getApplicationContext();
        AppExecutors.io().execute(() -> {
            ParsedCsv parsed = new ParsedCsv();
            try (InputStream input = app.getContentResolver().openInputStream(uri)) {
                if (input == null) {
                    throw new IOException("无法读取所选文件");
                }
                List<Map<String, String>> records = CsvCharsetParser.parseWithHeader(input);
                if (records.isEmpty()) {
                    deliverParsed(cb, parsed);
                    return;
                }
                Set<String> headers = records.get(0).keySet();
                parsed.nameHeader = findHeader(headers, NAME_HEADERS);
                parsed.phoneHeader = findHeader(headers, PHONE_HEADERS);
                parsed.headerRecognized = !parsed.nameHeader.isEmpty() && !parsed.phoneHeader.isEmpty();
                String cityHeader = findHeader(headers, CITY_HEADERS);
                String budgetHeader = findHeader(headers, BUDGET_HEADERS);
                String sourceHeader = findHeader(headers, SOURCE_HEADERS);
                String tagHeader = findHeader(headers, TAG_HEADERS);

                for (Map<String, String> record : records) {
                    parsed.totalRows++;
                    String name = valueOf(record, parsed.nameHeader).trim();
                    String phone = PhoneUtil.normalize(valueOf(record, parsed.phoneHeader));
                    if (name.isEmpty() || !PhoneUtil.isValid(phone)) {
                        parsed.invalidRows++;
                        continue;
                    }
                    CustomerEntity entity = new CustomerEntity();
                    entity.name = name;
                    entity.phone = phone;
                    entity.tag = valueOf(record, tagHeader).trim();
                    Map<String, String> vars = new LinkedHashMap<>();
                    putIfPresent(vars, "城市", valueOf(record, cityHeader));
                    putIfPresent(vars, "预算", valueOf(record, budgetHeader));
                    putIfPresent(vars, "来源", valueOf(record, sourceHeader));
                    entity.customVarsJson = JsonUtil.fromStringMap(vars);
                    parsed.rows.add(entity);
                }
            } catch (IOException | RuntimeException error) {
                Logger.w(TAG, "CSV 解析失败", error);
                AppExecutors.runOnMain(() -> cb.onError(error));
                return;
            }
            deliverParsed(cb, parsed);
        });
    }

    /**
     * 解析「每行一位客户」的粘贴文本：识别 11 位手机号，其余字段按分隔符切分。
     *
     * <p>纯计算，不涉及 IO，可在主线程调用。
     *
     * @param source 写入自定义变量「来源」的值
     */
    public static List<CustomerEntity> parseFreeText(String text, String source) {
        List<CustomerEntity> rows = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return rows;
        }
        Set<String> seen = new HashSet<>();
        for (String line : text.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] rawTokens = trimmed.split("[,\\t，\\s]+");
            String phone = "";
            List<String> parts = new ArrayList<>();
            for (String token : rawTokens) {
                if (token == null || token.isEmpty()) {
                    continue;
                }
                if (phone.isEmpty()) {
                    String candidate = PhoneUtil.normalize(token);
                    if (PhoneUtil.isValid(candidate)) {
                        phone = candidate;
                        continue;
                    }
                }
                parts.add(token.trim());
            }
            if (phone.isEmpty() || !seen.add(phone)) {
                continue;
            }
            CustomerEntity entity = new CustomerEntity();
            String fallbackName = phone.length() >= 4 ? phone.substring(phone.length() - 4) : phone;
            entity.name = parts.isEmpty() ? "客户" + fallbackName : parts.get(0);
            entity.phone = phone;
            Map<String, String> vars = new LinkedHashMap<>();
            if (parts.size() > 1) {
                vars.put("城市", parts.get(1));
            }
            if (parts.size() > 2) {
                vars.put("备注", parts.get(2));
            }
            if (source != null && !source.trim().isEmpty()) {
                vars.put("来源", source.trim());
            }
            entity.customVarsJson = JsonUtil.fromStringMap(vars);
            rows.add(entity);
        }
        return rows;
    }

    /** 按归一化手机号反查客户 id（直接走索引精确查找，不受分页上限限制）。 */
    public static void resolveIdsByPhones(Context context, List<String> phones,
                                          RepositoryCallback<List<Long>> cb) {
        List<String> keys = new ArrayList<>();
        if (phones != null) {
            for (String phone : phones) {
                String normalized = PhoneUtil.normalize(phone);
                if (!normalized.isEmpty() && !keys.contains(normalized)) {
                    keys.add(normalized);
                }
            }
        }
        if (keys.isEmpty()) {
            cb.onSuccess(new ArrayList<>());
            return;
        }
        final Context app = context.getApplicationContext();
        AppExecutors.io().execute(() -> {
            try {
                com.huixin.outbound.data.db.dao.CustomerDao dao =
                        com.huixin.outbound.data.db.AppDatabase.get(app).customerDao();
                List<Long> ids = new ArrayList<>();
                for (String key : keys) {
                    CustomerEntity entity = dao.loadByPhone(key);
                    if (entity != null && !ids.contains(entity.id)) {
                        ids.add(entity.id);
                    }
                }
                AppExecutors.runOnMain(() -> cb.onSuccess(ids));
            } catch (Throwable error) {
                AppExecutors.runOnMain(() -> cb.onError(error));
            }
        });
    }

    /** 批量入库（按手机号去重）并回填本批客户 id，供任务队列直接使用。 */
    public static void importAndResolve(Context context, List<CustomerEntity> rows,
                                        RepositoryCallback<ImportOutcome> cb) {
        List<CustomerEntity> input = rows == null ? new ArrayList<>() : rows;
        CustomerRepository.get(context).importCustomers(input,
                new RepositoryCallback<CustomerRepository.ImportResult>() {
                    @Override
                    public void onSuccess(CustomerRepository.ImportResult result) {
                        List<String> phones = new ArrayList<>();
                        for (CustomerEntity row : input) {
                            if (row != null) {
                                phones.add(row.phone);
                            }
                        }
                        resolveIdsByPhones(context, phones, new RepositoryCallback<List<Long>>() {
                            @Override
                            public void onSuccess(List<Long> ids) {
                                ImportOutcome outcome = new ImportOutcome();
                                outcome.result = result == null
                                        ? new CustomerRepository.ImportResult() : result;
                                if (ids != null) {
                                    outcome.customerIds.addAll(ids);
                                }
                                cb.onSuccess(outcome);
                            }

                            @Override
                            public void onError(Throwable error) {
                                cb.onError(error);
                            }
                        });
                    }

                    @Override
                    public void onError(Throwable error) {
                        cb.onError(error);
                    }
                });
    }

    private static void deliverParsed(RepositoryCallback<ParsedCsv> cb, ParsedCsv parsed) {
        AppExecutors.runOnMain(() -> cb.onSuccess(parsed));
    }

    private static String findHeader(Set<String> headers, String[] candidates) {
        for (String candidate : candidates) {
            for (String header : headers) {
                if (header != null && header.trim().equalsIgnoreCase(candidate)) {
                    return header;
                }
            }
        }
        for (String candidate : candidates) {
            String lower = candidate.toLowerCase(Locale.CHINA);
            for (String header : headers) {
                if (header != null && header.trim().toLowerCase(Locale.CHINA).contains(lower)) {
                    return header;
                }
            }
        }
        return "";
    }

    private static String valueOf(Map<String, String> record, String header) {
        if (header == null || header.isEmpty()) {
            return "";
        }
        String value = record.get(header);
        return value == null ? "" : value;
    }

    private static void putIfPresent(Map<String, String> target, String key, String value) {
        String trimmed = value == null ? "" : value.trim();
        if (!trimmed.isEmpty()) {
            target.put(key, trimmed);
        }
    }
}
