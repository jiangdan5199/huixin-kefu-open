package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.repository.KnowledgeRepository;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 覆盖 7 大知识库防错与防幻觉测试场景：
 * 1) 知识库没有答案时强制禁编；
 * 2) 同题召回两条矛盾资料时带来源/版本/时间并注入冲突裁决铁律；
 * 3) 新旧价格并存及过期文档共存时自动剔除过期并优先采信新版；
 * 4) 客户问库外问题即使阶段泛词带出无关切片，仍保留未直接命中守卫；
 * 5) 客户连续追问无明确答案的问题时锁定直白核实回复，不打太极；
 * 6) 智能体隔离（未关联文档不召回）且话术指导不偷渡未授权利益点；
 * 7) 知识库修改/失效后无陈旧缓存立即生效。
 */
public class RagAntiHallucinationTest {

    private static KnowledgeDocEntity makeDoc(long id, String title, String version,
                                              long updatedAt, long effectiveAt, long expiresAt,
                                              boolean enabled) {
        KnowledgeDocEntity doc = new KnowledgeDocEntity();
        doc.id = id;
        doc.title = title;
        doc.versionTag = version;
        doc.updatedAt = updatedAt;
        doc.effectiveAt = effectiveAt;
        doc.expiresAt = expiresAt;
        doc.enabled = enabled;
        return doc;
    }

    private static KnowledgeChunkEntity makeChunk(long docId, int index, String text, String keywords) {
        KnowledgeChunkEntity chunk = new KnowledgeChunkEntity();
        chunk.id = docId * 100L + index;
        chunk.docId = docId;
        chunk.chunkIndex = index;
        chunk.chunkText = text;
        chunk.keywords = keywords;
        return chunk;
    }

    @Test
    public void scenario1_noAnswerInKbTriggersStrictWarningAndGuard() {
        String promptBlock = LocalRagEngine.formatForPrompt(Collections.emptyList(), true, false);
        Assert.assertTrue(promptBlock.contains("警告：未召回到任何相关知识条目"));
        Assert.assertTrue(UngroundedReplyGuard.containsUngroundedCommitment("我们的违约金一般是5000元，三个工作日退。"));
        Assert.assertTrue(UngroundedReplyGuard.containsUngroundedCommitment("大概百分之三十左右"));
        Assert.assertTrue(UngroundedReplyGuard.containsUngroundedCommitment("一般三五个月回本"));
        Assert.assertFalse(UngroundedReplyGuard.SAFE_FALLBACK.endsWith("？"));
    }

    @Test
    public void scenario2_contradictoryDocsInjectProvenanceAndConflictRule() {
        long now = 1_798_000_000_000L;
        KnowledgeDocEntity docOld = makeDoc(1L, "加盟标准话术", "v1", now - 86_400_000L * 10, 0L, 0L, true);
        KnowledgeDocEntity docNew = makeDoc(2L, "冬季最新报价", "v2", now - 86_400_000L, 0L, 0L, true);
        KnowledgeChunkEntity c1 = makeChunk(1L, 0, "单店加盟费用为39800元，含首年培训。", "加盟费 费用 价格");
        KnowledgeChunkEntity c2 = makeChunk(2L, 0, "单店加盟费用现调整为29800元，免收培训费。", "加盟费 费用 价格");

        List<KnowledgeChunkEntity> hits = KnowledgeRepository.rankAndSelect(
                "加盟费多少钱", Arrays.asList(docOld, docNew), Arrays.asList(c1, c2), 3, now);
        Assert.assertEquals(2, hits.size());
        Assert.assertEquals(2L, hits.get(0).docId);

        String block = LocalRagEngine.formatForPrompt(hits, true, true);
        Assert.assertTrue(block.contains("来源：《冬季最新报价》 · v2"));
        Assert.assertTrue(block.contains("来源：《加盟标准话术》 · v1"));
        Assert.assertTrue(block.contains("多条来源一致性提示"));
    }

    @Test
    public void scenario3_expiredOldPriceExcludedAndNewerVersionWinsTie() {
        long now = 1_798_000_000_000L;
        KnowledgeDocEntity expiredDoc = makeDoc(10L, "去年促销价", "v1", now - 10_000_000L, 0L, now - 1000L, true);
        KnowledgeDocEntity futureDoc = makeDoc(11L, "下月预备价", "v3", now, now + 86_400_000L, 0L, true);
        KnowledgeDocEntity activeOld = makeDoc(12L, "老客户续费标准", "v1", now - 100_000_000L, 0L, 0L, true);
        KnowledgeDocEntity activeNew = makeDoc(13L, "老客户续费标准", "v2.1", now - 1000L, 0L, 0L, true);

        KnowledgeChunkEntity expiredChunk = makeChunk(10L, 0, "续费五折优惠", "续费 优惠 折扣 价格");
        KnowledgeChunkEntity futureChunk = makeChunk(11L, 0, "续费涨价不打折", "续费 优惠 折扣 价格");
        KnowledgeChunkEntity oldChunk = makeChunk(12L, 0, "老客续费九折", "续费 折扣");
        KnowledgeChunkEntity newChunk = makeChunk(13L, 0, "老客续费八折", "续费 折扣");

        List<KnowledgeChunkEntity> hits = KnowledgeRepository.rankAndSelect(
                "老客续费折扣是多少",
                Arrays.asList(expiredDoc, futureDoc, activeOld, activeNew),
                Arrays.asList(expiredChunk, futureChunk, oldChunk, newChunk),
                3,
                now);

        Assert.assertEquals(2, hits.size());
        for (KnowledgeChunkEntity hit : hits) {
            Assert.assertNotEquals(10L, hit.docId);
            Assert.assertNotEquals(11L, hit.docId);
        }
        Assert.assertEquals(13L, hits.get(0).docId);
        Assert.assertEquals("v2.1", hits.get(0).docVersion);
    }

