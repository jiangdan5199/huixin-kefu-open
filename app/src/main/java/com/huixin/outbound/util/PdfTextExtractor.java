package com.huixin.outbound.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * 零依赖 PDF 文本提取器：解析未压缩与 FlateDecode 流，抽取文本显示算子（Tj / TJ / ' / "），
 * 并尽力解析 ToUnicode CMap 以还原中文。
 */
final class PdfTextExtractor {

    private static final int MAX_STREAM_BYTES = 8 * 1024 * 1024;
    private static final int INFLATE_BUFFER_SIZE = 8 * 1024;
    private static final int TJ_KERNING_GAP = -180;

    private PdfTextExtractor() {
    }

    /**
     * 提取 PDF 文本。
     *
     * @param raw PDF 原始字节
     * @return 归一化后的文本
     * @throws IOException 文件非法或未提取到任何文本
     */
    static String extract(byte[] raw) throws IOException {
        if (raw == null || raw.length < 8) {
            throw new IOException("PDF 文件内容为空或已损坏");
        }
        String latin = new String(raw, StandardCharsets.ISO_8859_1);
        int header = latin.indexOf("%PDF-");
        if (header < 0 || header > 1024) {
            throw new IOException("不是有效的 PDF 文件，请确认文件未被加密或损坏");
        }
        List<byte[]> streams = collectStreams(raw);
        CMapTable table = new CMapTable();
        List<byte[]> contents = new ArrayList<>();
        for (byte[] body : streams) {
            byte[] data = inflate(body);
            if (data == null) {
                data = body;
            }
            String text = new String(data, StandardCharsets.ISO_8859_1);
            if (text.contains("begincmap")) {
                parseCMap(text, table);
            } else {
                contents.add(data);
            }
        }
        StringBuilder out = new StringBuilder();
        for (byte[] data : contents) {
            appendText(new String(data, StandardCharsets.ISO_8859_1), table, out);
            out.append('\n');
        }
        String result = normalize(out.toString());
        if (result.isEmpty()) {
            throw new IOException("未能从 PDF 中提取到文本（可能是扫描件或纯图片 PDF），请上传文字版 PDF");
        }
        return result;
    }

    // ---------------- 流收集与解压 ----------------

    private static List<byte[]> collectStreams(byte[] raw) {
        List<byte[]> streams = new ArrayList<>();
        String latin = new String(raw, StandardCharsets.ISO_8859_1);
        int from = 0;
        while (true) {
            int start = latin.indexOf("stream", from);
            if (start < 0) {
                break;
            }
            if (start >= 3 && latin.startsWith("endstream", start - 3)) {
                from = start + 6;
                continue;
            }
            int dataStart = start + 6;
            if (dataStart < latin.length() && latin.charAt(dataStart) == '\r') {
                dataStart++;
            }
            if (dataStart < latin.length() && latin.charAt(dataStart) == '\n') {
                dataStart++;
            }
            int end = latin.indexOf("endstream", dataStart);
            if (end < 0) {
                break;
            }
            int dataEnd = end;
            if (dataEnd > dataStart && latin.charAt(dataEnd - 1) == '\n') {
                dataEnd--;
            }
            if (dataEnd > dataStart && latin.charAt(dataEnd - 1) == '\r') {
                dataEnd--;
            }
            if (dataEnd > dataStart) {
                streams.add(Arrays.copyOfRange(raw, dataStart, dataEnd));
            }
            from = end + 9;
        }
        return streams;
    }

    private static byte[] inflate(byte[] body) {
        byte[] result = tryInflate(body, false);
        if (result == null) {
            result = tryInflate(body, true);
        }
        return result;
    }

