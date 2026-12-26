package com.huixin.outbound.service.ai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TTS 播报前文本清洗器（开发规范 8.4）。
 *
 * <p>职责：剔除 Markdown 残留、Emoji、括号动作描写与未知方括号标签；
 * 放行白名单内的行内情感/富语言标签；把区间符号转为中文「到」；
 * 过滤空句与纯标点片段；并按语义停顿切分为可流式下发的短句。
 */
public final class TtsTextSanitizer {

    /**
     * 行内方括号标签一律剔除。
     *
     * <p>实测：qwen-audio-3.1-tts-flash 会把 [excited]、[laughter] 等标签直接朗读出来
     * （带标签音频比纯文本长约 1.4 秒），因此不能透传。情感表达统一通过 TTS 的
     * instruction 参数与口语标点控制。
     */
    private static final Set<String> ALLOWED_TAGS = new HashSet<>();

    /** Markdown 残留符号。 */
    private static final Pattern MARKDOWN = Pattern.compile("[*#_`>]+");

    /**
     * 仅剔除舞台/语气括注描写（如“（微笑）”“(sigh)”），保留事实限定括号（如“（不含耗材）”），
     * 避免知识库条件条款在播报时被静默删除引发误承诺。
     */
    private static final Pattern ACTION_PAREN = Pattern.compile(
            "[（(](?:微?笑|轻笑|笑声?|叹气|停顿|沉默|吸气|呼气|顿了顿|语气[^）)]{0,10}|语速[^）)]{0,10}|clap|laugh(?:ter|ing)?|sigh|pause|smile)[）)]",
            Pattern.CASE_INSENSITIVE);

    /** 方括号标签，用于白名单判定。 */
    private static final Pattern BRACKET_TAG = Pattern.compile("\\[([^\\]]{1,24})]");

    /** Emoji 与扩展象形符号（按 Unicode 码点匹配 Emoji 区块，保留 CJK 扩充汉字）。 */
    private static final Pattern EMOJI = Pattern.compile(
            "[\\x{1F300}-\\x{1FAFF}\\u2190-\\u21FF\\u2600-\\u27BF\\uFE0F]");

    /** 区间符号：15-20万 / 5~7个月（排除 400-123-4567 等连续号码与四位以上数字）。 */
    private static final Pattern RANGE = Pattern.compile("(?<![\\d-])(\\d{1,3})\\s*[-~～]\\s*(\\d{1,3})(?![\\d-])");

    private static final Pattern CURRENCY_SYMBOL = Pattern.compile("[¥￥]\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern ISO_DATE = Pattern.compile("(?<!\\d)(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})(?!\\d)");
    private static final Pattern CLOCK_TIME = Pattern.compile("(?<!\\d)([01]?\\d|2[0-3]):([0-5]\\d)(?!\\d)");
    private static final Pattern HOTLINE_NUMBER = Pattern.compile("(?<!\\d)((?:400|800))[\\s-]?(\\d{3,4})[\\s-]?(\\d{3,4})(?!\\d)");
    private static final Pattern LANDLINE_NUMBER = Pattern.compile("(?<!\\d)(0\\d{2,3})-(\\d{7,8})(?!\\d)");
    private static final Pattern MOBILE_NUMBER = Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern LONG_DIGIT_CODE = Pattern.compile("(?<!\\d)(\\d{6,})(?!\\d)");
    private static final Pattern PERCENT_PATTERN = Pattern.compile("(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*%");
    private static final Pattern NUMBER_WITH_UNIT = Pattern.compile(
            "(?<![\\d.])(\\d{1,5}(?:\\.\\d{1,2})?)\\s*(万元|千元|元|块钱|块|折|个月|周年|年|天|小时|分钟|位|家|套|台|次)");
    private static final char[] CN_DIGITS = {'零', '一', '二', '三', '四', '五', '六', '七', '八', '九'};
    private static final String[] CN_UNITS = {"", "十", "百", "千", "万"};

    /** 句末标点。 */
    private static final Pattern SENTENCE_END = Pattern.compile("[。！？!?；;]");

