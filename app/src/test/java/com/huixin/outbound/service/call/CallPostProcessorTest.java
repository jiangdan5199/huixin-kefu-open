package com.huixin.outbound.service.call;

import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.service.ai.TtsTextSanitizer;

import org.junit.Assert;
import org.junit.Test;

public class CallPostProcessorTest {

    @Test
    public void pendingAnalysisDetectionCoversRecoveryEdgeCases() {
        CallAttemptEntity pending = new CallAttemptEntity();
        pending.status = CallAttemptEntity.STATUS_CONNECTED;
        pending.intentGrade = "";
        pending.summary = "";
        pending.transcriptJson = "[{\"role\":\"customer\",\"text\":\"多少钱\"}]";
        Assert.assertTrue(CallPostProcessor.isAnalysisPending(pending));

        CallAttemptEntity missed = new CallAttemptEntity();
        missed.status = CallAttemptEntity.STATUS_MISSED;
        missed.transcriptJson = "[{\"role\":\"customer\",\"text\":\"喂\"}]";
        Assert.assertFalse(CallPostProcessor.isAnalysisPending(missed));

        CallAttemptEntity emptyTranscript = new CallAttemptEntity();
        emptyTranscript.status = CallAttemptEntity.STATUS_CONNECTED;
        emptyTranscript.transcriptJson = "[]";
        Assert.assertFalse(CallPostProcessor.isAnalysisPending(emptyTranscript));

        CallAttemptEntity completed = new CallAttemptEntity();
        completed.status = CallAttemptEntity.STATUS_CONNECTED;
        completed.intentGrade = "B";
        completed.summary = "已约周三发测算";
        completed.transcriptJson = "[{\"role\":\"customer\",\"text\":\"发我看看\"}]";
        Assert.assertFalse(CallPostProcessor.isAnalysisPending(completed));
        Assert.assertNotNull(TtsTextSanitizer.sanitize("好的，一会发您。"));
    }
}
