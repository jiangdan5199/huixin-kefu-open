package com.huixin.outbound.service.ai;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 主对话模型每轮输出的结构化前置推理头（Think-First `@plan{...}`）。
 *
 * <p>模型在吐出第一个送往 TTS 的汉字之前，先用极简键-值头盘清：当前应对动作（{@code act}）、
 * 对方状态限制（{@code tone}）、缺失前提（{@code gap}）、本轮新承诺（{@code commit}）、
 * 是否允许推进阶段（{@code adv}）与是否收尾挂断（{@code end}），并与跨轮账本同步防止失忆重说。
 */
public final class TurnPlan {

    private static final Pattern HEADER_BLOCK_PATTERN = Pattern.compile(
            "^\\s*(?:@plan\\s*\\{([^}]*)\\}|\\{([^}]*)\\})\\s*(?:>>>|say[:：])?\\s*",
            Pattern.DOTALL);

    private static final Pattern KEY_SPLIT_PATTERN = Pattern.compile(
            "\\s*(?:[,，|;；]\\s*|\\s+)(?=(?:act|action|tone|gap|commit|adv|end|intent|cb_time|cbTime|sentiment|sent|concern|conc|chk|check)\\s*[=:])");

    public final String act;
    public final String tone;
    public final String gap;
    public final String commit;
    public final boolean adv;
    public final boolean end;
    public final String intent;
    public final String cbTime;
    public final String sentiment;
    public final String concern;
    public final String chk;
    public final boolean parsed;

    public TurnPlan(String act, String gap, boolean adv, boolean end, String intent,
                    String cbTime, String sentiment, String concern, String chk, boolean parsed) {
        this(act, "", gap, "", adv, end, intent, cbTime, sentiment, concern, chk, parsed);
    }

    public TurnPlan(String act, String tone, String gap, String commit, boolean adv, boolean end,
                    String intent, String cbTime, String sentiment, String concern, String chk, boolean parsed) {
        this.act = safeUpper(act);
        this.tone = cleanVal(tone);
        this.gap = cleanVal(gap);
        this.commit = cleanVal(commit);
        this.adv = adv;
        this.end = end;
        this.intent = cleanVal(intent);
        this.cbTime = cleanVal(cbTime);
        this.sentiment = cleanVal(sentiment).toLowerCase(Locale.ROOT);
        this.concern = cleanVal(concern);
        this.chk = cleanVal(chk);
        this.parsed = parsed;
    }

    public static TurnPlan empty() {
        return new TurnPlan("", "", "", "", false, false, "", "", "", "", "", false);
    }

    /** 解析 `@plan{act=VERIFY,tone=质疑直答,gap=缺购买记录,commit=先核对购买记录再回电,adv=false,end=false,chk=...}`。 */
    public static TurnPlan parseHeader(String rawHeader) {
        if (rawHeader == null || rawHeader.trim().isEmpty()) {
            return empty();
        }
        String body = rawHeader.trim();
        int braceStart = body.indexOf('{');
        int braceEnd = body.lastIndexOf('}');
        if (braceStart >= 0 && braceEnd > braceStart) {
            body = body.substring(braceStart + 1, braceEnd).trim();
        } else if (body.startsWith("@plan")) {
            body = body.substring("@plan".length()).trim();
        }
        if (body.isEmpty()) {
            return empty();
        }

        String act = "";
        String tone = "";
        String gap = "";
        String commit = "";
        boolean adv = false;
        boolean end = false;
        String intent = "";
        String cbTime = "";
        String sentiment = "";
        String concern = "";
        String chk = "";

        String[] entries = KEY_SPLIT_PATTERN.split(body);
        for (String entry : entries) {
            int sep = findAssignIndex(entry);
            if (sep <= 0) {
                continue;
            }
            String key = stripQuotes(entry.substring(0, sep)).toLowerCase(Locale.ROOT);
            String val = stripQuotes(entry.substring(sep + 1));
            switch (key) {
                case "act":
                case "action":
                    act = val;
                    break;
                case "tone":
                    tone = val;
                    break;
                case "gap":
                    gap = val;
                    break;
                case "commit":
                    commit = val;
                    break;
                case "adv":
                    adv = parseBool(val);
                    break;
                case "end":
                    end = parseBool(val);
                    break;
                case "intent":
                    intent = val;
                    break;
                case "cb_time":
                case "cbtime":
                    cbTime = val;
                    break;
                case "sentiment":
                case "sent":
                    sentiment = val;
                    break;
                case "concern":
                case "conc":
                    concern = val;
                    break;
                case "chk":
                case "check":
                    chk = val;
                    break;
                default:
                    break;
            }
        }
        return new TurnPlan(act, tone, gap, commit, adv, end, intent, cbTime, sentiment, concern, chk, true);
    }

