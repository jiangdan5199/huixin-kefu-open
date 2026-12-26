package com.huixin.outbound.util;

import org.junit.Assert;
import org.junit.Test;

public class PhoneUtilTest {

    @Test
    public void normalizesDomesticAndCountryPrefixesConsistently() {
        Assert.assertEquals("13800138000", PhoneUtil.normalize("+86 138-0013-8000"));
        Assert.assertEquals("13800138000", PhoneUtil.normalize("0086 13800138000"));
        Assert.assertEquals("13800138000", PhoneUtil.normalize("8613800138000"));
        Assert.assertEquals("13800138000", PhoneUtil.normalize("013800138000"));
        Assert.assertEquals("01062781234", PhoneUtil.normalize("010-6278-1234"));
        Assert.assertEquals("", PhoneUtil.normalize("  "));
        Assert.assertEquals("", PhoneUtil.normalize(null));
    }
}
