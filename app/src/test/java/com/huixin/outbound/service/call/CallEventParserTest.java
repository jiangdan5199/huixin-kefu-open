package com.huixin.outbound.service.call;

import com.huixin.outbound.hardware.hfp.HfpNativeEvent;

import org.junit.Assert;
import org.junit.Test;

public class CallEventParserTest {

    @Test
    public void extractsSemanticCallEventAndMapsLifecycle() {
        Assert.assertEquals("connected_sco_rx",
                CallEventParser.extractCallEventKey("status: HFP call event connected_sco_rx extra"));
        Assert.assertNull(CallEventParser.extractCallEventKey("HFP connected"));

        CallEventParser.Outcome out = CallEventParser.parse(
                HfpNativeEvent.Stage.READY, "HFP call event rejected_or_failed", true, false);
        Assert.assertEquals(CallEventParser.Type.END_REJECTED, out.type);

        Assert.assertEquals(CallEventParser.Type.IDLE_CLEANUP_SESSION,
                CallEventParser.parse(HfpNativeEvent.Stage.READY, "call=0 setup=0", false, false).type);

        Assert.assertEquals(CallEventParser.Type.INCOMING_COLLISION,
                CallEventParser.parse(HfpNativeEvent.Stage.READY,
                        "HFP call event incoming_ringing", true, false).type);
        Assert.assertEquals(CallEventParser.Type.SCO_PREEMPTED,
                CallEventParser.parse(HfpNativeEvent.Stage.READY,
                        "HFP call event sco_audio_preempted", true, true).type);
    }
}