    private static byte[] tryInflate(byte[] body, boolean nowrap) {
        Inflater inflater = new Inflater(nowrap);
        try {
            inflater.setInput(body);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[INFLATE_BUFFER_SIZE];
            while (!inflater.finished() && out.size() < MAX_STREAM_BYTES) {
                int produced = inflater.inflate(buffer);
                if (produced == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                out.write(buffer, 0, produced);
            }
            return out.size() > 0 ? out.toByteArray() : null;
        } catch (DataFormatException error) {
            return null;
        } finally {
            inflater.end();
        }
    }

    // ---------------- ToUnicode CMap ----------------

    private static void parseCMap(String text, CMapTable table) {
        int position = 0;
        while (position < text.length()) {
            int charStart = text.indexOf("beginbfchar", position);
            int rangeStart = text.indexOf("beginbfrange", position);
            if (charStart < 0 && rangeStart < 0) {
                return;
            }
            boolean isCharBlock = charStart >= 0 && (rangeStart < 0 || charStart < rangeStart);
            int blockStart = isCharBlock ? charStart + 11 : rangeStart + 12;
            int blockEnd = text.indexOf(isCharBlock ? "endbfchar" : "endbfrange", blockStart);
            if (blockEnd < 0) {
                return;
            }
            parseCMapBlock(text.substring(blockStart, blockEnd), isCharBlock, table);
            position = blockEnd + 8;
        }
    }

    private static void parseCMapBlock(String block, boolean isCharBlock, CMapTable table) {
        int[] end = new int[1];
        int index = 0;
        while (index < block.length()) {
            if (block.charAt(index) != '<') {
                index++;
                continue;
            }
            String low = readHex(block, index, end);
            index = end[0];
            int codeLength = Math.max(1, low.length() / 2);
            int next = block.indexOf('<', index);
            if (next < 0) {
                return;
            }
            String second = readHex(block, next, end);
            index = end[0];
            if (isCharBlock) {
                table.put(parseHexInt(low), codeLength, decodeHexUnicode(second));
                continue;
            }
            int lowCode = parseHexInt(low);
            int highCode = parseHexInt(second);
            if (lowCode < 0 || highCode < lowCode) {
                continue;
            }
            int cursor = skipSpaces(block, index);
            if (cursor < block.length() && block.charAt(cursor) == '[') {
                int close = block.indexOf(']', cursor);
                if (close < 0) {
                    return;
                }
                String array = block.substring(cursor + 1, close);
                int code = lowCode;
                int pointer = 0;
                while (pointer < array.length() && code <= highCode) {
                    if (array.charAt(pointer) == '<') {
                        String item = readHex(array, pointer, end);
                        pointer = end[0];
                        table.put(code++, codeLength, decodeHexUnicode(item));
                    } else {
                        pointer++;
                    }
                }
                index = close + 1;
                continue;
            }
            int dstIndex = block.indexOf('<', index);
            if (dstIndex < 0) {
                return;
            }
            String destination = readHex(block, dstIndex, end);
            index = end[0];
            int base = parseHexInt(destination);
            int destinationLength = Math.max(1, destination.length() / 2);
            if (base < 0) {
                continue;
            }
            for (int code = lowCode; code <= highCode; code++) {
                table.put(code, codeLength, unicodeOf(base + (code - lowCode), destinationLength));
            }
        }
    }

    private static String decodeHexUnicode(String hex) {
        if (hex == null || hex.isEmpty()) {
            return "";
        }
        int byteLength = hex.length() / 2;
        if (byteLength <= 0) {
            return "";
        }
        if (byteLength == 1) {
            return String.valueOf((char) parseHexInt(hex));
        }
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index + 4 <= hex.length(); index += 4) {
            builder.append((char) parseHexInt(hex.substring(index, index + 4)));
        }
        return builder.toString();
    }

    private static String unicodeOf(int code, int byteLength) {
        if (byteLength == 1) {
            return String.valueOf((char) (code & 0xFF));
        }
        return String.valueOf((char) (code & 0xFFFF));
    }

