package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 动态客户档案与谈单状态跟踪器（对应 Accio 架构中的 USER 动态记忆层）。
 *
 * <p>核心职责：
 * <ol>
 *   <li>严禁根据单姓（如“我姓李”）猜测性别或乱喊“先生/女士”，未确认性别时强制提示模型用“您”或核实称呼；</li>
 *   <li>跟踪开场白是否已播报，防止接通后客户说“喂，你好”导致 AI 重复自我介绍；</li>
 *   <li>跟踪是否已亮出核心优惠/权益，并在客户首次温和婉拒（如“暂时不需要”）时保留一次顾问式价值挽留；</li>
 *   <li>为短句回复与挽留轮次补全本地 RAG 检索词，避免知识库因单句过短而漏召回。</li>
 * </ol>
 */
public final class CustomerCallProfile {

    enum Gender {
        UNKNOWN,
        MALE,
        FEMALE
    }

    private static final Pattern SURNAME_PATTERN =
            Pattern.compile("(?:免贵|本人|我)?姓([\\u4e00-\\u9fa5])");
    private static final String SURNAME_STOPWORDS = "什啥哪怎谁贵您你我他她它这那";

    private static final Pattern EXPLICIT_MALE_PATTERN =
            Pattern.compile("(?:(?:叫我|喊我|称呼我|我叫|本人(?:是)?|这边是|(?<![他她])我是)(?![他她])(?:[\\u4e00-\\u9fa5]{0,2})(?:先生|男士|老哥|大哥|哥|小伙)|"
                    + "(?:^|[，,。、\\s])(?![找问帮替给叫他她我你您老小])[\\u4e00-\\u9fa5]{1,2}(?:先生|男士)|我(?:就是|算)?男(?:的|生))");
    private static final Pattern EXPLICIT_FEMALE_PATTERN =
            Pattern.compile("(?:(?:叫我|喊我|称呼我|我叫|本人(?:是)?|这边是|(?<![他她])我是)(?![他她])(?:[\\u4e00-\\u9fa5]{0,2})(?:女士|小姐|大姐)|"
                    + "(?:^|[，,。、\\s])(?![找问帮替给叫他她我你您老小])[\\u4e00-\\u9fa5]{1,2}(?:女士|小姐)|我(?:就是|算)?女(?:的|生)|叫我[\\u4e00-\\u9fa5]?姐)");
    private static final Pattern NAMED_MALE_PATTERN =
            Pattern.compile("(?:先生|男士|哥|大哥)$");
    private static final Pattern NAMED_FEMALE_PATTERN =
            Pattern.compile("(?:女士|小姐|姐|大姐|太太)$");
    private static final Pattern NEUTRAL_TITLE_PATTERN =
            Pattern.compile("(?:叫我|我是|我叫|喊我|称呼我?)([\\u4e00-\\u9fa5]{1,2}(?:总|老板|老师))");

    private static final Pattern POST_OPENING_GREETING_PATTERN =
            Pattern.compile("^(?:喂+|你好+|您好+|嗨|哈喽|请讲|请说|你说|在听|听着呢|听得见|喂你好|喂您好|好嘞)+$");
    private static final Pattern POST_OPENING_ACK_PATTERN =
            Pattern.compile("^(?:嗯+|嗯嗯+|哦+|啊+|哎+|唉+|是+)+$");
    private static final Pattern WHO_ARE_YOU_PATTERN =
            Pattern.compile("(?:哪位|找谁|谁呀|谁啊|干嘛的|干啥的|什么事|啥事)");

