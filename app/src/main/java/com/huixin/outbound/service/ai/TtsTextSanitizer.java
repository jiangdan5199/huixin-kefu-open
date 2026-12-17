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

    /** 句末标点。 */
    private static final Pattern SENTENCE_END = Pattern.compile("[。！？!?；;]");

    /** 纯标点或空白片段。 */
    private static final Pattern PUNCTUATION_ONLY = Pattern.compile("^[\\p{Punct}\\s，。！？、；：,.!?;:…—]+$");

    /** 首句优先切分点：8～15 字处的逗号。 */
    private static final int FIRST_CHUNK_MIN = 8;
    private static final int FIRST_CHUNK_MAX = 15;
    /** 单次下发上限，超过则在逗号处强制拆分。 */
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
        int end = Math.min(limit, text.length() - 1);
        for (int i = end; i >= 8; i--) {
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

    /** 取首句的 8～15 字片段（在逗号处优先），不截断方括号标签。 */
    private static String takeHeadChunk(String sentence) {
        if (sentence.length() <= FIRST_CHUNK_MAX) {
            return sentence;
        }
        int best = -1;
        for (int i = FIRST_CHUNK_MIN; i <= Math.min(FIRST_CHUNK_MAX, sentence.length() - 1); i++) {
            char ch = sentence.charAt(i);
            if (ch == '，' || ch == ',' || ch == '、') {
                best = i + 1;
                break;
            }
        }
        if (best < 0) {
            best = FIRST_CHUNK_MAX;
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
                if (ch == '，' || ch == ',' || ch == '、') {
                    cut = i + 1;
                    break;
                }
            }
            if (cut < 0) {
                cut = MAX_CHUNK_CHARS;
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
}
