package com.huixin.outbound.data.repository;

import org.junit.Assert;
import org.junit.Test;

public class CustomerRepositoryEscapeTest {

    @Test
    public void escapesLikeWildcardsAndBackslashes() {
        Assert.assertEquals("", CustomerRepository.escapeLikeKeyword(null));
        Assert.assertEquals("", CustomerRepository.escapeLikeKeyword("   "));
        Assert.assertEquals("张三", CustomerRepository.escapeLikeKeyword("  张三  "));
        Assert.assertEquals("100\\%", CustomerRepository.escapeLikeKeyword("100%"));
        Assert.assertEquals("a\\_b", CustomerRepository.escapeLikeKeyword("a_b"));
        Assert.assertEquals("\\\\\\%\\_", CustomerRepository.escapeLikeKeyword("\\%_"));
    }
}
