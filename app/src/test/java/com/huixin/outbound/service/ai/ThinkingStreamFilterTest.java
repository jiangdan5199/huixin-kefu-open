package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class ThinkingStreamFilterTest {

    @Test
    public void parsesPlanHeaderChunkByChunkWithoutLeakingMetadataToSpeech() {
        List<TurnPlan> plans = new ArrayList<>();
        StringBuilder spoken = new StringBuilder();
        ThinkingStreamFilter filter = new ThinkingStreamFilter(true, new ThinkingStreamFilter.Listener() {
            @Override public void onPlan(TurnPlan plan) { plans.add(plan); }
            @Override public void onSpokenDelta(String spokenDelta) { spoken.append(spokenDelta); }
        });

        filter.onDelta("@pl");
        filter.onDelta("an{act=VERIFY,gap=未知客户购买型号,未查到订单,");
        filter.onDelta("adv=false,end=false,chk=先致歉核实订单}\n");
        Assert.assertTrue("遇到 >>> 或正文首字符前不应过早泄露头内容", spoken.length() == 0);

        filter.onDelta(">>>\n不好意思，这个型号我手头没显示全，");
        filter.onDelta("先帮您核对再回电。");
        filter.finish();

        Assert.assertEquals(1, plans.size());
        TurnPlan p = plans.get(0);
        Assert.assertTrue(p.parsed);
        Assert.assertEquals("VERIFY", p.act);
        Assert.assertEquals("未知客户购买型号,未查到订单", p.gap);
        Assert.assertFalse(p.adv);
        Assert.assertFalse(p.end);
        Assert.assertEquals("先致歉核实订单", p.chk);
        Assert.assertTrue(p.blocksStageAdvance());
        Assert.assertEquals("不好意思，这个型号我手头没显示全，先帮您核对再回电。", spoken.toString());
        Assert.assertFalse(spoken.toString().contains("@plan"));
        Assert.assertFalse(spoken.toString().contains(">>>"));
    }

    @Test
    public void handlesPlainTextWithoutPlanHeaderWithZeroDrop() {
        List<TurnPlan> plans = new ArrayList<>();
        StringBuilder spoken = new StringBuilder();
        ThinkingStreamFilter filter = new ThinkingStreamFilter(true, new ThinkingStreamFilter.Listener() {
            @Override public void onPlan(TurnPlan plan) { plans.add(plan); }
            @Override public void onSpokenDelta(String spokenDelta) { spoken.append(spokenDelta); }
        });

        filter.onDelta("好的，我帮您");
        filter.onDelta("登记下来。");
        filter.finish();

        Assert.assertTrue(plans.isEmpty());
        Assert.assertEquals("好的，我帮您登记下来。", spoken.toString());
    }

    @Test
    public void handlesPlanWithoutArrowsAndExtractsCallbackMetadata() {
        List<TurnPlan> plans = new ArrayList<>();
        StringBuilder spoken = new StringBuilder();
        ThinkingStreamFilter filter = new ThinkingStreamFilter(true, new ThinkingStreamFilter.Listener() {
            @Override public void onPlan(TurnPlan plan) { plans.add(plan); }
            @Override public void onSpokenDelta(String spokenDelta) { spoken.append(spokenDelta); }
        });

        filter.onDelta("@plan{act=CALLBACK,gap=无,adv=true,end=true,cb_time=下周三下午三点,intent=开车/开会}\n");
        filter.onDelta("您先忙，下周三下午三点我再打给您。");
        filter.finish();

        Assert.assertEquals(1, plans.size());
        TurnPlan p = plans.get(0);
        Assert.assertTrue(p.parsed);
        Assert.assertEquals("CALLBACK", p.act);
        Assert.assertFalse(p.hasUnresolvedGap());
        Assert.assertTrue(p.blocksStageAdvance());
        Assert.assertTrue(p.end);
        Assert.assertEquals("下周三下午三点", p.cbTime);
        Assert.assertEquals("开车/开会", p.intent);
        Assert.assertEquals("您先忙，下周三下午三点我再打给您。", spoken.toString());
    }

    @Test
    public void stripHeaderCleansDefensiveFormats() {
        Assert.assertEquals("您先忙。",
                TurnPlan.stripHeader("@plan{act=END,end=true}\n>>>\n您先忙。"));
        Assert.assertEquals("抱歉我核实一下。",
                TurnPlan.stripHeader("@plan{act=VERIFY} say: 抱歉我核实一下。"));
        Assert.assertEquals("正文",
                TurnPlan.stripHeader("@plan{act=ANSWER\n正文"));
    }

    @Test
    public void parsesToneCommitAndVerificationBlockerState() {
        TurnPlan p = TurnPlan.parseHeader(
                "@plan{act=VERIFY,tone=忙碌克制,gap=缺购买设备型号,commit=先核对购买记录再回电,adv=false,end=false,chk=不推销不重复}");
        Assert.assertTrue(p.parsed);
        Assert.assertEquals("VERIFY", p.act);
        Assert.assertEquals("忙碌克制", p.tone);
        Assert.assertEquals("缺购买设备型号", p.gap);
        Assert.assertEquals("先核对购买记录再回电", p.commit);
        Assert.assertTrue(p.isVerificationBlocker());
        Assert.assertTrue(p.blocksStageAdvance());
    }

    @Test
    public void parsesMultilinePlanAndConsumesTrailingArrows() {
        List<TurnPlan> plans = new ArrayList<>();
        StringBuilder spoken = new StringBuilder();
        ThinkingStreamFilter filter = new ThinkingStreamFilter(true, new ThinkingStreamFilter.Listener() {
            @Override public void onPlan(TurnPlan plan) { plans.add(plan); }
            @Override public void onSpokenDelta(String spokenDelta) { spoken.append(spokenDelta); }
        });

        filter.onDelta("@plan{act=ANSWER,\n");
        filter.onDelta("gap=无,\n");
        filter.onDelta("adv=false,end=false}\n");
        filter.onDelta(">");
        filter.onDelta(">");
        filter.finish();

        Assert.assertEquals(1, plans.size());
        Assert.assertTrue(plans.get(0).parsed);
        Assert.assertEquals("ANSWER", plans.get(0).act);
        Assert.assertEquals("", spoken.toString());

        List<TurnPlan> plans2 = new ArrayList<>();
        StringBuilder spoken2 = new StringBuilder();
        ThinkingStreamFilter filter2 = new ThinkingStreamFilter(true, new ThinkingStreamFilter.Listener() {
            @Override public void onPlan(TurnPlan plan) { plans2.add(plan); }
            @Override public void onSpokenDelta(String spokenDelta) { spoken2.append(spokenDelta); }
        });
        filter2.onDelta("@plan{act=ANSWER,end=false}\n> 您好，这边帮您核实。");
        filter2.finish();
        Assert.assertEquals(1, plans2.size());
        Assert.assertEquals("您好，这边帮您核实。", spoken2.toString());
    }
}