    private static final Pattern BENEFIT_PITCH_PATTERN =
            Pattern.compile("(?:八折|8折|打折|折扣|优惠|赠送|免费|巡检|上门|补贴|返利|测算|回本|质保|扶持|福利)");
    private static final Pattern HARD_REFUSAL_PATTERN =
            Pattern.compile("(?:别打|不要再打|别再打|不再打|不要打|拉黑|举报|投诉|骚扰|挂了|挂掉|先挂|挂了吧|拜拜|再见|滚|烦死|有病|别推销|不要推|别再联系|已经买|已经续|换别家|用别家|不用你们|打错了)");
    private static final Pattern PROXY_ANSWERER_PATTERN =
            Pattern.compile("(?:不是本人|不是[他她]本人|本人不在|不在身边|去开会|在开会了?|出差了?|在外[面边]|走开了?|"
                    + "我是[他她](?:同事|朋友|家人|爱人|老婆|老公|助理|秘书)|[他她](?:同事|爱人|老婆|老公|助理|秘书)|"
                    + "帮[他她]接|替[他她]接|找[他她](?:什么事|啥事)|(?:我|我们)是前台|前台转接)");
    private static final Pattern SELF_TAKEOVER_PATTERN =
            Pattern.compile("(?:我(?:就)?是本人|我拿过来了|[他她]把电话给我了|现在本人听|你直接跟?我说)");
    private static final Pattern WRONG_NUMBER_STRONG_CUE =
            Pattern.compile("(?:打错|找错|换号|空号|不认识|没有这[个位]?人)");
    private static final Pattern MILD_DECLINE_PATTERN =
            Pattern.compile("(?:暂时不用|暂时不需|暂时不考虑|先不用|先不需|先不续|先不考虑|最近没打算|目前不用|目前不需|不用了谢谢|不需要谢谢|不用了|不需要)");

    private static final Pattern CONVENIENT_PATTERN =
            Pattern.compile("(?<![不没别])(?:方便|可以|你说|请讲|行|没事)");
    private static final Pattern NEGATIVE_TONE_PATTERN =
            Pattern.compile("(?:不方便|不太|不顺|不行|不好|太贵|麻烦|有问题|卡壳|报错)");
    private static final Pattern SATISFACTION_OK_PATTERN =
            Pattern.compile("(?:还好|还行|挺好|不错|满意|顺手|正常|没问题|没有问题|挺顺)");
    private static final Pattern NO_ISSUE_PATTERN =
            Pattern.compile("(?:没有|没啥|暂无|暂时没有|没什么问题)");

    private String initialCustomerName = "";
    private String surname = "";
    private String confirmedTitle = "";
    private Gender gender = Gender.UNKNOWN;
    private boolean introSpoken;
    private int postOpeningGreetingTurns;
    private int substantiveUserTurns;
    private boolean benefitPitched;
    private int softRejectionCount;
    private boolean proxyMode;
    /** 0=平和, 1=犹豫/顾虑, 2=急躁/不耐烦 */
    private int moodLevel;
    private final List<String> notedFacts = new ArrayList<>();

    CustomerCallProfile() {
        reset("");
    }

    synchronized void reset(String customerName) {
        this.initialCustomerName = customerName == null ? "" : customerName.trim();
        this.surname = "";
        this.confirmedTitle = "";
        this.gender = Gender.UNKNOWN;
        this.introSpoken = false;
        this.postOpeningGreetingTurns = 0;
        this.substantiveUserTurns = 0;
        this.benefitPitched = false;
        this.softRejectionCount = 0;
        this.proxyMode = false;
        this.moodLevel = 0;
        this.notedFacts.clear();
        seedInitialName(this.initialCustomerName);
    }

    private void seedInitialName(String name) {
        if (name.isEmpty()) {
            return;
        }
        if (NAMED_MALE_PATTERN.matcher(name).find()) {
            this.gender = Gender.MALE;
            this.confirmedTitle = name;
        } else if (NAMED_FEMALE_PATTERN.matcher(name).find()) {
            this.gender = Gender.FEMALE;
            this.confirmedTitle = name;
        } else if (name.matches("[\\u4e00-\\u9fa5]{1,2}(?:总|老板|老师|经理|主任)")) {
            this.confirmedTitle = name;
            this.surname = name.substring(0, 1);
        } else if (name.startsWith("姓") && name.length() == 2) {
            String s = name.substring(1);
            if (!SURNAME_STOPWORDS.contains(s)) {
                this.surname = s;
                if (this.gender == Gender.MALE) {
                    this.confirmedTitle = s + "先生";
                } else if (this.gender == Gender.FEMALE) {
                    this.confirmedTitle = s + "女士";
                }
            }
        }
    }