    /** 兜底剥离文本开头的 `@plan{...}>>>`，防止推理元数据污染对话历史或 TTS。 */
    public static String stripHeader(String fullText) {
        if (fullText == null || fullText.isEmpty()) {
            return "";
        }
        Matcher matcher = HEADER_BLOCK_PATTERN.matcher(fullText);
        if (matcher.find()) {
            return fullText.substring(matcher.end()).trim();
        }
        String trimmed = fullText.trim();
        if (trimmed.startsWith("@plan")) {
            int nl = trimmed.indexOf('\n');
            if (nl >= 0) {
                String after = trimmed.substring(nl + 1).trim();
                if (after.startsWith(">>>")) {
                    after = after.substring(3).trim();
                }
                return after;
            }
            return "";
        }
        return trimmed;
    }

    /** 是否存在显式缺失前提（非“无/none/null”）。 */
    public boolean hasUnresolvedGap() {
        return !isNoValue(gap);
    }

    /** 是否作出了明确新承诺（非“无/none/null”）。 */
    public boolean hasCommitment() {
        return !isNoValue(commit);
    }

    /** 当前是否进入事实核实阻塞态（依赖缺失信息时接管后续销售阶段）。 */
    public boolean isVerificationBlocker() {
        return "VERIFY".equals(act) || hasUnresolvedGap();
    }

    /** 该动作类型是否阻断推进到下一业务阶段。 */
    public boolean blocksStageAdvance() {
        if (hasUnresolvedGap()) {
            return true;
        }
        return "VERIFY".equals(act)
                || "WAIT".equals(act)
                || "SMALL_TALK".equals(act)
                || "FILLER".equals(act)
                || "CALLBACK".equals(act)
                || "REJECT".equals(act)
                || "HANDOFF".equals(act)
                || "WRONG_NUM".equals(act)
                || "END".equals(act);
    }

    public boolean isFillerOrSmallTalk() {
        return "FILLER".equals(act) || "SMALL_TALK".equals(act) || "WAIT".equals(act);
    }

    public boolean isHangupAct() {
        return end || "CALLBACK".equals(act) || "REJECT".equals(act)
                || "WRONG_NUM".equals(act) || "END".equals(act);
    }

    public String toLogString() {
        return "parsed=" + parsed
                + " act=" + act
                + (tone.isEmpty() ? "" : " tone=" + tone)
                + " gap=" + (gap.isEmpty() ? "无" : gap)
                + (commit.isEmpty() ? "" : " commit=" + commit)
                + " adv=" + adv
                + " end=" + end
                + (intent.isEmpty() ? "" : " intent=" + intent)
                + (cbTime.isEmpty() ? "" : " cbTime=" + cbTime)
                + (chk.isEmpty() ? "" : " chk=" + chk);
    }

    /** 生成用于手机通话详情气泡展示的极简推理依据摘要。 */
    public String formatUiBadge() {
        if (!parsed) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("动作 ").append(act.isEmpty() ? "ANSWER" : act);
        if (!tone.isEmpty() && !"正常".equals(tone)) {
            sb.append(" · ").append(tone);
        }
        if (hasUnresolvedGap()) {
            sb.append(" · 阻塞：").append("1".equals(gap) ? "缺前提" : gap);
        }
        if (hasCommitment()) {
            sb.append(" · 承诺：").append(commit);
        }
        if (!chk.isEmpty()) {
            sb.append(" · 自检：").append(chk);
        }
        return sb.toString();
    }

    private static boolean isNoValue(String value) {
        if (value == null || value.isEmpty()) {
            return true;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return "无".equals(value) || "0".equals(lower) || "none".equals(lower) || "null".equals(lower)
                || "false".equals(lower) || "否".equals(value) || "无缺失".equals(value);
    }

    private static int findAssignIndex(String entry) {
        int eq = entry.indexOf('=');
        int col = entry.indexOf(':');
        int fcol = entry.indexOf('：');
        int best = -1;
        for (int idx : new int[]{eq, col, fcol}) {
            if (idx > 0 && (best < 0 || idx < best)) {
                best = idx;
            }
        }
        return best;
    }

    private static String stripQuotes(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        while (t.length() >= 2 && ((t.startsWith("\"") && t.endsWith("\""))
                || (t.startsWith("'") && t.endsWith("'"))
                || (t.startsWith("“") && t.endsWith("”")))) {
            t = t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    private static boolean parseBool(String v) {
        if (v == null) {
            return false;
        }
        String low = v.trim().toLowerCase(Locale.ROOT);
        return "true".equals(low) || "1".equals(low) || "yes".equals(low) || "是".equals(low);
    }

    private static String cleanVal(String s) {
        if (s == null) {
            return "";
        }
        String t = stripQuotes(s);
        return "null".equalsIgnoreCase(t) ? "" : t;
    }

    private static String safeUpper(String s) {
        return s == null ? "" : stripQuotes(s).toUpperCase(Locale.ROOT);
    }
}
