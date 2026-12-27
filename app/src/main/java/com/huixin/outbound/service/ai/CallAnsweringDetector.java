package com.huixin.outbound.service.ai;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 识别「物理接通但非真人正常接听」的呼叫应答场景：
 * 1) 运营商空号/停机提示（记未接 + 自动标记无效号码 DNC + 任务跳过）；
 * 2) 运营商正忙/无法接通/关机/拒接（记未接 + 触发重呼）；
 * 3) 语音信箱/自动留言提示（记未接 + 触发重呼）；
 * 4) 手机电话助手代接（小布/小艺/小爱/来电秘书等：先用一句话陈述来意等机主接管，未接管则记未接可重呼）。
 */
public final class CallAnsweringDetector {

    /** 应答类型。 */
    public enum Kind {
        HUMAN,
        CARRIER_INVALID_NUMBER,
        CARRIER_BUSY_OR_UNREACHABLE,
        VOICEMAIL,
        CARRIER_RBT_WAIT,
        PHONE_ASSISTANT_PICKUP,
        PHONE_ASSISTANT_END
    }

    /** 识别结果。 */
    public static final class Detection {
        public final Kind kind;
        public final String reason;

        public Detection(Kind kind, String reason) {
            this.kind = kind;
            this.reason = reason == null ? "" : reason;
        }

        public boolean isNonHumanTermination() {
            return kind == Kind.CARRIER_INVALID_NUMBER
                    || kind == Kind.CARRIER_BUSY_OR_UNREACHABLE
                    || kind == Kind.VOICEMAIL
                    || kind == Kind.PHONE_ASSISTANT_END;
        }

        public boolean isCarrierOrVoicemail() {
            return kind == Kind.CARRIER_INVALID_NUMBER
                    || kind == Kind.CARRIER_BUSY_OR_UNREACHABLE
                    || kind == Kind.VOICEMAIL;
        }
    }

    public static final Detection NONE = new Detection(Kind.HUMAN, "");

    /** 最大检测窗口：仅在尚未形成多轮真人对话且接通初期启用，避免中后段误触发。 */
    private static final long MAX_CARRIER_DETECT_MS = 28_000L;

    private static final Pattern INVALID_NUMBER_PATTERN = Pattern.compile(
            "(?:您拨打的.{0,8}(?:空号|不存在|停机|欠费|暂停服务|已销号|尚未启用|未启用|无法提供服务)"
                    + "|对不起.{0,12}(?:是空号|为空号|已停机|已欠费|暂停服务|号码不存在)"
                    + "|(?:该|此|您所拨的?)号码.{0,6}(?:空号|不存在|已停机|已注销|暂停服务)"
                    + "|sorry[, ]+the number you dialed (?:is not in service|does not exist))");

    private static final Pattern BUSY_OR_UNREACHABLE_PATTERN = Pattern.compile(
            "(?:您拨打的(?:电话|用户|号码).{0,10}(?:正在通话中|正忙|忙线|暂时无法接通|无法接通|已关机|不在服务区|无人接听|已拒接|暂不方便接听|呼入限制|设置.{0,4}免打扰)"
                    + "|对不起.{0,12}(?:正在通话中|暂时无法接通|无法接通|已关机|不在服务区|用户正忙|已拒接)"
                    + "|(?:正在通话中|暂时无法接通|对方手机已关机|不在服务区|暂时无人接听).{0,8}(?:请稍后再拨|please try again|redial)"
                    + "|(?:用户|对方)已(?:设置)?(?:来电)?拒接"
                    + "|the (?:subscriber|user|number) you (?:dialed|called) is (?:busy|unavailable|powered off|not reachable))");

    private static final Pattern VOICEMAIL_PATTERN = Pattern.compile(
            "(?:语音信箱|留言信箱|语音留言信箱"
                    + "|请在.{0,4}(?:滴|嘀|哔|提示音|嘟).{0,6}后.{0,4}(?:留言|开始录音|说出您的留言)"
                    + "|(?:转入|进入|为您接通).{0,6}(?:语音留言|自动留言|留言服务)"
                    + "|我现在不方便接听.{0,10}(?:留言|请留言)"
                    + "|如需留言请"
                    + "|leave a message after the (?:tone|beep)|recorded at the tone)");

    private static final Pattern ASSISTANT_PICKUP_PATTERN = Pattern.compile(
            "(?:通话助手|电话助手|来电助手|语音助手|智能助手|防骚扰助手|ai助手"
                    + "|(?:我是|这里是).{0,10}(?:小布|小艺|小爱|助理|助手|秘书)"
                    + "|(?:小布|小艺|小爱).{0,12}(?:代接|转告|记录|接听|为您服务)"
                    + "|(?:主人|机主).{0,10}(?:不方便接听|正在开会|不在身边|忙).{0,16}(?:代接|转告|记录|留言)"
                    + "|请(?:说明|告诉我)(?:您的)?(?:姓名|身份|来意).{0,12}(?:帮您|为您)?(?:转告|通知|记录)"
                    + "|我可以帮您(?:转告|记录|传达|留言))");

    private static final Pattern PRE_MODE_ASSISTANT_REJECT_PATTERN = Pattern.compile(
            "(?:(?:机主|主人|用户).{0,6}(?:已拒接|拒接了|不方便接听|让您先挂|说不需要)"
                    + "|(?:通话助手|电话助手|来电助手|小布|小艺|小爱).{0,12}(?:已拒接|拒接|挂断|挂机|已为您留言结束))");