    private static int parseHexInt(String hex) {
        if (hex == null || hex.isEmpty()) {
            return -1;
        }
        try {
            return (int) Long.parseLong(hex, 16);
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    private static String readHex(String source, int start, int[] endOut) {
        int close = source.indexOf('>', start);
        if (close < 0) {
            endOut[0] = source.length();
            return "";
        }
        endOut[0] = close + 1;
        String raw = source.substring(start + 1, close).replaceAll("\\s", "");
        return raw;
    }

    private static int skipSpaces(String source, int from) {
        int index = from;
        while (index < source.length() && Character.isWhitespace(source.charAt(index))) {
            index++;
        }
        return index;
    }

    // ---------------- 内容流文本算子 ----------------

    private static void appendText(String content, CMapTable table, StringBuilder out) {
        List<String> operands = new ArrayList<>();
        List<Object> arrayItems = new ArrayList<>();
        boolean inArray = false;
        int[] end = new int[1];
        int index = 0;
        int length = content.length();
        while (index < length) {
            char c = content.charAt(index);
            if (c == '%') {
                while (index < length && content.charAt(index) != '\n' && content.charAt(index) != '\r') {
                    index++;
                }
                continue;
            }
            if (c == '(') {
                String literal = readLiteral(content, index, end);
                index = end[0];
                String decoded = decodeBytes(toBytes(literal), table);
                if (inArray) {
                    arrayItems.add(decoded);
                } else {
                    operands.add(decoded);
                }
                continue;
            }
            if (c == '<') {
                if (index + 1 < length && content.charAt(index + 1) == '<') {
                    int close = content.indexOf(">>", index + 2);
                    index = close < 0 ? length : close + 2;
                    continue;
                }
                String hex = readHex(content, index, end);
                index = end[0];
                String decoded = decodeBytes(hexToBytes(hex), table);
                if (inArray) {
                    arrayItems.add(decoded);
                } else {
                    operands.add(decoded);
                }
                continue;
            }
            if (c == '[') {
                inArray = true;
                arrayItems.clear();
                index++;
                continue;
            }
            if (c == ']') {
                inArray = false;
                index++;
                continue;
            }
            if (c == '/') {
                index++;
                while (index < length && !isDelimiter(content.charAt(index))) {
                    index++;
                }
                continue;
            }
            if (isNumberStart(content, index)) {
                int start = index;
                while (index < length && isNumberChar(content.charAt(index))) {
                    index++;
                }
                if (inArray) {
                    try {
                        arrayItems.add(Double.valueOf(content.substring(start, index)));
                    } catch (NumberFormatException ignored) {
                        // 非数字内容直接忽略
                    }
                }
                continue;
            }
            if (isOperatorChar(c)) {
                int start = index;
                while (index < length && isOperatorChar(content.charAt(index))) {
                    index++;
                }
                applyOperator(content.substring(start, index), operands, arrayItems, out);
                operands.clear();
                arrayItems.clear();
                inArray = false;
                continue;
            }
            index++;
        }
    }

    private static void applyOperator(String operator, List<String> operands,
                                      List<Object> arrayItems, StringBuilder out) {
        if ("Tj".equals(operator)) {
            if (!operands.isEmpty()) {
                out.append(operands.get(operands.size() - 1));
            }
            return;
        }
        if ("'".equals(operator) || "\"".equals(operator)) {
            out.append('\n');
            if (!operands.isEmpty()) {
                out.append(operands.get(operands.size() - 1));
            }
            return;
        }
        if ("TJ".equals(operator)) {
            for (Object item : arrayItems) {
                if (item instanceof String) {
                    out.append((String) item);
                } else if (item instanceof Double && (Double) item < TJ_KERNING_GAP) {
                    out.append(' ');
                }
            }
            return;
        }
        if ("Td".equals(operator) || "TD".equals(operator) || "T*".equals(operator)
                || "ET".equals(operator) || "Tm".equals(operator)) {
            out.append('\n');
        }
    }

    private static String readLiteral(String source, int start, int[] endOut) {
        StringBuilder builder = new StringBuilder();
        int depth = 1;
        int index = start + 1;
        while (index < source.length()) {
            char c = source.charAt(index);
            if (c == '\\') {
                index++;
                if (index >= source.length()) {
                    break;
                }
                char escaped = source.charAt(index);
                switch (escaped) {
                    case 'n':
                        builder.append('\n');
                        break;
                    case 'r':
                        builder.append('\r');
                        break;
                    case 't':
                        builder.append('\t');
                        break;
                    case 'b':
                        builder.append('\b');
                        break;
                    case 'f':
                        builder.append('\f');
                        break;
                    case '(':
                    case ')':
                    case '\\':
                        builder.append(escaped);
                        break;
                    case '\r':
                        if (index + 1 < source.length() && source.charAt(index + 1) == '\n') {
                            index++;
                        }
                        break;
                    case '\n':
                        break;
                    default:
                        if (escaped >= '0' && escaped <= '7') {
                            int value = escaped - '0';
                            int digits = 1;
                            while (digits < 3 && index + 1 < source.length()
                                    && source.charAt(index + 1) >= '0'
                                    && source.charAt(index + 1) <= '7') {
                                index++;
                                value = value * 8 + (source.charAt(index) - '0');
                                digits++;
                            }
                            builder.append((char) (value & 0xFF));
                        } else {
                            builder.append(escaped);
                        }
                        break;
                }
                index++;
                continue;
            }
            if (c == '(') {
                depth++;
                builder.append(c);
                index++;
                continue;
            }
            if (c == ')') {
                depth--;
                index++;
                if (depth == 0) {
                    break;
                }
                builder.append(c);
                continue;
            }
            builder.append(c);
            index++;
        }
        endOut[0] = index;
        return builder.toString();
    }

    private static byte[] toBytes(String literal) {
        byte[] bytes = new byte[literal.length()];
        for (int index = 0; index < literal.length(); index++) {
            bytes[index] = (byte) literal.charAt(index);
        }
        return bytes;
    }

    private static byte[] hexToBytes(String hex) {
        int length = hex.length() / 2;
        byte[] bytes = new byte[length];
        for (int index = 0; index < length; index++) {
            int value = parseHexInt(hex.substring(index * 2, index * 2 + 2));
            bytes[index] = (byte) (value < 0 ? 0 : value);
        }
        return bytes;
    }

    private static String decodeBytes(byte[] bytes, CMapTable table) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        if (table.hasTwoByte() && bytes.length % 2 == 0) {
            StringBuilder builder = new StringBuilder();
            boolean matched = true;
            for (int index = 0; index < bytes.length; index += 2) {
                int code = ((bytes[index] & 0xFF) << 8) | (bytes[index + 1] & 0xFF);
                String mapped = table.twoByte.get(code);
                if (mapped == null) {
                    matched = false;
                    break;
                }
                builder.append(mapped);
            }
            if (matched) {
                return builder.toString();
            }
        }
        if (table.hasOneByte()) {
            StringBuilder builder = new StringBuilder();
            for (byte value : bytes) {
                String mapped = table.oneByte.get(value & 0xFF);
                builder.append(mapped != null ? mapped : (char) (value & 0xFF));
            }
            return builder.toString();
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException error) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }

    private static boolean isDelimiter(char c) {
        return Character.isWhitespace(c) || "()<>[]{}/%".indexOf(c) >= 0;
    }

    private static boolean isNumberStart(String source, int index) {
        char c = source.charAt(index);
        if (c >= '0' && c <= '9') {
            return true;
        }
        if (c == '-' || c == '+' || c == '.') {
            return index + 1 < source.length() && source.charAt(index + 1) >= '0'
                    && source.charAt(index + 1) <= '9';
        }
        return false;
    }

    private static boolean isNumberChar(char c) {
        return (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '+' || c == 'e' || c == 'E';
    }

    private static boolean isOperatorChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '*' || c == '\'' || c == '"';
    }

    private static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String[] lines = raw.split("\\r?\\n");
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.replaceAll("[ \\t\\u0000]+", " ").trim();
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

    /** ToUnicode 映射表：按编码字节长度区分单字节与双字节码位。 */
    private static final class CMapTable {
        private final Map<Integer, String> oneByte = new HashMap<>();
        private final Map<Integer, String> twoByte = new HashMap<>();

        private void put(int code, int codeLength, String value) {
            if (code < 0 || value == null || value.isEmpty()) {
                return;
            }
            if (codeLength >= 2) {
                twoByte.put(code, value);
            } else {
                oneByte.put(code, value);
            }
        }

        private boolean hasOneByte() {
            return !oneByte.isEmpty();
        }

        private boolean hasTwoByte() {
            return !twoByte.isEmpty();
        }
    }
}