    synchronized void seedCustomVars(Map<String, String> vars, String targetSlots, Map<String, String> collectedSlots) {
        if (vars == null || vars.isEmpty()) {
            return;
        }
        String g = vars.get("性别");
        if (g == null || g.isEmpty()) {
            g = vars.get("客户性别");
        }
        if (g != null) {
            if (g.contains("男")) {
                this.gender = Gender.MALE;
            } else if (g.contains("女")) {
                this.gender = Gender.FEMALE;
            }
        }
        String callName = vars.get("客户称呼");
        if (callName == null || callName.isEmpty()) {
            callName = vars.get("称呼");
        }
        if (callName != null && !callName.trim().isEmpty()) {
            seedInitialName(callName.trim());
        }
        syncIdentityToSlots(targetSlots, collectedSlots);
    }

    static boolean looksLikeProxyAnswerer(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String clean = text.trim();
        if (SELF_TAKEOVER_PATTERN.matcher(clean).find() || WRONG_NUMBER_STRONG_CUE.matcher(clean).find()) {
            return false;
        }
        return PROXY_ANSWERER_PATTERN.matcher(clean).find();
    }

    static boolean looksLikeSelfTakeover(String text) {
        return text != null && SELF_TAKEOVER_PATTERN.matcher(text.trim()).find();
    }

    synchronized boolean isProxyMode() {
        return proxyMode;
    }

    synchronized void setProxyMode(boolean proxy) {
        this.proxyMode = proxy;
        if (proxy) {
            addFact("当前为他人代接（非客户本人）");
        }
    }

    synchronized void onOpeningSpoken() {
        this.introSpoken = true;
    }

    synchronized void onAiSentenceCompleted(String aiText) {
        if (aiText == null || aiText.trim().isEmpty()) {
            return;
        }
        String text = aiText.trim();
        if (text.contains("我是")) {
            this.introSpoken = true;
        }
        if (BENEFIT_PITCH_PATTERN.matcher(text).find()) {
            this.benefitPitched = true;
        }
    }

    synchronized void onCustomerSentence(String userText, String targetSlots, Map<String, String> collectedSlots) {
        if (userText == null || userText.trim().isEmpty()) {
            return;
        }
        String text = userText.trim();
        boolean postOpeningGreeting = isPostOpeningGreetingOnly(text);

        if (looksLikeSelfTakeover(text)) {
            this.proxyMode = false;
        } else if (looksLikeProxyAnswerer(text)) {
            setProxyMode(true);
        }
        if (!this.proxyMode) {
            extractIdentitySignals(text);
            syncIdentityToSlots(targetSlots, collectedSlots);
        }
        recordFactNotes(text);

        if (postOpeningGreeting) {
            postOpeningGreetingTurns++;
        } else {
            substantiveUserTurns++;
        }
    }

    private void extractIdentitySignals(String text) {
        Matcher surnameMatcher = SURNAME_PATTERN.matcher(text);
        while (surnameMatcher.find()) {
            String candidate = surnameMatcher.group(1);
            if (candidate != null && !SURNAME_STOPWORDS.contains(candidate)) {
                this.surname = candidate;
            }
        }
        boolean matchedMale = EXPLICIT_MALE_PATTERN.matcher(text).find();
        boolean matchedFemale = EXPLICIT_FEMALE_PATTERN.matcher(text).find();
        if (matchedMale && !matchedFemale) {
            this.gender = Gender.MALE;
        } else if (matchedFemale && !matchedMale) {
            this.gender = Gender.FEMALE;
        }
        if (!surname.isEmpty()) {
            if (gender == Gender.MALE) {
                confirmedTitle = surname + "先生";
            } else if (gender == Gender.FEMALE) {
                confirmedTitle = surname + "女士";
            } else {
                confirmedTitle = "";
            }
        }
        if (confirmedTitle.isEmpty()) {
            Matcher neutralMatcher = NEUTRAL_TITLE_PATTERN.matcher(text);
            if (neutralMatcher.find()) {
                confirmedTitle = neutralMatcher.group(1);
            }
        }
    }