    private static final Pattern ENTERPRISE_RBT_WAIT_PATTERN = Pattern.compile(
            "(?:欢迎致电|感谢致电|正在为您(?:接通|转接)|电话正在接通中|请不要挂机|来电彩铃|视频彩铃"
                    + "|(?:为您转接|接通中|分机|按.?键|彩铃).{0,10}(?:请稍候|稍等片刻))");

    private static final Pattern IN_ASSISTANT_END_PATTERN = Pattern.compile(
            "(?:已(?:为您|帮您)?(?:记录|转告|传达|发送给机主|留言)"
                    + "|(?:转告|通知)(?:机主|主人).{0,8}(?:再联系|回复|回电)"
                    + "|(?:机主|主人).{0,10}(?:已拒接|正忙|在开会|不方便|不需要|没时间|挂断|挂机)"
                    + "|感谢来电.{0,6}(?:再见|拜拜)|请先挂吧|那就先这样再见)");

    private CallAnsweringDetector() {
    }

    /**
     * 在尚未确立真人连续对话时，检测运营商提示音 / 语音信箱 / 电话助手开场。
     *
     * @param rawText        ASR 识别文本
     * @param realHumanTurns 已完成的真人对话轮次数
     * @param elapsedMs      自接通起经过的毫秒数
     * @param isFinal        true 表示句末结果（允许识别电话助手），false 表示流式片段（仅提前秒杀运营商/信箱）
     */
    public static Detection detectInitial(String rawText, int realHumanTurns, long elapsedMs, boolean isFinal) {
        if (rawText == null || realHumanTurns > 0 || elapsedMs > MAX_CARRIER_DETECT_MS) {
            return NONE;
        }
        String norm = normalize(rawText);
        if (norm.length() < 4) {
            return NONE;
        }
        if (INVALID_NUMBER_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.CARRIER_INVALID_NUMBER, classifyInvalidReason(norm));
        }
        if (BUSY_OR_UNREACHABLE_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.CARRIER_BUSY_OR_UNREACHABLE, classifyBusyReason(norm));
        }
        if (VOICEMAIL_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.VOICEMAIL, "转入语音信箱/自动留言");
        }
        if (PRE_MODE_ASSISTANT_REJECT_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.PHONE_ASSISTANT_END, "电话助手已拒接/结束");
        }
        if (ENTERPRISE_RBT_WAIT_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.CARRIER_RBT_WAIT, "企业彩铃或等待接通提示");
        }
        if (isFinal && ASSISTANT_PICKUP_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.PHONE_ASSISTANT_PICKUP, "电话助手代接，未转本人");
        }
        return NONE;
    }

    /** 仅用于流式 partial 快速判断是否为通话助手或企业彩铃（用于在响铃后半段/接通初期抑制真人开场白）。 */
    public static boolean looksLikeAssistantPartial(String rawText, int realHumanTurns, long elapsedMs) {
        if (rawText == null || realHumanTurns > 0 || elapsedMs > MAX_CARRIER_DETECT_MS) {
            return false;
        }
        String norm = normalize(rawText);
        return norm.length() >= 4
                && (ASSISTANT_PICKUP_PATTERN.matcher(norm).find()
                || ENTERPRISE_RBT_WAIT_PATTERN.matcher(norm).find());
    }

    /**
     * 已处于电话助手代接态时，识别对端后续语音属于「助手继续结束」「运营商退回」还是「机主本人中途接听」。
     */
    public static Detection detectFollowUpInAssistantMode(String rawText) {
        if (rawText == null) {
            return NONE;
        }
        String norm = normalize(rawText);
        if (norm.isEmpty()) {
            return NONE;
        }
        if (INVALID_NUMBER_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.CARRIER_INVALID_NUMBER, classifyInvalidReason(norm));
        }
        if (BUSY_OR_UNREACHABLE_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.CARRIER_BUSY_OR_UNREACHABLE, classifyBusyReason(norm));
        }
        if (VOICEMAIL_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.VOICEMAIL, "电话助手未接，转入语音留言");
        }
        if (IN_ASSISTANT_END_PATTERN.matcher(norm).find()
                || PRE_MODE_ASSISTANT_REJECT_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.PHONE_ASSISTANT_END, "电话助手代接：已记录或拒接，未转本人");
        }
        if (ASSISTANT_PICKUP_PATTERN.matcher(norm).find()) {
            return new Detection(Kind.PHONE_ASSISTANT_END, "电话助手重复追问，未转本人");
        }
        return NONE;
    }

    private static String classifyInvalidReason(String norm) {
        if (norm.contains("停机") || norm.contains("欠费") || norm.contains("暂停服务")) {
            return "运营商提示：号码停机或暂停服务";
        }
        return "运营商提示：空号或号码不存在";
    }

    private static String classifyBusyReason(String norm) {
        if (norm.contains("关机") || norm.contains("powered off")) {
            return "运营商提示：对方已关机";
        }
        if (norm.contains("不在服务区") || norm.contains("not reachable")) {
            return "运营商提示：不在服务区";
        }
        if (norm.contains("拒接")) {
            return "对方已拒接或开启来电拒接";
        }
        if (norm.contains("通话中") || norm.contains("正忙") || norm.contains("忙线") || norm.contains("busy")) {
            return "运营商提示：对方正在通话中";
        }
        return "运营商提示：暂时无法接通/无人接听";
    }

    private static String normalize(String raw) {
        return raw.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s，。！？、,.!?~～…·:：;；\"'“”‘’()（）\\[\\]【】]", "");
    }
}
