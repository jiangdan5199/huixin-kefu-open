package com.huixin.outbound.hardware.hfp;

import org.junit.Assert;
import org.junit.Test;

public class HfpLocalDeviceFilterTest {

    @Test
    public void rejectsPlaceholderAndMalformedMacs() {
        Assert.assertFalse(HfpLocalDeviceFilter.isBindableMac(null));
        Assert.assertFalse(HfpLocalDeviceFilter.isBindableMac(""));
        Assert.assertFalse(HfpLocalDeviceFilter.isBindableMac("00:00:00:00:00:00"));
        Assert.assertFalse(HfpLocalDeviceFilter.isBindableMac("FF:FF:FF:FF:FF:FF"));
        Assert.assertFalse(HfpLocalDeviceFilter.isBindableMac("02:00:00:00:00:00"));
        Assert.assertFalse(HfpLocalDeviceFilter.isBindableMac("AA:BB:CC:DD:EE"));
    }

    @Test
    public void acceptsValidHardwareMacInMixedCase() {
        Assert.assertTrue(HfpLocalDeviceFilter.isBindableMac("aa:bb:cc:11:22:33"));
        Assert.assertTrue(HfpLocalDeviceFilter.isBindableMac(" A4:C1:38:9F:01:2B "));
    }
}
