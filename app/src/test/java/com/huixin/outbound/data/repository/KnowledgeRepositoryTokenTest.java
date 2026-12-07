package com.huixin.outbound.data.repository;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

public class KnowledgeRepositoryTokenTest {

    @Test
    public void stripsPunctuationAndFiltersNoiseStopGrams() {
        List<String> tokens = KnowledgeRepository.buildTokens("请问，加盟费用多少？");
        Assert.assertTrue(tokens.contains("请问"));
        Assert.assertTrue(tokens.contains("加盟费用多少"));
        Assert.assertTrue(tokens.contains("加盟"));
        Assert.assertTrue(tokens.contains("费用"));
        for (String token : tokens) {
            Assert.assertFalse(token.contains("，"));
            Assert.assertFalse(token.contains("？"));
        }
    }

    @Test
    public void preservesSingleCharQueryAndRejectsBlank() {
        Assert.assertTrue(KnowledgeRepository.buildTokens("   ").isEmpty());
        Assert.assertTrue(KnowledgeRepository.buildTokens(null).isEmpty());
        List<String> single = KnowledgeRepository.buildTokens("价");
        Assert.assertEquals(1, single.size());
        Assert.assertEquals("价", single.get(0));
    }
}
