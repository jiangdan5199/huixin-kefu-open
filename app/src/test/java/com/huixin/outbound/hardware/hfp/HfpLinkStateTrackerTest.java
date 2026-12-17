package com.huixin.outbound.hardware.hfp;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class HfpLinkStateTrackerTest {

    @Test
    public void slcNegotiationMessagesDoNotFakeReady() {
        HfpLinkStateTracker tracker = new HfpLinkStateTracker();

        HfpLinkStateTracker.Snapshot s1 = tracker.onNativeStatus(
                HfpNativeEvent.Stage.RFCOMM_CONNECTED, "RFCOMM SABM/UA handshake done");
        Assert.assertFalse(s1.hfpConnected);
        Assert.assertEquals(HfpNativeEvent.Stage.RFCOMM_CONNECTED, s1.stage);

        // 即便原生侧误传 STAGE_HFP_SLC 且未完成握手，也不得标为 hfpConnected=true
        HfpLinkStateTracker.Snapshot s2 = tracker.onNativeStatus(
                HfpNativeEvent.Stage.HFP_SLC, "start HFP SLC command exchange (AT+BRSF/CIND/CMER)");
        Assert.assertFalse(s2.hfpConnected);
        Assert.assertEquals(HfpNativeEvent.Stage.RFCOMM_CONNECTED, s2.stage);

        // 诊断性 L2CAP/RFCOMM RX 不应把展示阶段从 4/4 回退到 2/4
        HfpLinkStateTracker.Snapshot s3 = tracker.onNativeStatus(
                HfpNativeEvent.Stage.L2CAP_CONNECTED, "RFCOMM rx type=0xEF dlci=0 info=4");
        Assert.assertFalse(s3.hfpConnected);
        Assert.assertEquals(HfpNativeEvent.Stage.RFCOMM_CONNECTED, s3.stage);

        HfpLinkStateTracker.Snapshot s4 = tracker.onNativeStatus(
                HfpNativeEvent.Stage.HFP_SLC, "drop HFP runtime AT because HFP SLC is not ready");
        Assert.assertFalse(s4.hfpConnected);
        Assert.assertEquals(HfpNativeEvent.Stage.RFCOMM_CONNECTED, s4.stage);
    }

    @Test
    public void establishedSlcStaysReadyAcrossDiagnosticEventsUntilDisconnect() {
        HfpLinkStateTracker tracker = new HfpLinkStateTracker();

        HfpLinkStateTracker.Snapshot ready = tracker.onNativeStatus(
                HfpNativeEvent.Stage.HFP_SLC, "HFP service level connection established");
        Assert.assertTrue(ready.hfpConnected);
        Assert.assertEquals(HfpNativeEvent.Stage.HFP_SLC, ready.stage);

        HfpLinkStateTracker.Snapshot rxDiag = tracker.onNativeStatus(
                HfpNativeEvent.Stage.L2CAP_CONNECTED, "RFCOMM rx type=0xEF dlci=6 info=12");
        Assert.assertTrue(rxDiag.hfpConnected);
        Assert.assertEquals(HfpNativeEvent.Stage.HFP_SLC, rxDiag.stage);

        HfpLinkStateTracker.Snapshot nonFatalScoErr = tracker.onNativeStatus(
                HfpNativeEvent.Stage.ERROR, "SCO setup failed status=0x11");
        Assert.assertTrue(nonFatalScoErr.hfpConnected);

        HfpLinkStateTracker.Snapshot disconnected = tracker.onNativeStatus(
                HfpNativeEvent.Stage.ERROR, "ACL disconnected");
        Assert.assertFalse(disconnected.hfpConnected);
        Assert.assertEquals(HfpNativeEvent.Stage.ERROR, disconnected.stage);
    }

    @Test
    public void atDispatchDetectsNativeDropAndMissingOutbound() {
        HfpNativeEvent drop = new HfpNativeEvent(
                HfpNativeEvent.Type.STATUS,
                HfpNativeEvent.Stage.RFCOMM_CONNECTED,
                0,
                null,
                "drop HFP runtime AT because HFP SLC is not ready");
        Assert.assertNotNull(HfpLinkStateTracker.checkAtDispatchError(Collections.singletonList(drop)));

        Assert.assertNotNull(HfpLinkStateTracker.checkAtDispatchError(Collections.emptyList()));

        HfpNativeEvent outbound = new HfpNativeEvent(
                HfpNativeEvent.Type.OUTBOUND_HCI,
                HfpNativeEvent.Stage.HFP_SLC,
                0x2010,
                new byte[]{0x02},
                "HFP runtime AT command");
        HfpNativeEvent sentStatus = new HfpNativeEvent(
                HfpNativeEvent.Type.STATUS,
                HfpNativeEvent.Stage.HFP_SLC,
                0,
                null,
                "runtime HFP AT sent: ATD10086;");
        Assert.assertNull(HfpLinkStateTracker.checkAtDispatchError(Arrays.asList(outbound, sentStatus)));
    }

    @Test
    public void stageReadyDoesNotOpenScoAndActiveScoSurvivesRfcommTransient() {
        // Stage.READY(12) 空闲态绝不能触发 scoLinkOpen=true
        Assert.assertFalse(HfpLinkStateTracker.nextScoLinkOpen(
                false, HfpNativeEvent.Stage.READY, "HFP call state idle"));

        boolean scoOpen = HfpLinkStateTracker.nextScoLinkOpen(
                false, HfpNativeEvent.Stage.SCO_ACTIVE, "SCO audio link active handle=385");
        Assert.assertTrue(scoOpen);

        // 通话期间出现 call indicator stream active (STAGE_READY=12) 应继续保持 SCO 开启
        Assert.assertTrue(HfpLinkStateTracker.nextScoLinkOpen(
                scoOpen, HfpNativeEvent.Stage.READY, "call indicator stream active"));

        // SCO 断开后立即关闭 scoLinkOpen
        Assert.assertFalse(HfpLinkStateTracker.nextScoLinkOpen(
                scoOpen, HfpNativeEvent.Stage.HFP_SLC, "SCO disconnected handle=385 reason=19"));

        // SCO 活跃期间的 RFCOMM 瞬态波动不能把 hfpConnected 拉成 false
        HfpLinkStateTracker tracker = new HfpLinkStateTracker();
        tracker.onNativeStatus(HfpNativeEvent.Stage.HFP_SLC, "HFP service level connection established");
        HfpLinkStateTracker.Snapshot duringScoDrop = tracker.onNativeStatus(
                HfpNativeEvent.Stage.SCO_ACTIVE,
                "RFCOMM control channel dropped during call: schedule reopen");
        Assert.assertTrue(duringScoDrop.hfpConnected);
        Assert.assertEquals(HfpNativeEvent.Stage.SCO_ACTIVE, duringScoDrop.stage);
    }
}
