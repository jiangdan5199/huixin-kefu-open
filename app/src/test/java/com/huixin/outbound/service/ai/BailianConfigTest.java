package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

public class BailianConfigTest {

    @Test
    public void validatesApiKeyAndWorkspaceId() {
        Assert.assertNull(BailianConfig.validateApiKey(""));
        Assert.assertNull(BailianConfig.validateApiKey("sk-123456abcdef"));
        Assert.assertNotNull(BailianConfig.validateApiKey("invalid-key"));
        Assert.assertNotNull(BailianConfig.validateApiKey("sk-123 中文"));
        Assert.assertNotNull(BailianConfig.validateApiKey("sk-123\nabc"));

        Assert.assertNull(BailianConfig.validateWorkspaceId(""));
        Assert.assertNull(BailianConfig.validateWorkspaceId("llm-ws-01"));
        Assert.assertNotNull(BailianConfig.validateWorkspaceId("ws/123"));
        Assert.assertNotNull(BailianConfig.validateWorkspaceId("工作空间"));
    }

    @Test
    public void defaultHttpClientReusesSingleSharedInstance() {
        okhttp3.OkHttpClient first = BailianAsrClient.defaultHttpClient();
        okhttp3.OkHttpClient second = BailianAsrClient.defaultHttpClient();
        Assert.assertNotNull(first);
        Assert.assertSame(first, second);
    }
}
