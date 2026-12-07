package com.huixin.outbound.service.ai;

import com.huixin.outbound.service.ai.dto.IntentClassification;
import com.huixin.outbound.util.Logger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class IntentRoutingHelperTest {

    @Before
    public void setUp() {
        Logger.setEnabled(false);
    }

    @After
    public void tearDown() {
        Logger.setEnabled(true);
    }

    @Test
    public void parseClassificationExtractsAdvanceStage() {
        String raw = "```json\n"
                + "{\"matched\": false, \"intentId\": null, \"actionType\": \"NONE\", "
                + "\"extractedCallbackTime\": null, \"confidence\": 0.12, \"advanceStage\": true}\n"
                + "```";
        IntentClassification parsed = IntentRoutingHelper.parseClassification(raw);
        assertNotNull(parsed);
        assertFalse(parsed.matched);
        assertTrue(parsed.advanceStage);
        assertFalse(IntentRoutingHelper.shouldIntercept(parsed));
    }

    @Test
    public void hangupRequiresHighConfidence() {
        IntentClassification ambiguousReject = new IntentClassification();
        ambiguousReject.matched = true;
        ambiguousReject.actionType = "REJECT_HANGUP";
        ambiguousReject.confidence = 0.65d;
        assertFalse(IntentRoutingHelper.shouldIntercept(ambiguousReject));

        IntentClassification zeroConfHangup = new IntentClassification();
        zeroConfHangup.matched = true;
        zeroConfHangup.actionType = "END_CALL";
        zeroConfHangup.confidence = 0.0d;
        assertFalse(IntentRoutingHelper.shouldIntercept(zeroConfHangup));

        IntentClassification firmReject = new IntentClassification();
        firmReject.matched = true;
        firmReject.actionType = "REJECT_HANGUP";
        firmReject.confidence = 0.85d;
        assertTrue(IntentRoutingHelper.shouldIntercept(firmReject));
    }

    @Test
    public void jumpStageUsesStandardThreshold() {
        IntentClassification jump = new IntentClassification();
        jump.matched = true;
        jump.actionType = "JUMP_STAGE";
        jump.confidence = 0.62d;
        assertTrue(IntentRoutingHelper.shouldIntercept(jump));

        jump.confidence = 0.45d;
        assertFalse(IntentRoutingHelper.shouldIntercept(jump));
    }

    @Test
    public void parsesSmallTalkUtteranceAndBlocksAdvanceStage() {
        String raw = "{\"matched\": false, \"intentId\": null, \"actionType\": \"NONE\", "
                + "\"confidence\": 0.91, \"utteranceType\": \"SMALL_TALK\", \"advanceStage\": true}";
        IntentClassification parsed = IntentRoutingHelper.parseClassification(raw);
        assertNotNull(parsed);
        assertTrue(parsed.isSmallTalk());
        assertFalse(parsed.isFiller());
        assertFalse(IntentRoutingHelper.shouldAdvanceStage(parsed));

        String onTopicRaw = "{\"matched\": false, \"intentId\": null, \"actionType\": \"NONE\", "
                + "\"confidence\": 0.88, \"utteranceType\": \"ON_TOPIC\", \"advanceStage\": true}";
        IntentClassification onTopic = IntentRoutingHelper.parseClassification(onTopicRaw);
        assertNotNull(onTopic);
        assertTrue(IntentRoutingHelper.shouldAdvanceStage(onTopic));
    }

    @Test
    public void malformedJsonReturnsNullSafely() {
        assertNull(IntentRoutingHelper.parseClassification("{bad json"));
        assertNull(IntentRoutingHelper.parseClassification("no braces here"));
        assertEquals("a\\\"b", IntentRoutingHelper.escape("a\"b"));
    }
}
