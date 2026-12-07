package com.huixin.outbound.data.db;

import android.content.Context;

import com.huixin.outbound.data.db.dao.AgentDao;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 首次启动种子数据：仅当智能体表为空时写入 1 个默认招商邀约智能体及其 4 个主线阶段与 4 条全局意图。
 */
public final class DatabaseSeeder {

    private static final String TAG = "Seeder";

    private DatabaseSeeder() {
    }

    /**
     * 在 IO 线程检查并写入默认智能体；已有数据时直接返回。
     */
    public static void seedIfNeeded(Context context) {
        AppExecutors.io().execute(() -> {
            try {
                seed(AppDatabase.get(context.getApplicationContext()));
            } catch (Throwable error) {
                Logger.e(TAG, "写入默认智能体失败", error);
            }
        });
    }

    private static void seed(AppDatabase db) {
        AgentDao agentDao = db.agentDao();
        if (agentDao.count() > 0) {
            return;
        }
        long now = TimeUtil.now();
        db.runInTransaction(() -> {
            AgentEntity agent = new AgentEntity();
            agent.name = "林悦 · 招商邀约顾问";
            agent.shortName = "林悦";
            agent.avatarUri = "avatar_lin_yue";
            agent.scenario = "品牌招商 / 意向初筛";
            agent.enabled = true;
            agent.voiceId = "温柔女声·林悦";
            agent.dialect = "普通话";
            agent.bgAudio = "轻柔办公室白噪音";
            agent.bgVolume = 20;
            agent.customerRole = "咨询过加盟项目的潜在创业者";
            agent.openingText = "您好，我是林悦，之前您在我们官网留过加盟咨询的信息。"
                    + "今天想用两分钟跟您确认几个开店的小问题，您现在方便接电话吗？";
            agent.systemPrompt = buildSystemPrompt(agent.shortName, agent.customerRole, agent.scenario);
            agent.interruptLevel = "中（自然打断）";
            agent.kbIdsJson = "[]";
            agent.createdAt = now;
            long agentId = agentDao.insert(agent);

            List<AgentStageEntity> stages = buildStages(agentId);
            long closingStageId = 0;
            for (AgentStageEntity stage : stages) {
                long stageId = agentDao.insertStage(stage);
                if (stage.sortOrder == 3) {
                    closingStageId = stageId;
                }
            }
            for (AgentGlobalIntentEntity intent : buildIntents(agentId, closingStageId)) {
                agentDao.insertIntent(intent);
            }
        });
        Logger.i(TAG, "已写入默认智能体种子数据");
    }

    /**
     * 主控 System Prompt：取自开发规范 8.1 模板，静态变量按默认智能体填充，
     * 阶段/知识库/耳语等动态变量保留占位符由编排层渲染。
     */
    private static String buildSystemPrompt(String personaName, String customerRole, String scenario) {
        return "# 角色与关系\n"
                + "你是" + personaName + "，当前正在通过电话与「" + customerRole + "（{{customer_name}}）」通话。\n"
                + "你的业务场景是：" + scenario + "。\n"
                + "\n"
                + "# 电话口语铁律（最高优先级，严禁违背）\n"
                + "1. 每次回复必须控制在 1～2 句简短口语内（不超过 45 个汉字），像真人打电话一样自然停顿，严禁长篇大论。\n"
                + "2. 严禁输出任何 Markdown 符号（如 **、#、-、1.）、括号旁白、表情符号或网址链接。\n"
                + "3. 遇到数字与区间按中文口语自然表达（例如说“三万九千八”“五到七个月”，不说“3.98w”或“5-7m”）。\n"
                + "4. 若客户打断或表达忙碌，先简短共情再顺势回应，绝不生硬背稿。\n"
                + "5. 所有费用、补贴、政策必须严格以【知识库参考】为准，知识库未提及的一律回复“具体细节我稍后让区域经理微信发您确认”，严禁编造承诺。\n"
                + "\n"
                + "# 当前通话主线阶段\n"
                + "- 当前阶段：{{stage_name}}（第 {{stage_index}} / {{stage_total}} 阶段）\n"
                + "- 本阶段唯一目标：{{stage_prompt}}\n"
                + "- 本阶段需采集信息槽位：{{target_slots}}（已采集：{{collected_slots}}）\n"
                + "- 进入下一阶段条件：{{advance_condition}}\n"
                + "\n"
                + "# 知识库参考（本轮实时召回）\n"
                + "{{rag_chunks_or_none}}\n"
                + "\n"
                + "# 人工耳语指令（若有内容则本轮优先执行，客户不可见）\n"
                + "{{whisper_instruction_or_none}}\n";
    }