    private void syncIdentityToSlots(String targetSlots, Map<String, String> collectedSlots) {
        if (collectedSlots == null || targetSlots == null || targetSlots.trim().isEmpty()) {
            return;
        }
        String bestCallName = !confirmedTitle.isEmpty()
                ? confirmedTitle
                : (!surname.isEmpty() ? ("姓" + surname) : "");
        if (bestCallName.isEmpty()) {
            return;
        }
        for (String raw : targetSlots.split("[,，、;；\\s]+")) {
            String slot = raw.trim();
            if (slot.contains("称呼") || slot.contains("姓名") || slot.contains("贵姓")) {
                String existing = collectedSlots.get(slot);
                boolean hasConfirmedGender = bestCallName.contains("先生") || bestCallName.contains("女士")
                        || bestCallName.endsWith("总") || bestCallName.endsWith("老板");
                if (existing == null || existing.trim().isEmpty()
                        || (hasConfirmedGender && !existing.equals(bestCallName))) {
                    collectedSlots.put(slot, bestCallName);
                }
            }
        }
    }

    private void recordFactNotes(String text) {
        if (NEGATIVE_TONE_PATTERN.matcher(text).find()) {
            return;
        }
        if (substantiveUserTurns == 0 && CONVENIENT_PATTERN.matcher(text).find()) {
            addFact("已同意目前方便接听");
        }
        if (SATISFACTION_OK_PATTERN.matcher(text).find()) {
            addFact("反馈目前用下来还行/顺手");
        }
        if (NO_ISSUE_PATTERN.matcher(text).find()) {
            addFact("暂无发现明显卡壳或不适问题");
        }
    }

    private void addFact(String note) {
        if (note != null && !note.isEmpty() && !notedFacts.contains(note) && notedFacts.size() < 6) {
            notedFacts.add(note);
        }
    }

    /** 是否仅为纯接通应声词（如“喂/你好/您好/请讲”），不含“哪位/什么事”等实质发问。 */
    public static boolean isPickupGreeting(String text) {
        if (text == null || WHO_ARE_YOU_PATTERN.matcher(text).find()) {
            return false;
        }
        String compact = text.trim().replaceAll("[\\s，。！？、,.!?~～…]+", "");
        return !compact.isEmpty() && POST_OPENING_GREETING_PATTERN.matcher(compact).matches();
    }

    /** 刚播报过开场白且客户仅说“喂/你好/在听/嗯/哦”等接通应答信号，尚未进入正题问答（只触发一次）。 */
    synchronized boolean isPostOpeningGreetingOnly(String userText) {
        if (!introSpoken || substantiveUserTurns > 0 || postOpeningGreetingTurns > 0 || userText == null) {
            return false;
        }
        return isPickupGreeting(userText) || isShortAckAfterOpening(userText);
    }

    private static boolean isShortAckAfterOpening(String text) {
        if (text == null || WHO_ARE_YOU_PATTERN.matcher(text).find()) {
            return false;
        }
        String compact = text.trim().replaceAll("[\\s，。！？、,.!?~～…]+", "");
        return !compact.isEmpty() && POST_OPENING_ACK_PATTERN.matcher(compact).matches();
    }

    /** 是否仅为“嗯/哦/啊”等纯顺话轻哼，无额外语义。 */
    public static boolean isPureMinimalFiller(String text) {
        return isShortAckAfterOpening(text);
    }

    synchronized String buildPostOpeningInstruction() {
        return "开场白（姓名与来意）刚刚已经播报过了！对方这句只是接通应声，绝对禁止再重念一遍“您好”或“我是……”，"
                + "也不要重复铺垫来意或堆砌口语词（自然接话词嗯/好/行最多用一次，禁用好嘞）；只用一句话自然切入正题。";
    }

