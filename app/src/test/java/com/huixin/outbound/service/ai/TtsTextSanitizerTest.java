package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

public class TtsTextSanitizerTest {

    @Test
    public void preservesRareCjkAndHotlinesWhileConvertingRanges() {
        String rareCjkName = "\uD840\uDC00先生，您可以拨打400-123-4567，价格大概15-20万";
        String cleaned = TtsTextSanitizer.sanitize(rareCjkName + " \uD83D\uDE00 [excited]");

        Assert.assertTrue(cleaned.startsWith("\uD840\uDC00先生"));
        Assert.assertTrue(cleaned.contains("400-123-4567"));
        Assert.assertTrue(cleaned.contains("15到20万"));
        Assert.assertFalse(cleaned.contains("excited"));
        Assert.assertFalse(cleaned.contains("\uD83D\uDE00"));
    }

    @Test
    public void streamingSplitSkipsPurePunctuationChunks() {
        List<String> chunks = TtsTextSanitizer.splitForStreaming("您好！。。。请问最近在看哪类方案？");
        Assert.assertEquals(2, chunks.size());
        Assert.assertEquals("您好！", chunks.get(0));
        Assert.assertEquals("请问最近在看哪类方案？", chunks.get(1));
    }

    @Test
    public void preservesPolicyQualifiersInParensWhileStrippingStageCues() {
        String cleaned = TtsTextSanitizer.sanitize("老客续费享八折（不含耗材），今天即可办理（微笑）");
        Assert.assertTrue(cleaned.contains("不含耗材"));
        Assert.assertFalse(cleaned.contains("微笑"));
    }

    @Test
    public void normalizesDatesTimesCurrencyPercentagesAndPhonesForTts() {
        String iso = TtsTextSanitizer.normalizeForSpeech("预约在2026-12-26下午14:30，优惠8.5折、补贴15%，费用¥1280，联系13812345678或400-123-4567。");
        Assert.assertTrue(iso.contains("二零二六年十二月二十六日"));
        Assert.assertTrue(iso.contains("十四点三十分"));
        Assert.assertTrue(iso.contains("八点五折"));
        Assert.assertTrue(iso.contains("百分之十五"));
        Assert.assertTrue(iso.contains("一千二百八十元"));
        Assert.assertTrue(iso.contains("幺三八 幺二三四 五六七八"));
        Assert.assertTrue(iso.contains("四零零 一二三 四五六七"));
        Assert.assertFalse(iso.contains("¥"));
        Assert.assertFalse(iso.contains("13812345678"));

        Assert.assertEquals("二十年", TtsTextSanitizer.normalizeForSpeech("20年"));
        Assert.assertEquals("九点", TtsTextSanitizer.normalizeForSpeech("9:00"));
        Assert.assertEquals("一千零五元", TtsTextSanitizer.normalizeForSpeech("¥1005"));
    }

    @Test
    public void streamingSplitPreservesUnpunctuatedCompoundWordsAndSplitsAtPauses() {
        List<String> noComma = TtsTextSanitizer.splitForStreaming("您看老客续费这边这月刚好有个八折优惠。");
        Assert.assertEquals(1, noComma.size());
        Assert.assertEquals("您看老客续费这边这月刚好有个八折优惠。", noComma.get(0));

        List<String> withComma = TtsTextSanitizer.splitForStreaming("王哥您看我这边，老客续费这月刚好有八折优惠。");
        Assert.assertEquals(2, withComma.size());
        Assert.assertEquals("王哥您看我这边，", withComma.get(0));
        Assert.assertEquals("老客续费这月刚好有八折优惠。", withComma.get(1));
    }
}
