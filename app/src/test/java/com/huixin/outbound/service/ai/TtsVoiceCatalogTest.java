package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

public class TtsVoiceCatalogTest {

    @Test
    public void qwenModelMapsPersonaLabelsAndCosyOnlyIdsToVerifiedVoice() {
        String qwen = "qwen-audio-3.1-tts-flash";
        Assert.assertEquals("longanhuan_v3.1", TtsVoiceCatalog.resolveApiVoice("温柔女声·林悦", qwen));
        Assert.assertEquals("longanhuan_v3.1", TtsVoiceCatalog.resolveApiVoice("沉稳男声·陈安", qwen));
        Assert.assertEquals("longanhuan_v3.1", TtsVoiceCatalog.resolveApiVoice("longanyang", qwen));
        Assert.assertEquals("custom_qwen_voice", TtsVoiceCatalog.resolveApiVoice("custom_qwen_voice", qwen));
    }

    @Test
    public void cosyVoiceModelMapsPersonasAndQwenDefaultToCosyVoices() {
        String cosy = "cosyvoice-v3-flash";
        Assert.assertEquals("longwan", TtsVoiceCatalog.resolveApiVoice("温柔女声·林悦", cosy));
        Assert.assertEquals("longanyang", TtsVoiceCatalog.resolveApiVoice("沉稳男声·陈安", cosy));
        Assert.assertEquals("longxiaochun", TtsVoiceCatalog.resolveApiVoice("亲切客服·周晴", cosy));
        Assert.assertEquals("longcheng", TtsVoiceCatalog.resolveApiVoice("磁性男声·商务", cosy));
        Assert.assertEquals("longwan", TtsVoiceCatalog.resolveApiVoice("longanhuan_v3.1", cosy));
        Assert.assertEquals("my_cloned_voice_01", TtsVoiceCatalog.resolveApiVoice("my_cloned_voice_01", cosy));
    }

    @Test
    public void buildPersonaInstructionIncludesNonStandardDialectAndPresetTone() {
        String instruction = TtsVoiceCatalog.buildPersonaInstruction("沉稳男声·陈安", "四川话");
        Assert.assertTrue(instruction.contains("四川话"));
        Assert.assertTrue(instruction.contains("男声顾问"));
        Assert.assertEquals("", TtsVoiceCatalog.buildPersonaInstruction("longanhuan_v3.1", "普通话"));
    }
}