    /** 判断客户发言是否具有礼貌婉拒意图（可在首轮先做一次权益挽留）。 */
    static boolean looksLikeMildDecline(String userText) {
        if (userText == null || userText.trim().isEmpty()) {
            return false;
        }
        String text = userText.trim();
        return !isHardRefusalOrGoodbye(text) && MILD_DECLINE_PATTERN.matcher(text).find();
    }

    static boolean isHardRefusalOrGoodbye(String userText) {
        if (userText == null || userText.trim().isEmpty()) {
            return false;
        }
        return HARD_REFUSAL_PATTERN.matcher(userText.trim()).find();
    }

    synchronized boolean shouldRetainSoftDecline(String userText, boolean isLastStage, boolean alreadyClosing) {
        if (moodLevel >= 2 || softRejectionCount >= 1 || alreadyClosing) {
            return false;
        }
        if (isHardRefusalOrGoodbye(userText)) {
            return false;
        }
        return !isLastStage || !benefitPitched;
    }

    synchronized boolean tryConsumeSoftDeclineRetention(String userText, boolean isLastStage, boolean alreadyClosing) {
        if (!shouldRetainSoftDecline(userText, isLastStage, alreadyClosing)) {
            return false;
        }
        softRejectionCount++;
        addFact("第一次礼貌说过暂不需要（可按知识库做一次轻量价值确认）");
        return true;
    }

    synchronized String buildSoftDeclineRetentionInstruction(AgentEntity agent) {
        String scenario = agent == null || agent.scenario == null ? "" : agent.scenario.trim();
        String scope = scenario.isEmpty() ? "当前业务" : scenario;
        return "对方刚才首次客气说暂时不需要，且语气尚平和。切勿连续推销或硬逼加微信！"
                + "请先半句大度接住理解；若下方【知识库参考】里确有与「" + scope + "」直接匹配的真实优惠或核对价值，"
                + "再用一句话轻带点出，并询问对方是否要顺手了解或备一份文字对照；"
                + "若【知识库参考】无实质依据或对方无兴致，严禁编造具体折扣数字，顺势礼貌收尾即可。";
    }

