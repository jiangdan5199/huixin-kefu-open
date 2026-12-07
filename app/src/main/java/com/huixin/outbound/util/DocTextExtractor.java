package com.huixin.outbound.util;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 知识库文档文本提取：支持 TXT / MD / CSV / PDF / DOCX，零第三方依赖。
 */
public final class DocTextExtractor {

    private static final String TAG = "DocExtractor";
    private static final int DEFAULT_MAX_CHARS = 500;
    private static final int READ_BUFFER_SIZE = 8 * 1024;
    private static final int MAX_DOCX_ENTRY_BYTES = 16 * 1024 * 1024;

    private static final Pattern BOOK_TITLE_PATTERN = Pattern.compile("《([^》]{1,20})》");
    private static final Pattern QUOTE_PATTERN = Pattern.compile("[\"“]([^\"”]{2,20})[\"”]");
    private static final Pattern NUMBER_UNIT_PATTERN = Pattern.compile(
            "\\d+(?:\\.\\d+)?\\s?(?:万元|万|元|平米|平方米|个月|月|天|年|小时|分钟|%|折|家|人|台|套|公里|平)");
    private static final Pattern CJK_RUN_PATTERN = Pattern.compile("[\\u4e00-\\u9fa5]{2,}");
    private static final Pattern TAG_PATTERN = Pattern.compile("<[^>]*>");
    private static final String STOP_CHARS =
            "的了是在有和就都而及与着或之不也很到说要去会没看好这那我你他她它们个上下里中为以于对把被让给请您吗呢吧啊哦嗯";

    private DocTextExtractor() {
    }

    /**
     * 提取文档纯文本。
     *
     * @param ctx 上下文
     * @param uri SAF 返回的文件 Uri
     * @return 归一化后的文本
     * @throws IOException 文件无法读取、类型不支持或未提取到文本
     */
    public static String extract(Context ctx, Uri uri) throws IOException {
        if (ctx == null || uri == null) {
            throw new IOException("未选择文件");
        }
        ContentResolver resolver = ctx.getContentResolver();
        String displayName = resolveDisplayName(resolver, uri);
        String extension = resolveExtension(displayName, resolver.getType(uri));
        byte[] bytes = readAll(resolver, uri);
        String text;
        switch (extension) {
            case "txt":
            case "md":
            case "markdown":
            case "log":
                text = CsvCharsetParser.decode(bytes);
                break;
            case "csv":
                text = csvToText(CsvCharsetParser.parseText(CsvCharsetParser.decode(bytes)));
                break;
            case "pdf":
                text = PdfTextExtractor.extract(bytes);
                break;
            case "docx":
                text = docxToText(bytes);
                break;
            case "doc":
                throw new IOException("暂不支持旧版 .doc，请另存为 .docx 后再上传");
            default:
                throw new IOException("不支持的文件类型："
                        + (extension.isEmpty() ? displayName : extension)
                        + "，请上传 TXT / MD / CSV / PDF / DOCX");
        }
        String normalized = normalize(text);
        if (normalized.isEmpty()) {
            throw new IOException("未从文件中提取到可用文本，请检查文件内容是否为空");
        }
        return normalized;
    }

