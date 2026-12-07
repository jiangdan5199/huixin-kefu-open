package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

public class RagSynonymExpanderTest {

    private static final String SAMPLE_CONFIG = "{\n"
            + "  \"synonymGroups\": [\n"
            + "    [\"加盟费\", \"合作费用\", \"多少钱\", \"预算\", \"门槛\"],\n"
            + "    [\"回本\", \"回本周期\", \"多久赚\"]\n"
            + "  ],\n"
            + "  \"factualPolicyKeywords\": [\"多少钱\", \"加盟费\", \"回本\", \"折扣\"],\n"
            + "  \"followUpCues\": [\"那个\", \"多少\", \"能行吗\"]\n"
            + "}";

    @Test
    public void expandsColloquialSynonymsAndFollowUpContext() {
        RagSynonymExpander expander = RagSynonymExpander.fromJson(SAMPLE_CONFIG);

        String expanded = expander.expandQuery("开你们这个门槛高不高，要多少钱？", "");
        Assert.assertTrue(expanded.contains("合作费用"));
        Assert.assertTrue(expanded.contains("加盟费"));

        String followUp = expander.expandQuery("那个大概怎么算？", "我们核心是品牌加盟费与门店回本扶持");
        Assert.assertTrue(followUp.contains("加盟费"));
        Assert.assertTrue(followUp.contains("回本"));

        Assert.assertTrue(expander.isFactualPolicyQuestion("现在有啥折扣，多少钱"));
        Assert.assertFalse(expander.isFactualPolicyQuestion("今天天气真不错啊"));
    }
}