    /** 构造瘦身版客户档案（高信噪比：避免三重重复警告稀释大模型逻辑注意力，阻塞态隐藏推销催促）。 */
    synchronized String formatCompactLedgerLine(boolean suppressBenefitHint) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 客户档案\n");
        if (proxyMode) {
            sb.append("- 接听身份：当前为同事/家人/前台等他人代接（非客户本人！禁把代接人性别/姓氏安给客户，一律用“您”，只简短说明来意问何时方便或请转告）\n");
        }
        if (!confirmedTitle.isEmpty()) {
            sb.append("- 称呼：").append(confirmedTitle).append("（性别已确认）\n");
        } else if (!surname.isEmpty()) {
            sb.append("- 称呼：姓").append(surname).append("（性别未知：禁猜先生/女士或单字呼姓，一律用“您”）\n");
        } else {
            String ref = initialCustomerName.isEmpty() ? "未知" : initialCustomerName;
            sb.append("- 称呼：").append(ref).append("（性别未知：一律用“您”，禁猜先生/女士）\n");
        }
        sb.append("- 开场状态：").append(introSpoken ? "已报过姓名来意，禁重复自我介绍" : "待开场").append('\n');
        if (!suppressBenefitHint) {
            sb.append("- 权益状态：").append(benefitPitched
                    ? "已向客户亮明过政策优惠"
                    : "尚未介绍具体政策优惠（前提清晰且客户愿聊时再自然提及）").append('\n');
        }
        if (!notedFacts.isEmpty()) {
            sb.append("- 已确认反应：").append(String.join("；", notedFacts)).append('\n');
        }
        String moodHint = formatMoodHint();
        if (!moodHint.isEmpty()) {
            sb.append("- 情绪节奏：").append(moodHint).append('\n');
        }
        return sb.toString().trim();
    }

    /** 构造动态 USER 档案，明确性别禁忌与已沟通实情，防止错喊女士/先生及重复盘问。 */
    synchronized String formatUserProfileBlock() {
        StringBuilder sb = new StringBuilder();
        sb.append("# 客户实时档案（USER）\n");
        if (proxyMode) {
            sb.append("- 接听状态：当前为他人代接（非本人），切勿追着代接人推销，只需说明来意并询问何时方便联系本人或请帮忙转告。\n");
        }
        if (!confirmedTitle.isEmpty()) {
            sb.append("- 已确认称呼：").append(confirmedTitle).append("（性别已确认，无需再问贵姓或怎么称呼）\n");
        } else if (!surname.isEmpty()) {
            sb.append("- 已知姓氏：姓").append(surname)
                    .append("（⚠️ 性别尚未确认！绝对禁止猜喊“").append(surname).append("先生”或“").append(surname).append("女士”，")
                    .append("也严禁单字直呼“哦，").append(surname).append("，”或“").append(surname).append("，您好”！请直接用“您”说话；自然回应一句后直接说明来意，别急着连问下一项槽位）\n");
        } else if (!initialCustomerName.isEmpty()) {
            sb.append("- 系统留资姓名：").append(initialCustomerName)
                    .append("（未语音确认性别前严禁擅自加“先生/女士”，可用“您”或核实是不是本人；若对方主动自报姓氏，以对方口述为准）\n");
        } else {
            sb.append("- 客户称呼：未知（⚠️ 性别未知，绝对禁止猜叫先生或女士！平时直接用“您”沟通；先聊正题不要生硬盘问“那我先问一句，您贵姓呀”，实在需要备注时顺嘴问一句怎么称呼即可）\n");
        }
        sb.append("- 开场状态：").append(introSpoken
                ? "已播报过姓名和来意，禁止再次从头自我介绍"
                : "尚未完成开场介绍").append('\n');
        sb.append("- 价值与权益状态：").append(benefitPitched
                ? "已向客户亮明具体优惠/政策/方案利益点"
                : "尚未向客户亮出核心优惠/权益或测算价值，有机会应先亮出再试探转化").append('\n');
        if (!notedFacts.isEmpty()) {
            sb.append("- 前面已聊实情（不要重复再问）：").append(String.join("；", notedFacts)).append('\n');
        }
        String moodHint = formatMoodHint();
        if (!moodHint.isEmpty()) {
            sb.append("- 当下情绪节奏：").append(moodHint).append('\n');
        }
        return sb.toString();
    }

    /** 依据意图分类器情绪标签与口语信号动态维护客户紧张度（0~2）。 */
    synchronized void updateMoodSignal(String sentiment, String userText) {
        if ("negative".equalsIgnoreCase(sentiment)
                || (userText != null && (userText.contains("啰嗦") || userText.contains("快点说") || userText.contains("很忙")))) {
            moodLevel = 2;
        } else if ("positive".equalsIgnoreCase(sentiment)) {
            moodLevel = 0;
        } else if (userText != null && (userText.contains("贵") || userText.contains("考虑") || userText.contains("犹豫"))) {
            moodLevel = Math.max(moodLevel, 1);
        }
    }

    synchronized int getMoodLevel() {
        return moodLevel;
    }

    synchronized String formatMoodHint() {
        if (moodLevel >= 2) {
            return "客户语气偏急或显不耐烦，回应压缩到最短一句重点，不绕弯不寒暄。";
        }
        if (moodLevel == 1) {
            return "客户目前偏犹豫有顾虑，语气放慢实在共情，用具体对比数字帮他放心。";
        }
        return "";
    }

    /**
     * 为本地知识库补充当前阶段及后续推介主题词，解决客户只回“没有/还行/暂时不需要”时召回为空的问题。
     */
    static String buildRagQuery(String userText, AgentStageEntity currentStage,
                                AgentStageEntity nextStage, boolean retentionPitch) {
        StringBuilder q = new StringBuilder();
        if (userText != null && !userText.trim().isEmpty()) {
            q.append(userText.trim());
        }
        appendStageTopic(q, currentStage);
        appendStageTopic(q, nextStage);
        if (retentionPitch || stageNeedsPolicyKeywords(currentStage) || stageNeedsPolicyKeywords(nextStage)) {
            q.append(" 政策 优惠 折扣 权益 巡检 补贴 测算 方案");
        }
        return q.toString().trim();
    }

    private static void appendStageTopic(StringBuilder sb, AgentStageEntity stage) {
        if (stage == null) {
            return;
        }
        if (stage.stageName != null && !stage.stageName.trim().isEmpty()) {
            sb.append(' ').append(stage.stageName.trim());
        }
        if (stage.targetSlots != null && !stage.targetSlots.trim().isEmpty()) {
            sb.append(' ').append(stage.targetSlots.trim().replace(',', ' '));
        }
    }

    private static boolean stageNeedsPolicyKeywords(AgentStageEntity stage) {
        if (stage == null || stage.stageName == null) {
            return false;
        }
        String name = stage.stageName;
        return name.contains("续费") || name.contains("方案") || name.contains("政策")
                || name.contains("权益") || name.contains("收口") || name.contains("优惠");
    }

    static final class ProfileSnapshot {
        final String surname;
        final String confirmedTitle;
        final Gender gender;
        final boolean introSpoken;
        final int postOpeningGreetingTurns;
        final int substantiveUserTurns;
        final boolean benefitPitched;
        final int softRejectionCount;
        final boolean proxyMode;
        final int moodLevel;
        final List<String> notedFacts;

        ProfileSnapshot(String surname, String confirmedTitle, Gender gender, boolean introSpoken,
                        int postOpeningGreetingTurns, int substantiveUserTurns, boolean benefitPitched,
                        int softRejectionCount, boolean proxyMode, int moodLevel, List<String> notedFacts) {
            this.surname = surname;
            this.confirmedTitle = confirmedTitle;
            this.gender = gender;
            this.introSpoken = introSpoken;
            this.postOpeningGreetingTurns = postOpeningGreetingTurns;
            this.substantiveUserTurns = substantiveUserTurns;
            this.benefitPitched = benefitPitched;
            this.softRejectionCount = softRejectionCount;
            this.proxyMode = proxyMode;
            this.moodLevel = moodLevel;
            this.notedFacts = new ArrayList<>(notedFacts);
        }
    }

    synchronized ProfileSnapshot captureSnapshot() {
        return new ProfileSnapshot(surname, confirmedTitle, gender, introSpoken,
                postOpeningGreetingTurns, substantiveUserTurns, benefitPitched,
                softRejectionCount, proxyMode, moodLevel, notedFacts);
    }

    synchronized void restoreSnapshot(ProfileSnapshot snapshot) {
        if (snapshot == null) return;
        this.surname = snapshot.surname;
        this.confirmedTitle = snapshot.confirmedTitle;
        this.gender = snapshot.gender;
        this.introSpoken = snapshot.introSpoken;
        this.postOpeningGreetingTurns = snapshot.postOpeningGreetingTurns;
        this.substantiveUserTurns = snapshot.substantiveUserTurns;
        this.benefitPitched = snapshot.benefitPitched;
        this.softRejectionCount = snapshot.softRejectionCount;
        this.proxyMode = snapshot.proxyMode;
        this.moodLevel = snapshot.moodLevel;
        this.notedFacts.clear();
        this.notedFacts.addAll(snapshot.notedFacts);
    }

    synchronized Gender getGender() {
        return gender;
    }

    synchronized String getSurname() {
        return surname;
    }

    synchronized String getConfirmedTitle() {
        return confirmedTitle;
    }

    synchronized boolean isBenefitPitched() {
        return benefitPitched;
    }

    synchronized int getSoftRejectionCount() {
        return softRejectionCount;
    }
}
