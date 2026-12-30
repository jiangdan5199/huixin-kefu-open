package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class TtsVoiceCatalogTest {

    @Test
    public void qwenModelDifferentiatesAllSixPresetsByGenderAndTimbre() {
        String qwen = "qwen-audio-3.1-tts-flash";
        Assert.assertEquals("longanhuan_v3.1", TtsVoiceCatalog.resolveApiVoice("温柔女声·林悦", qwen));
        Assert.assertEquals("xunanchuan_v3.1", TtsVoiceCatalog.resolveApiVoice("沉稳男声·陈安", qwen));
        Assert.assertEquals("longanlingxin_v3.1", TtsVoiceCatalog.resolveApiVoice("亲切客服·周晴", qwen));
        Assert.assertEquals("yuxiaoyun_v3.1", TtsVoiceCatalog.resolveApiVoice("活力女声·小欣", qwen));
        Assert.assertEquals("longanfengyue_v3.1", TtsVoiceCatalog.resolveApiVoice("播音女声·标准", qwen));
        Assert.assertEquals("anmingyuan_v3.1", TtsVoiceCatalog.resolveApiVoice("磁性男声·商务", qwen));
        Assert.assertEquals("longanhuan_v3.1", TtsVoiceCatalog.resolveApiVoice("longanyang", qwen));
        Assert.assertEquals("custom_qwen_voice", TtsVoiceCatalog.resolveApiVoice("custom_qwen_voice", qwen));

        Set<String> resolvedSet = new HashSet<>();
        for (TtsVoiceCatalog.Entry entry : TtsVoiceCatalog.presets()) {
            resolvedSet.add(TtsVoiceCatalog.resolveApiVoice(entry.label, qwen));
        }
        Assert.assertEquals(6, resolvedSet.size());
    }

    @Test
    public void cosyVoiceModelMapsPersonasAndQwenDefaultToCosyVoices() {
        String cosy = "cosyvoice-v3-flash";
        Assert.assertEquals("longwan", TtsVoiceCatalog.resolveApiVoice("温柔女声·林悦", cosy));
        Assert.assertEquals("longanyang", TtsVoiceCatalog.resolveApiVoice("沉稳男声·陈安", cosy));
        Assert.assertEquals("longxiaochun", TtsVoiceCatalog.resolveApiVoice("亲切客服·周晴", cosy));
        Assert.assertEquals("longhua", TtsVoiceCatalog.resolveApiVoice("活力女声·小欣", cosy));
        Assert.assertEquals("longcheng", TtsVoiceCatalog.resolveApiVoice("磁性男声·商务", cosy));
        Assert.assertEquals("longwan", TtsVoiceCatalog.resolveApiVoice("longanhuan_v3.1", cosy));
        Assert.assertEquals("my_cloned_voice_01", TtsVoiceCatalog.resolveApiVoice("my_cloned_voice_01", cosy));
    }

    @Test
    public void voiceProfileTracksGenderAndPersonaInstructionPreservesDialect() {
        TtsVoiceCatalog.VoiceProfile male = TtsVoiceCatalog.resolveVoiceProfile("磁性男声·商务", "qwen-audio-3.1-tts-flash");
        Assert.assertEquals("男声", male.genderLabel);
        Assert.assertEquals("anmingyuan_v3.1", male.apiVoiceId);
        Assert.assertTrue(male.uiBadge().contains("男声"));

        String instruction = TtsVoiceCatalog.buildPersonaInstruction("沉稳男声·陈安", "四川话");
        Assert.assertTrue(instruction.contains("四川话"));
        Assert.assertTrue(instruction.contains("男声顾问"));
        Assert.assertEquals("", TtsVoiceCatalog.buildPersonaInstruction("longanhuan_v3.1", "普通话"));
    }

    @Test
    public void prosodyGradientAudibleAndAdaptsToMood() {
        float[] reject = TtsVoiceCatalog.prosodyFor("REJECT", "权益促续费");
        Assert.assertEquals(0.94f, reject[0], 0.001f);
        Assert.assertEquals(0.95f, reject[1], 0.001f);

        float[] billing = TtsVoiceCatalog.prosodyFor(null, "政策算账");
        Assert.assertEquals(1.01f, billing[0], 0.001f);

        float[] impatient = TtsVoiceCatalog.prosodyFor(null, "需求摸底", 2, 1.0f);
        Assert.assertEquals(1.00f, impatient[0], 0.001f);
        Assert.assertTrue("客户急躁时稳住语速不跟着加速", impatient[0] <= 1.00f);

        String combined = BailianTtsClient.combineInstructions("请用自然亲切的东北话口吻沟通。", "放轻放缓语速。");
        Assert.assertTrue(combined.contains("东北话"));
        Assert.assertTrue(combined.contains("放轻放缓语速"));
        Assert.assertTrue(BailianTtsClient.weightedInstructionUnits(combined) <= BailianTtsClient.MAX_INSTRUCTION_UNITS);
        Assert.assertEquals("仅场景提示", BailianTtsClient.combineInstructions("", "仅场景提示"));
    }
}
