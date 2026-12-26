package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;

import org.junit.Assert;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

public class CustomerCallProfileTest {

    @Test
    public void surnameOnlyNeverGuessesGender() {
        CustomerCallProfile profile = new CustomerCallProfile();
        Map<String, String> slots = new LinkedHashMap<>();

        profile.onCustomerSentence("嗯，我姓李。", "客户称呼,是否方便通话", slots);

        Assert.assertEquals("李", profile.getSurname());
        Assert.assertEquals(CustomerCallProfile.Gender.UNKNOWN, profile.getGender());
        Assert.assertEquals("", profile.getConfirmedTitle());
        Assert.assertEquals("姓李", slots.get("客户称呼"));

        String userBlock = profile.formatUserProfileBlock();
        Assert.assertTrue(userBlock.contains("姓李"));
        Assert.assertTrue(userBlock.contains("绝对禁止猜喊“李先生”或“李女士”"));
        Assert.assertTrue(userBlock.contains("李，您好"));
    }

    @Test
    public void explicitGenderAndNeutralTitleExtractedSafely() {
        CustomerCallProfile maleProfile = new CustomerCallProfile();
        Map<String, String> slots = new LinkedHashMap<>();
        maleProfile.onCustomerSentence("我姓李，叫我李哥就行", "客户称呼", slots);
        Assert.assertEquals(CustomerCallProfile.Gender.MALE, maleProfile.getGender());
        Assert.assertEquals("李先生", maleProfile.getConfirmedTitle());
        Assert.assertEquals("李先生", slots.get("客户称呼"));

        CustomerCallProfile femaleProfile = new CustomerCallProfile();
        femaleProfile.onCustomerSentence("免贵姓陈，陈女士", "客户称呼", new LinkedHashMap<>());
        Assert.assertEquals(CustomerCallProfile.Gender.FEMALE, femaleProfile.getGender());
        Assert.assertEquals("陈女士", femaleProfile.getConfirmedTitle());

        CustomerCallProfile neutralProfile = new CustomerCallProfile();
        neutralProfile.onCustomerSentence("我姓王，叫我王总", "客户称呼", new LinkedHashMap<>());
        Assert.assertEquals(CustomerCallProfile.Gender.UNKNOWN, neutralProfile.getGender());
        Assert.assertEquals("王总", neutralProfile.getConfirmedTitle());
    }

    @Test
    public void postOpeningGreetingPreventsOpeningRepeat() {
        CustomerCallProfile profile = new CustomerCallProfile();
        profile.onOpeningSpoken();

        Assert.assertTrue(profile.isPostOpeningGreetingOnly("喂，你好。"));
        Assert.assertTrue(profile.isPostOpeningGreetingOnly("你好"));
        Assert.assertFalse(profile.isPostOpeningGreetingOnly("请问您哪位？"));

        String instruction = profile.buildPostOpeningInstruction();
        Assert.assertTrue(instruction.contains("绝对禁止再重念"));

        // 一旦发生过实质业务回复，后续再说“你好”不再当作刚接通开场
        profile.onCustomerSentence("嗯，方便。", "是否方便通话", new LinkedHashMap<>());
        Assert.assertFalse(profile.isPostOpeningGreetingOnly("喂，你好。"));
    }

    @Test
    public void firstSoftDeclineRetainedOnceThenHardRejects() {
        CustomerCallProfile profile = new CustomerCallProfile();
        String mild = "嗯，暂时不需要，谢谢。";

        Assert.assertTrue(CustomerCallProfile.looksLikeMildDecline(mild));
        Assert.assertFalse(CustomerCallProfile.isHardRefusalOrGoodbye(mild));

        // 首次客气婉拒，尚在中间阶段且未亮出优惠时保留一次顾问式挽留
        Assert.assertTrue(profile.tryConsumeSoftDeclineRetention(mild, false, false));
        Assert.assertEquals(1, profile.getSoftRejectionCount());

        // 第二次依然拒绝则立刻放行挂断
        Assert.assertFalse(profile.tryConsumeSoftDeclineRetention("真不用了，谢谢。", false, false));

        // 明确厌烦/告别词即使首轮也直接挂断
        CustomerCallProfile hardProfile = new CustomerCallProfile();
        Assert.assertFalse(hardProfile.tryConsumeSoftDeclineRetention("别打了，没兴趣", false, false));
        Assert.assertFalse(hardProfile.tryConsumeSoftDeclineRetention("已经换别家了不用", false, false));
        Assert.assertFalse(hardProfile.tryConsumeSoftDeclineRetention("不需要了再见", false, false));

        // 核对权益播报状态与去硬编码后的挽留指令（严格依赖知识库而非写死八折/巡检）
        AgentEntity renewalAgent = new AgentEntity();
        renewalAgent.scenario = "老客续费 / 满意度回访";
        String retentionInstr = profile.buildSoftDeclineRetentionInstruction(renewalAgent);
        Assert.assertTrue(retentionInstr.contains("【知识库参考】"));
        Assert.assertFalse(retentionInstr.contains("八折"));
        Assert.assertFalse(retentionInstr.contains("上门巡检"));
        Assert.assertFalse(profile.isBenefitPitched());
        profile.onAiSentenceCompleted("明白，今天也不是催着定，老客这月直接八折还送一次免费上门巡检。");
        Assert.assertTrue(profile.isBenefitPitched());

        // 客户明显急躁时不耐烦再说暂时不需要 -> 严禁再触发软挽留
        CustomerCallProfile impatientProfile = new CustomerCallProfile();
        impatientProfile.updateMoodSignal("negative", "别啰嗦，暂时不需要");
        Assert.assertFalse(impatientProfile.tryConsumeSoftDeclineRetention("暂时不需要", false, false));
    }

