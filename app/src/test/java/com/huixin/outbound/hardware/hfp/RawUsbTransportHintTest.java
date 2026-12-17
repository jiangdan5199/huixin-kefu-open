package com.huixin.outbound.hardware.hfp;

import org.junit.Assert;
import org.junit.Test;

public class RawUsbTransportHintTest {

    @Test
    public void computeScoPayloadHintMatchesAltSettings() {
        Assert.assertEquals(48, RawUsbTransport.computeScoPayloadHint(17));
        Assert.assertEquals(60, RawUsbTransport.computeScoPayloadHint(25));
        Assert.assertEquals(60, RawUsbTransport.computeScoPayloadHint(33));
        Assert.assertEquals(60, RawUsbTransport.computeScoPayloadHint(63));
        Assert.assertEquals(50, RawUsbTransport.computeScoPayloadHint(9));
        Assert.assertEquals(0, RawUsbTransport.computeScoPayloadHint(0));
        Assert.assertEquals(0, RawUsbTransport.computeScoPayloadHint(-1));
    }
}