    /** 纯标点或空白片段。 */
    private static final Pattern PUNCTUATION_ONLY = Pattern.compile("^[\\p{Punct}\\s，。！？、；：,.!?;:…—]+$");

    /** 首句优先切分点：超过 16 字时可在 6～22 字逗号处切分；34 字以内无逗号整句保持不断词。 */
    private static final int FIRST_CHUNK_MIN = 6;
    private static final int FIRST_CHUNK_WHOLE_THRESHOLD = 16;
    private static final int FIRST_CHUNK_PAUSE_MAX = 22;
    private static final int WHOLE_SENTENCE_KEEP_MAX = 34;
    /** 单次下发上限，超过则在逗号或安全词界处拆分。 */
    private static final int MAX_CHUNK_CHARS = 55;

    private TtsTextSanitizer() {
    }

    static int indexOfSentenceEnd(CharSequence text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '；' || ch == ';') {
                return i;
            }
        }
        return -1;
    }

    static int lastCommaBefore(CharSequence text, int limit) {
        return lastCommaBefore(text, limit, 8);
    }

    static int lastCommaBefore(CharSequence text, int limit, int minIndex) {
        int end = Math.min(limit, text.length() - 1);
        int floor = Math.max(1, minIndex);
        for (int i = end; i >= floor; i--) {
            char ch = text.charAt(i);
            if (ch == '，' || ch == ',' || ch == '、') {
                return i;
            }
        }
        return -1;
    }

    /** 清洗整段文本。 */
    public static String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String text = EMOJI.matcher(raw).replaceAll("");
        text = ACTION_PAREN.matcher(text).replaceAll("");
        text = MARKDOWN.matcher(text).replaceAll("");
        text = filterBracketTags(text);
        text = RANGE.matcher(text).replaceAll("$1到$2");
        text = text.replace("~", "到").replace("～", "到");
        text = text.replaceAll("\\s+", " ").trim();
        return text;
    }

    /** 剔除所有方括号标签，避免 TTS 逐字朗读。 */
    private static String filterBracketTags(String text) {
        return BRACKET_TAG.matcher(text).replaceAll("");
    }

    /**
     * 把清洗后的文本切分为可流式下发的片段。
     *
     * <p>首句优先在 8～15 字语义停顿处下发；单片段超过 55 字时在逗号处强制拆分，
     * 且保证行内情感标签不被截断。
     */
    public static List<String> splitForStreaming(String sanitized) {
        List<String> chunks = new ArrayList<>();
        if (sanitized == null || sanitized.trim().isEmpty()) {
            return chunks;
        }
        List<String> sentences = splitSentences(sanitized);
        boolean first = true;
        for (String sentence : sentences) {
            String trimmed = sentence.trim();
            if (trimmed.isEmpty() || PUNCTUATION_ONLY.matcher(trimmed).matches()) {
                continue;
            }
            if (first) {
                String head = takeHeadChunk(trimmed);
                if (!head.isEmpty() && head.length() < trimmed.length()) {
                    chunks.add(head);
                    trimmed = trimmed.substring(head.length()).trim();
                }
                first = false;
            }
            chunks.addAll(splitLongSentence(trimmed));
        }
        return chunks;
    }

    private static List<String> splitSentences(String text) {
        List<String> result = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (SENTENCE_END.matcher(String.valueOf(ch)).matches()) {
                result.add(text.substring(start, i + 1));
                start = i + 1;
            }
        }
        if (start < text.length()) {
            result.add(text.substring(start));
        }
        return result;
    }

    /**
     * 取首句的 8～22 字自然停顿片段（仅在真实标点停顿或超长句安全边界处切分）。
     *
     * <p>34 字以内若无逗号停顿，则整句完整送入 TTS，避免按固定字数硬截断词语引发发音断层。
     */
    private static String takeHeadChunk(String sentence) {
        if (sentence.length() <= FIRST_CHUNK_WHOLE_THRESHOLD) {
            return sentence;
        }
        int best = -1;
        int pauseLimit = Math.min(FIRST_CHUNK_PAUSE_MAX, sentence.length() - 1);
        for (int i = FIRST_CHUNK_MIN; i <= pauseLimit; i++) {
            char ch = sentence.charAt(i);
            if (ch == '，' || ch == ',' || ch == '、' || ch == '：' || ch == ':') {
                best = i + 1;
                break;
            }
        }
        if (best < 0) {
            if (sentence.length() <= WHOLE_SENTENCE_KEEP_MAX) {
                return sentence;
            }
            best = findSafeBreak(sentence, FIRST_CHUNK_MIN, Math.min(FIRST_CHUNK_PAUSE_MAX, sentence.length() - 1));
        }
        best = adjustForBracketTag(sentence, best);
        return sentence.substring(0, best);
    }

    private static List<String> splitLongSentence(String sentence) {
        List<String> result = new ArrayList<>();
        String remaining = sentence;
        while (remaining.length() > MAX_CHUNK_CHARS) {
            int cut = -1;
            for (int i = MAX_CHUNK_CHARS; i >= FIRST_CHUNK_MIN; i--) {
                char ch = remaining.charAt(i);
                if (ch == '，' || ch == ',' || ch == '、' || ch == '：' || ch == ':') {
                    cut = i + 1;
                    break;
                }
            }
            if (cut < 0) {
                cut = findSafeBreak(remaining, FIRST_CHUNK_MIN, MAX_CHUNK_CHARS);
            }
            cut = adjustForBracketTag(remaining, cut);
            String chunk = remaining.substring(0, cut).trim();
            if (isSpeakable(chunk)) {
                result.add(chunk);
            }
            remaining = remaining.substring(cut).trim();
        }
        if (!remaining.isEmpty() && !PUNCTUATION_ONLY.matcher(remaining).matches()) {
            result.add(remaining);
        }
        return result;
    }

    /** 找不到标点时优先在空白或虚词/助词之后断开，尽量避免拆碎完整词组。 */
    private static int findSafeBreak(String text, int minIdx, int maxIdx) {
        int end = Math.min(maxIdx, text.length() - 1);
        for (int i = end; i >= minIdx; i--) {
            char ch = text.charAt(i);
            if (Character.isWhitespace(ch)
                    || ch == '的' || ch == '了' || ch == '吗' || ch == '呢'
                    || ch == '吧' || ch == '啊' || ch == '呀' || ch == '着' || ch == '过') {
                return Math.min(text.length(), i + 1);
            }
        }
        return end;
    }

    /** 若切点落在方括号标签内部，则把切点移到标签结束之后。 */
    private static int adjustForBracketTag(String text, int cut) {
        int open = text.lastIndexOf('[', Math.max(0, cut - 1));
        if (open < 0 || open >= cut) {
            return cut;
        }
        int close = text.indexOf(']', open);
        if (close < 0 || close < cut) {
            return cut;
        }
        return Math.min(text.length(), close + 1);
    }

    /** 是否为空句或纯标点片段。 */
    public static boolean isSpeakable(String text) {
        return text != null && !text.trim().isEmpty() && !PUNCTUATION_ONLY.matcher(text.trim()).matches();
    }

    /**
     * 把清洗后的可读文本进一步转为适合电话 TTS 朗读的中文口语格式：
     * 日期、时刻、货币/百分比/折数与电话长数字串按中文口语读法展开，避免把手机号读成百亿级数值。
     */
    public static String normalizeForSpeech(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String result = replaceCurrency(text);
        result = replaceIsoDates(result);
        result = replaceClockTimes(result);
        result = replaceHotlines(result);
        result = replaceLandlines(result);
        result = replaceMobiles(result);
        result = replaceLongCodes(result);
        result = replacePercentages(result);
        result = replaceNumberUnits(result);
        return result;
    }

    private static String replaceCurrency(String input) {
        Matcher m = CURRENCY_SYMBOL.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String num = m.group(1);
            String replacement = (num != null && !num.isEmpty()) ? (num + "元") : "";
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceIsoDates(String input) {
        Matcher m = ISO_DATE.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String year = digitsToChinese(m.group(1), false);
            int month = safeParseInt(m.group(2), -1);
            int day = safeParseInt(m.group(3), -1);
            if (month >= 1 && month <= 12 && day >= 1 && day <= 31) {
                String spoken = year + "年" + intToChinese(month) + "月" + intToChinese(day) + "日";
                m.appendReplacement(sb, Matcher.quoteReplacement(spoken));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceClockTimes(String input) {
        Matcher m = CLOCK_TIME.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int hour = safeParseInt(m.group(1), -1);
            int minute = safeParseInt(m.group(2), -1);
            if (hour >= 0 && minute >= 0) {
                String minPart = minute == 0 ? "" : (minute < 10 ? "零" + intToChinese(minute) + "分" : intToChinese(minute) + "分");
                String spoken = intToChinese(hour) + "点" + minPart;
                m.appendReplacement(sb, Matcher.quoteReplacement(spoken));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceHotlines(String input) {
        Matcher m = HOTLINE_NUMBER.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String spoken = digitsToChinese(m.group(1), false) + " "
                    + digitsToChinese(m.group(2), false) + " "
                    + digitsToChinese(m.group(3), false);
            m.appendReplacement(sb, Matcher.quoteReplacement(spoken));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceLandlines(String input) {
        Matcher m = LANDLINE_NUMBER.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String spoken = digitsToChinese(m.group(1), false) + " "
                    + digitsToChinese(m.group(2), false);
            m.appendReplacement(sb, Matcher.quoteReplacement(spoken));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceMobiles(String input) {
        Matcher m = MOBILE_NUMBER.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String raw = m.group(1);
            if (raw != null && raw.length() == 11) {
                String spoken = digitsToChinese(raw.substring(0, 3), true) + " "
                        + digitsToChinese(raw.substring(3, 7), true) + " "
                        + digitsToChinese(raw.substring(7), true);
                m.appendReplacement(sb, Matcher.quoteReplacement(spoken));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceLongCodes(String input) {
        Matcher m = LONG_DIGIT_CODE.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(digitsToChinese(m.group(1), false)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replacePercentages(String input) {
        Matcher m = PERCENT_PATTERN.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String spoken = "百分之" + decimalToChinese(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(spoken));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String replaceNumberUnits(String input) {
        Matcher m = NUMBER_WITH_UNIT.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String unit = m.group(2) == null ? "" : m.group(2);
            String num = decimalToChinese(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(num + unit));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String decimalToChinese(String numStr) {
        if (numStr == null || numStr.isEmpty()) {
            return "";
        }
        int dot = numStr.indexOf('.');
        if (dot < 0) {
            int val = safeParseInt(numStr, -1);
            return val >= 0 ? intToChinese(val) : numStr;
        }
        String intPart = numStr.substring(0, dot);
        String fracPart = numStr.substring(dot + 1);
        int intVal = safeParseInt(intPart, -1);
        String intCn = intVal >= 0 ? intToChinese(intVal) : intPart;
        return intCn + "点" + digitsToChinese(fracPart, false);
    }

    static String intToChinese(int value) {
        if (value == 0) {
            return "零";
        }
        if (value < 0 || value > 99999) {
            return digitsToChinese(String.valueOf(value), false);
        }
        String str = String.valueOf(value);
        int len = str.length();
        StringBuilder sb = new StringBuilder();
        boolean lastZero = false;
        for (int i = 0; i < len; i++) {
            int digit = str.charAt(i) - '0';
            int unitPos = len - 1 - i;
            if (digit == 0) {
                if (sb.length() > 0) {
                    lastZero = true;
                }
                continue;
            }
            if (lastZero) {
                sb.append('零');
                lastZero = false;
            }
            if (digit == 1 && unitPos == 1 && len == 2) {
                sb.append(CN_UNITS[unitPos]);
            } else {
                sb.append(CN_DIGITS[digit]).append(CN_UNITS[unitPos]);
            }
        }
        return sb.toString();
    }

    private static String digitsToChinese(String digits, boolean yaoForOne) {
        if (digits == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(digits.length());
        for (int i = 0; i < digits.length(); i++) {
            char ch = digits.charAt(i);
            if (ch == '1' && yaoForOne) {
                sb.append('幺');
            } else if (ch >= '0' && ch <= '9') {
                sb.append(CN_DIGITS[ch - '0']);
            }
        }
        return sb.toString();
    }

    private static int safeParseInt(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