    @Test
    public void ragQueryAndNegativeToneGuardsWorkCleanly() {
        AgentStageEntity cur = new AgentStageEntity();
        cur.stageName = "体验切入";
        cur.targetSlots = "使用体验,真实顾虑";
        AgentStageEntity next = new AgentStageEntity();
        next.stageName = "权益促续费";
        next.targetSlots = "续费意向,核心关切";

        String query = CustomerCallProfile.buildRagQuery("没有。", cur, next, false);
        Assert.assertTrue(query.contains("没有。"));
        Assert.assertTrue(query.contains("权益促续费"));
        Assert.assertTrue(query.contains("折扣"));
        Assert.assertTrue(query.contains("巡检"));

        CustomerCallProfile negative = new CustomerCallProfile();
        negative.onCustomerSentence("这会儿不方便，用起来不太顺手", "使用体验", new LinkedHashMap<>());
        String block = negative.formatUserProfileBlock();
        Assert.assertFalse(block.contains("已同意目前方便接听"));
        Assert.assertFalse(block.contains("用下来还行"));
    }

    @Test
    public void snapshotRestoresProfileStateOnThinkingYield() {
        CustomerCallProfile profile = new CustomerCallProfile();
        profile.onOpeningSpoken();
        CustomerCallProfile.ProfileSnapshot before = profile.captureSnapshot();

        profile.onCustomerSentence("暂时不需要", "续费意向", new LinkedHashMap<>());
        Assert.assertTrue(profile.tryConsumeSoftDeclineRetention("暂时不需要", false, false));
        Assert.assertEquals(1, profile.getSoftRejectionCount());

        profile.restoreSnapshot(before);
        Assert.assertEquals(0, profile.getSoftRejectionCount());
        Assert.assertTrue(profile.isPostOpeningGreetingOnly("你好"));
        Assert.assertTrue(CustomerCallProfile.isPickupGreeting("喂，你好"));
        Assert.assertFalse(CustomerCallProfile.isPickupGreeting("请问哪位？"));
    }

    @Test
    public void proxyPickupAndThirdPersonMentionsIsolateCustomerIdentity() {
        // 第三人称及停止词不得污染客户性别或姓氏
        CustomerCallProfile thirdParty = new CustomerCallProfile();
        Map<String, String> slots = new LinkedHashMap<>();
        thirdParty.onCustomerSentence("找周小姐，我不知道姓什么，我姓陈", "客户称呼", slots);
        Assert.assertEquals("陈", thirdParty.getSurname());
        Assert.assertEquals(CustomerCallProfile.Gender.UNKNOWN, thirdParty.getGender());
        Assert.assertEquals("", thirdParty.getConfirmedTitle());

        // “不是本人，他在开会”视为代接态，不等同于硬拒呼，也不记录代接人身份给客户
        Assert.assertTrue(CustomerCallProfile.looksLikeProxyAnswerer("不是本人，他在开会呢"));
        Assert.assertFalse(CustomerCallProfile.isHardRefusalOrGoodbye("不是本人，他在开会呢"));
        Assert.assertFalse(CustomerCallProfile.looksLikeProxyAnswerer("打错了，没有这个人"));

        CustomerCallProfile proxyProfile = new CustomerCallProfile();
        proxyProfile.onCustomerSentence("我是他同事，王先生不在", "客户称呼", new LinkedHashMap<>());
        Assert.assertTrue(proxyProfile.isProxyMode());
        Assert.assertEquals("", proxyProfile.getSurname());
        Assert.assertTrue(proxyProfile.formatCompactLedgerLine(false).contains("他人代接"));

        // CRM 自定义变量性别回填应同步生效
        CustomerCallProfile crmSeeded = new CustomerCallProfile();
        Map<String, String> customVars = new LinkedHashMap<>();
        customVars.put("性别", "男");
        customVars.put("称呼", "张总");
        crmSeeded.seedCustomVars(customVars, "客户称呼", new LinkedHashMap<>());
        Assert.assertEquals(CustomerCallProfile.Gender.MALE, crmSeeded.getGender());
        Assert.assertEquals("张总", crmSeeded.getConfirmedTitle());

        // 挂断后 actionable followStatus 映射验证
        com.huixin.outbound.service.ai.dto.PostCallAnalysis wx =
                new com.huixin.outbound.service.ai.dto.PostCallAnalysis();
        wx.intentGrade = "A";
        wx.slots = new LinkedHashMap<>();
        wx.slots.put("下一步动作", "同意加微信发城市测算表");
        Assert.assertEquals("待加微信", PostCallIntentAnalyzer.deriveActionableFollowStatus(wx, ""));
    }
}