    /**
     * 按中英文句末标点切分，生成不超过 maxChars 且带 overlap 字符重叠的切片。
     *
     * @param text     原始文本
     * @param maxChars 单片最大字符数
     * @param overlap  相邻切片重叠字符数
     * @return 切片列表，永不含空串
     */
    public static List<String> chunk(String text, int maxChars, int overlap) {
        List<String> result = new ArrayList<>();
        if (text == null) {
            return result;
        }
        String normalized = text.trim();
        if (normalized.isEmpty()) {
            return result;
        }
        int max = maxChars <= 0 ? DEFAULT_MAX_CHARS : maxChars;
        int lap = overlap <= 0 ? 0 : Math.min(overlap, max - 1);
        List<String> sentences = splitSentences(normalized);
        String current = "";
        String prefix = "";
        for (String sentence : sentences) {
            String piece = sentence;
            while (piece.length() > max) {
                if (!current.isEmpty()) {
                    result.add(current);
                    prefix = tailOf(current, lap);
                    current = "";
                }
                int take = Math.max(1, max - prefix.length());
                String head = prefix + piece.substring(0, take);
                result.add(head);
                prefix = tailOf(head, lap);
                piece = piece.substring(take);
            }
            if (current.isEmpty()) {
                current = prefix + piece;
                if (current.length() > max) {
                    current = current.substring(current.length() - max);
                }
            } else if (current.length() + piece.length() <= max) {
                current = current + piece;
            } else {
                result.add(current);
                prefix = tailOf(current, lap);
                current = prefix + piece;
                if (current.length() > max) {
                    current = current.substring(current.length() - max);
                }
            }
        }
        if (!current.isEmpty()) {
            result.add(current);
        }
        List<String> filtered = new ArrayList<>();
        for (String item : result) {
            if (item != null && !item.trim().isEmpty()) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    /**
     * 提取关键词：优先书名号/引号词与「数字+单位」，其次高频中文 2～4 字词组。
     *
     * @param text 原始文本
     * @param max  最多返回的关键词数量
     * @return 以空格分隔的关键词串
     */
    public static String keywordsOf(String text, int max) {
        if (text == null || text.trim().isEmpty() || max <= 0) {
            return "";
        }
        Set<String> keywords = new LinkedHashSet<>();
        collectGroup(BOOK_TITLE_PATTERN, text, keywords, max);
        collectGroup(QUOTE_PATTERN, text, keywords, max);
        collectWhole(NUMBER_UNIT_PATTERN, text, keywords, max);
        if (keywords.size() < max) {
            for (String gram : topGrams(text, max - keywords.size())) {
                keywords.add(gram);
                if (keywords.size() >= max) {
                    break;
                }
            }
        }
        StringBuilder builder = new StringBuilder();
        for (String keyword : keywords) {
            if (builder.length() > 0) {
                builder.append(' ');
            }
            builder.append(keyword);
        }
        return builder.toString();
    }

    // ---------------- 内部实现 ----------------

    private static byte[] readAll(ContentResolver resolver, Uri uri) throws IOException {
        InputStream in = resolver.openInputStream(uri);
        if (in == null) {
            throw new IOException("无法打开所选文件，请重新选择");
        }
        try {
            return CsvCharsetParser.readAll(in);
        } finally {
            closeQuietly(in);
        }
    }

    private static String resolveDisplayName(ContentResolver resolver, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.trim().isEmpty()) {
                        return name.trim();
                    }
                }
            }
        } catch (Throwable error) {
            Logger.w(TAG, "读取文件名失败，改用路径推断", error);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        String segment = uri.getLastPathSegment();
        return segment == null ? "" : segment;
    }

    private static String resolveExtension(String displayName, String mimeType) {
        if (displayName != null) {
            int dot = displayName.lastIndexOf('.');
            if (dot >= 0 && dot < displayName.length() - 1) {
                return displayName.substring(dot + 1).toLowerCase(java.util.Locale.CHINA);
            }
        }
        if (mimeType == null) {
            return "";
        }
        String mime = mimeType.toLowerCase(java.util.Locale.CHINA);
        if (mime.contains("pdf")) {
            return "pdf";
        }
        if (mime.contains("wordprocessingml") || mime.contains("docx")) {
            return "docx";
        }
        if (mime.contains("msword")) {
            return "doc";
        }
        if (mime.contains("csv")) {
            return "csv";
        }
        if (mime.contains("markdown")) {
            return "md";
        }
        if (mime.startsWith("text/")) {
            return "txt";
        }
        return "";
    }

    private static String csvToText(List<List<String>> rows) {
        if (rows == null || rows.isEmpty()) {
            return "";
        }
        List<String> headers = rows.get(0);
        StringBuilder builder = new StringBuilder();
        for (int rowIndex = 1; rowIndex < rows.size(); rowIndex++) {
            List<String> row = rows.get(rowIndex);
            StringBuilder line = new StringBuilder();
            for (int column = 0; column < row.size(); column++) {
                String value = row.get(column) == null ? "" : row.get(column).trim();
                if (value.isEmpty()) {
                    continue;
                }
                String header = column < headers.size() ? headers.get(column) : "";
                if (line.length() > 0) {
                    line.append('；');
                }
                if (header != null && !header.trim().isEmpty()) {
                    line.append(header.trim()).append('：').append(value);
                } else {
                    line.append(value);
                }
            }
            if (line.length() > 0) {
                if (builder.length() > 0) {
                    builder.append('\n');
                }
                builder.append(line);
            }
        }
        return builder.toString();
    }

    private static String docxToText(byte[] bytes) throws IOException {
        ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes));
        try {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if ("word/document.xml".equals(entry.getName())) {
                    return stripDocxXml(readEntry(zip));
                }
            }
        } finally {
            closeQuietly(zip);
        }
        throw new IOException("DOCX 文件中未找到正文内容（word/document.xml），请确认文件未损坏");
    }

    private static String readEntry(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[READ_BUFFER_SIZE];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > MAX_DOCX_ENTRY_BYTES) {
                throw new IOException("DOCX 正文体积过大（超过 16MB 限制）");
            }
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String stripDocxXml(String xml) {
        String text = xml;
        text = text.replace("</w:p>", "\n");
        text = text.replace("</w:tr>", "\n");
        text = text.replace("<w:tab/>", "\t");
        text = text.replace("<w:tab />", "\t");
        text = text.replace("<w:br/>", "\n");
        text = text.replace("<w:br />", "\n");
        text = TAG_PATTERN.matcher(text).replaceAll("");
        return unescapeXml(text);
    }

    private static String unescapeXml(String text) {
        String result = text;
        result = result.replace("&lt;", "<");
        result = result.replace("&gt;", ">");
        result = result.replace("&quot;", "\"");
        result = result.replace("&apos;", "'");
        result = result.replace("&amp;", "&");
        Matcher matcher = Pattern.compile("&#(x?)([0-9a-fA-F]+);").matcher(result);
        StringBuffer buffer = new StringBuffer();
        while (matcher.find()) {
            try {
                int code = matcher.group(1).isEmpty()
                        ? Integer.parseInt(matcher.group(2), 10)
                        : Integer.parseInt(matcher.group(2), 16);
                String replacement = Character.isValidCodePoint(code)
                        ? new String(Character.toChars(code)) : "";
                matcher.appendReplacement(buffer, Matcher.quoteReplacement(replacement));
            } catch (NumberFormatException error) {
                matcher.appendReplacement(buffer, Matcher.quoteReplacement(matcher.group()));
            }
        }
        matcher.appendTail(buffer);
        return buffer.toString();
    }

    private static List<String> splitSentences(String text) {
        List<String> sentences = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int length = text.length();
        for (int index = 0; index < length; index++) {
            char c = text.charAt(index);
            current.append(c);
            if (!isSentenceEnd(text, index)) {
                continue;
            }
            while (index + 1 < length && isClosingMark(text.charAt(index + 1))) {
                index++;
                current.append(text.charAt(index));
            }
            addSentence(sentences, current);
        }
        addSentence(sentences, current);
        return sentences;
    }

    private static void addSentence(List<String> sentences, StringBuilder current) {
        String sentence = current.toString().trim();
        current.setLength(0);
        if (!sentence.isEmpty()) {
            sentences.add(sentence);
        }
    }

    private static boolean isSentenceEnd(String text, int index) {
        char c = text.charAt(index);
        if (c == '。' || c == '！' || c == '？' || c == '；' || c == '!' || c == '?'
                || c == ';' || c == '\n' || c == '\r') {
            return true;
        }
        if (c == '.') {
            if (index + 1 >= text.length()) {
                return true;
            }
            char next = text.charAt(index + 1);
            return Character.isWhitespace(next) || isClosingMark(next);
        }
        return false;
    }

    private static boolean isClosingMark(char c) {
        return c == '”' || c == '’' || c == '"' || c == '\'' || c == '）' || c == ')'
                || c == '》' || c == '】' || c == ']';
    }

    private static String tailOf(String text, int length) {
        if (length <= 0 || text.isEmpty()) {
            return "";
        }
        return text.length() <= length ? text : text.substring(text.length() - length);
    }

    private static void collectGroup(Pattern pattern, String text, Set<String> keywords, int max) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find() && keywords.size() < max) {
            String value = matcher.group(1);
            if (value != null && !value.trim().isEmpty()) {
                keywords.add(value.trim());
            }
        }
    }

    private static void collectWhole(Pattern pattern, String text, Set<String> keywords, int max) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find() && keywords.size() < max) {
            String value = matcher.group();
            if (value != null && !value.trim().isEmpty()) {
                keywords.add(value.trim());
            }
        }
    }

    private static List<String> topGrams(String text, int limit) {
        Map<String, Integer> counter = new HashMap<>();
        Matcher matcher = CJK_RUN_PATTERN.matcher(text);
        while (matcher.find()) {
            String run = matcher.group();
            for (int size = 2; size <= 4; size++) {
                for (int start = 0; start + size <= run.length(); start++) {
                    String gram = run.substring(start, start + size);
                    if (containsStopChar(gram)) {
                        continue;
                    }
                    Integer previous = counter.get(gram);
                    counter.put(gram, previous == null ? 1 : previous + 1);
                }
            }
        }
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counter.entrySet());
        final Map<String, Integer> scores = new HashMap<>();
        for (Map.Entry<String, Integer> entry : entries) {
            scores.put(entry.getKey(), entry.getValue() * entry.getKey().length());
        }
        java.util.Collections.sort(entries, (left, right) -> {
            int leftScore = scores.get(left.getKey());
            int rightScore = scores.get(right.getKey());
            if (leftScore != rightScore) {
                return Integer.compare(rightScore, leftScore);
            }
            return left.getKey().compareTo(right.getKey());
        });
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : entries) {
            if (result.size() >= limit) {
                break;
            }
            if (entry.getValue() < 2 && result.size() >= Math.max(1, limit / 2)) {
                continue;
            }
            result.add(entry.getKey());
        }
        return result;
    }

    private static boolean containsStopChar(String gram) {
        for (int index = 0; index < gram.length(); index++) {
            if (STOP_CHARS.indexOf(gram.charAt(index)) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String[] lines = text.split("\\r?\\n");
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.replace('\u0000', ' ').replaceAll("[ \\t]+", " ").trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(trimmed);
        }
        return builder.toString();
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // 关闭失败不影响已读取内容
        }
    }
}
