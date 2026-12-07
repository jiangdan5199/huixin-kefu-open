package com.huixin.outbound.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CSV 解析器：先剥离 UTF-8 BOM，再以严格 UTF-8 解码，失败自动降级 GBK，
 * 彻底解决国内 Excel 导出 CSV 的中文乱码问题。
 */
public final class CsvCharsetParser {

    private static final String TAG = "CsvParser";
    private static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final int READ_BUFFER_SIZE = 8 * 1024;
    private static final byte BOM_0 = (byte) 0xEF;
    private static final byte BOM_1 = (byte) 0xBB;
    private static final byte BOM_2 = (byte) 0xBF;

    private CsvCharsetParser() {
    }

    /**
     * 解析为二维字符串表。
     *
     * @param in 输入流，方法内部负责读取但不关闭
     * @return 行列表，字段已去除引号并还原转义
     * @throws IOException 读取失败或文件超过 10MB
     */
    public static List<List<String>> parse(InputStream in) throws IOException {
        return parseText(decode(readAll(in)));
    }

    /**
     * 解析为字典列表，首行作为表头。
     *
     * @param in 输入流，方法内部负责读取但不关闭
     * @throws IOException 读取失败或文件超过 10MB
     */
    public static List<Map<String, String>> parseWithHeader(InputStream in) throws IOException {
        List<List<String>> rows = parse(in);
        List<Map<String, String>> result = new ArrayList<>();
        if (rows.isEmpty()) {
            return result;
        }
        List<String> headers = rows.get(0);
        for (int rowIndex = 1; rowIndex < rows.size(); rowIndex++) {
            List<String> row = rows.get(rowIndex);
            Map<String, String> item = new LinkedHashMap<>();
            for (int column = 0; column < row.size(); column++) {
                String header = column < headers.size() ? headers.get(column) : "";
                String key = header == null || header.trim().isEmpty() ? "列" + (column + 1) : header.trim();
                item.put(key, row.get(column));
            }
            result.add(item);
        }
        return result;
    }

    /**
     * 解析已解码的 CSV 文本（RFC4180：支持引号字段、"" 转义、CRLF/LF 与引号内换行）。
     */
    public static List<List<String>> parseText(String text) {
        List<List<String>> rows = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return rows;
        }
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        int length = text.length();
        for (int index = 0; index < length; index++) {
            char c = text.charAt(index);
            if (inQuotes) {
                if (c == '"') {
                    if (index + 1 < length && text.charAt(index + 1) == '"') {
                        field.append('"');
                        index++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
                continue;
            }
            if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && index + 1 < length && text.charAt(index + 1) == '\n') {
                    index++;
                }
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    /**
     * 读取全部字节，超过 10MB 抛出带明确提示的 IOException。
     */
    public static byte[] readAll(InputStream in) throws IOException {
        if (in == null) {
            throw new IOException("输入流为空，无法读取文件内容");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[READ_BUFFER_SIZE];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > MAX_BYTES) {
                throw new IOException("文件超过 10MB 上限，请拆分后再导入");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    /**
     * 解码字节：剥离 UTF-8 BOM → 严格 UTF-8 → 失败降级 GBK。
     */
    public static String decode(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return "";
        }
        byte[] body = raw;
        if (body.length >= 3 && body[0] == BOM_0 && body[1] == BOM_1 && body[2] == BOM_2) {
            body = Arrays.copyOfRange(body, 3, body.length);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body))
                    .toString();
        } catch (CharacterCodingException error) {
            Logger.w(TAG, "严格 UTF-8 解码失败，降级 GBK");
            try {
                return new String(body, Charset.forName("GBK"));
            } catch (Throwable fallbackError) {
                Logger.w(TAG, "GBK 解码不可用，回退宽松 UTF-8", fallbackError);
                return new String(body, StandardCharsets.UTF_8);
            }
        }
    }
}
