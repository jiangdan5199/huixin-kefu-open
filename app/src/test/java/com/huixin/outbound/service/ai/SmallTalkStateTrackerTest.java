package com.huixin.outbound.service.ai;

import com.huixin.outbound.service.ai.dto.IntentClassification;

import org.junit.Assert;
import org.junit.Test;

public class SmallTalkStateTrackerTest {

    @Test
    public void tracksEscalatingSmallTalkAndResetsOnTopic() {
        SmallTalkStateTracker tracker = new SmallTalkStateTracker();

        IntentClassification chat = IntentClassification.none();
        chat.utteranceType = "SMALL_TALK";
        chat.advanceStage = true;

        Assert.assertFalse(SmallTalkStateTracker.shouldConsumeStageTurn(chat));
        Assert.assertFalse(IntentRoutingHelper.shouldAdvanceStage(chat));

        Assert.assertEquals(1, tracker.onClassification(chat, false));
        Assert.assertEquals(2, tracker.onClassification(chat, false));
        Assert.assertEquals(3, tracker.onClassification(chat, false));
        Assert.assertEquals(3, tracker.onClassification(chat, false));
        Assert.assertEquals(4, tracker.getTotalSmallTalk());

        IntentClassification filler = IntentClassification.none();
        filler.utteranceType = "FILLER";
        Assert.assertEquals(-1, tracker.onClassification(filler, false));
        Assert.assertFalse(SmallTalkStateTracker.shouldConsumeStageTurn(filler));

        IntentClassification onTopic = IntentClassification.none();
        onTopic.utteranceType = "ON_TOPIC";
        onTopic.advanceStage = true;
        Assert.assertEquals(0, tracker.onClassification(onTopic, false));
        Assert.assertEquals(0, tracker.getConsecutiveSmallTalk());
        Assert.assertTrue(SmallTalkStateTracker.shouldConsumeStageTurn(onTopic));
        Assert.assertTrue(IntentRoutingHelper.shouldAdvanceStage(onTopic));
    }
}