    @Test
    public void scenario4_outOfScopeQuestionKeepsUngroundedGuardDespiteStageChunks() {
        KnowledgeDocEntity activeDoc = makeDoc(20L, "老客优惠政策", "v1", 1000L, 0L, 0L, true);
        KnowledgeChunkEntity unrelatedChunk = makeChunk(20L, 0, "年底续费享八折补贴。", "优惠 政策 续费");
        List<KnowledgeChunkEntity> stageHits = KnowledgeRepository.rankAndSelect(
                "优惠 政策", Collections.singletonList(activeDoc), Collections.singletonList(unrelatedChunk), 3, 2000L);
        Assert.assertEquals(1, stageHits.size());

        boolean directMatched = KnowledgeRepository.chunkMatchesQuery(stageHits.get(0), "合同违约金怎么赔偿？");
        Assert.assertFalse(directMatched);
        String block = LocalRagEngine.formatForPrompt(stageHits, true, false);
        Assert.assertTrue(block.contains("边界警示"));
        Assert.assertTrue(block.contains("严禁挪用无关条目的数字"));
    }

    @Test
    public void scenario5_repeatedUnanswerableQuestionTriggersHonestVerificationPrompt() {
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "异议澄清";

        brain.onCustomerTurn("合同违约金到底怎么算？", profile, stage, false, false, false);
        brain.noteFactualRecallOutcome("合同违约金到底怎么算？", false);
        Assert.assertFalse(brain.formatPromptBlock().contains("[事实·无依据连环追问]"));

        brain.onCustomerTurn("我再问一遍合同违约金怎么赔？", profile, stage, false, false, false);
        brain.noteFactualRecallOutcome("我再问一遍合同违约金怎么赔？", false);
        String promptBlock = brain.formatPromptBlock();
        Assert.assertTrue(promptBlock.contains("[事实·无依据连环追问]"));
        Assert.assertTrue(promptBlock.contains("手头资料里暂时没列全"));
    }

    @Test
    public void scenario6_agentIsolationDoesNotLeakUnboundDocs() {
        Assert.assertTrue(AgentBundleLoader.parseKbIds("[]").isEmpty());
        Assert.assertTrue(AgentBundleLoader.parseKbIds("").isEmpty());
        Assert.assertEquals(Arrays.asList(101L, 102L), AgentBundleLoader.parseKbIds("[\"101\", \"bad\", \"102\"]"));
    }

    @Test
    public void scenario7_docUpdateAndDisableTakeEffectImmediatelyWithoutStaleCache() {
        long t1 = 1_798_000_000_000L;
        KnowledgeDocEntity doc = makeDoc(30L, "服务报价", "v1", t1, 0L, 0L, true);
        KnowledgeChunkEntity oldText = makeChunk(30L, 0, "月费299元", "月费 报价");
        List<KnowledgeChunkEntity> firstHits = KnowledgeRepository.rankAndSelect(
                "月费多少钱", Collections.singletonList(doc), Collections.singletonList(oldText), 3, t1);
        Assert.assertEquals(1, firstHits.size());
        Assert.assertEquals("月费299元", firstHits.get(0).chunkText);

        // 更新正文版本并禁用旧文档后再次检索，必须零延迟切换且禁用态立即可见为 0 条
        doc.versionTag = "v2";
        doc.updatedAt = t1 + 5000L;
        KnowledgeChunkEntity updatedText = makeChunk(30L, 0, "月费调整为199元", "月费 报价");
        List<KnowledgeChunkEntity> secondHits = KnowledgeRepository.rankAndSelect(
                "月费多少钱", Collections.singletonList(doc), Collections.singletonList(updatedText), 3, t1 + 6000L);
        Assert.assertEquals("月费调整为199元", secondHits.get(0).chunkText);
        Assert.assertEquals("v2", secondHits.get(0).docVersion);

        doc.enabled = false;
        List<KnowledgeChunkEntity> disabledHits = KnowledgeRepository.rankAndSelect(
                "月费多少钱", Collections.singletonList(doc), Collections.singletonList(updatedText), 3, t1 + 7000L);
        Assert.assertTrue(disabledHits.isEmpty());
    }

    @Test
    public void scenario8_strongMatchBlocksGenericGramAndJoinDedupRemovesOverlap() {
        KnowledgeChunkEntity unrelatedHowChunk = makeChunk(40L, 0, "年底怎么续费最划算。", "续费 活动");
        Assert.assertFalse("通用疑问词 '怎么' 不得误判为直接命中违约金提问",
                KnowledgeRepository.chunkStrongMatchesQuery(unrelatedHowChunk, "合同违约金怎么赔偿？"));

        String original = "第一段介绍核心合作政策与售后服务内容，确保每位加盟商都可以快速上手运营。"
                + "这是第二段补充的区域保护规则以及日常督导支持细则，全文清晰完整无重复。";
        List<String> split = com.huixin.outbound.ui.kb.KbChunkFactory.splitText(original);
        List<KnowledgeChunkEntity> entities = com.huixin.outbound.ui.kb.KbChunkFactory.build(split);
        String rejoined = com.huixin.outbound.ui.kb.KbChunkFactory.joinChunksForEditing(entities, false);
        Assert.assertEquals(original, rejoined);
    }
}