    private static List<AgentStageEntity> buildStages(long agentId) {
        List<AgentStageEntity> stages = new ArrayList<>();

        AgentStageEntity opening = new AgentStageEntity();
        opening.agentId = agentId;
        opening.sortOrder = 0;
        opening.stageName = "开场破冰";
        opening.targetSlots = "客户称呼,是否方便通话";
        opening.advanceCondition = "客户确认身份并同意继续沟通";
        opening.stagePrompt = "先自报家门并说明来意，用一句话确认客户现在是否方便接听；"
                + "若客户正在忙或要求稍后联系，立即礼貌致歉并约定回拨时间，不要继续推销。";
        stages.add(opening);

        AgentStageEntity discovery = new AgentStageEntity();
        discovery.agentId = agentId;
        discovery.sortOrder = 1;
        discovery.stageName = "需求摸底";
        discovery.targetSlots = "所在城市,开店预算,铺面情况,创业经验";
        discovery.advanceCondition = "客户确认所在城市与预算区间";
        discovery.stagePrompt = "用两个开放式问题了解客户所在城市、可投入预算和是否已有铺面，"
                + "顺势记录关键条件；本阶段不做任何价格承诺，只做条件确认与需求澄清。";
        stages.add(discovery);

        AgentStageEntity solution = new AgentStageEntity();
        solution.agentId = agentId;
        solution.sortOrder = 2;
        solution.stageName = "方案呈现";
        solution.targetSlots = "核心关切,回本周期预期";
        solution.advanceCondition = "客户对方案与回本周期表示认可或提出具体疑问";
        solution.stagePrompt = "结合知识库中的城市政策与回本测算，讲清楚合作费用包含的服务与大致回本周期；"
                + "客户问价时只引用知识库内容，知识库未覆盖的细节统一回复由区域经理微信确认。";
        stages.add(solution);

        AgentStageEntity closing = new AgentStageEntity();
        closing.agentId = agentId;
        closing.sortOrder = 3;
        closing.stageName = "转化收口";
        closing.targetSlots = "下一步动作,微信号,方便联系时间";
        closing.advanceCondition = "客户同意添加微信或约定面谈与回拨时间";
        closing.stagePrompt = "给出明确的下一步动作：加微信发测算表、预约面谈或约定回拨时间；"
                + "确认后礼貌收尾并复述一遍关键信息，不要在收口阶段再抛出新的卖点。";
        stages.add(closing);

        return stages;
    }

    private static List<AgentGlobalIntentEntity> buildIntents(long agentId, long closingStageId) {
        List<AgentGlobalIntentEntity> intents = new ArrayList<>();

        AgentGlobalIntentEntity price = new AgentGlobalIntentEntity();
        price.agentId = agentId;
        price.intentName = "费用异议";
        price.triggerExamples = "太贵了,费用太高,考虑一下,再看看";
        price.actionType = AgentGlobalIntentEntity.ACTION_RETURN_STAGE;
        price.targetStageId = 0;
        price.responsePrompt = "先共情客户的预算顾虑，再引导知识库召回报价构成与回本周期，"
                + "用一句话说明投入产出；安抚完毕保持当前阶段不变，下一轮无缝回到原阶段继续推进。";
        price.enabled = true;
        intents.add(price);

        AgentGlobalIntentEntity wechat = new AgentGlobalIntentEntity();
        wechat.agentId = agentId;
        wechat.intentName = "要求加微信";
        wechat.triggerExamples = "加个微信,微信号多少,发我资料,发个方案";
        wechat.actionType = AgentGlobalIntentEntity.ACTION_JUMP_STAGE;
        wechat.targetStageId = closingStageId;
        wechat.responsePrompt = "顺势确认客户要加微信，直接进入转化收口阶段，"
                + "核对微信号并承诺发送测算表与所在城市政策，不再重复方案介绍。";
        wechat.enabled = true;
        intents.add(wechat);

        AgentGlobalIntentEntity busy = new AgentGlobalIntentEntity();
        busy.agentId = agentId;
        busy.intentName = "开车/开会";
        busy.triggerExamples = "在开车,不方便,在开会,稍后再说";
        busy.actionType = AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP;
        busy.targetStageId = 0;
        busy.responsePrompt = "立即轻声道歉并停止推销，用一句话确认方便回拨的时间段，"
                + "播报完毕写入回拨提醒并挂断。";
        busy.enabled = true;
        intents.add(busy);

        AgentGlobalIntentEntity reject = new AgentGlobalIntentEntity();
        reject.agentId = agentId;
        reject.intentName = "明确拒绝";
        reject.triggerExamples = "不需要,别打了,没兴趣,已经买了";
        reject.actionType = AgentGlobalIntentEntity.ACTION_REJECT_HANGUP;
        reject.targetStageId = 0;
        reject.responsePrompt = "不辩解不纠缠，礼貌致歉并祝对方生活愉快，播报完毕直接挂断并将客户标记为 D 类。";
        reject.enabled = true;
        intents.add(reject);

        return intents;
    }
}
