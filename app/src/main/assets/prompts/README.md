# assets/prompts

AI 相关的全部可配置文案与规则。**所有业务话术、指令与词典都在这里，代码中不硬编码。**

| 文件 | 用途 | 渲染方 |
| --- | --- | --- |
| `system_prompt_main.txt` | 实时外呼主控 System Prompt（含阶段、槽位、知识库、耳语变量） | `StageIntentOrchestrator` |
| `persona_patch.txt` | 拟人化表达补丁（追加到主控 Prompt 末尾） | `StageIntentOrchestrator` |
| `intent_classifier.txt` | 全局意图分类器 Prompt（严格 JSON 输出） | `StageIntentOrchestrator` |
| `post_call_intent.txt` | 挂断后 4 维意向分析与纪要（强 Schema JSON） | `PostCallIntentAnalyzer` |
| `filler_lines.txt` | 无首包垫场话术（每行一句，# 为注释） | `BailianDuplexVoiceEngine` |
| `backchannel_words.txt` | 客户附和词 / 语气词表（软打断豁免，每行一个词） | `BailianDuplexVoiceEngine` |
| `system_intents.json` | 内置系统意图（结束通话）与每轮动态指令文案（含静默阶梯 `silenceFollowUp1/2/3`） | `AiRuntimeConfig` |
| `slot_extractors.json` | 通话中槽位抽取规则（城市词典、各类正则） | `SlotExtractor` |

## 占位符约定

- `{{variable}}`：由代码在渲染时替换，未提供的变量替换为空串。
- 主控 Prompt 变量：`ai_persona_name`、`customer_role`、`customer_name`、`scenario`、`stage_name`、
  `stage_index`、`stage_total`、`stage_prompt`、`target_slots`、`collected_slots`、`advance_condition`、
  `rag_chunks_or_none`、`whisper_instruction_or_none`。
- 分类器变量：`enabled_intents_json`、`user_text`。
- 质检变量：`full_transcript`。

## 修改注意事项（已实测）

1. **不要让模型输出方括号标签**（如 `[excited]`）：语音合成会把标签内容朗读出来。清洗器会兜底剔除。
2. **不要输出 Markdown 符号**：会被 TTS 读出或产生异常停顿。
3. 分类器必须只输出 JSON；新增意图时同步更新 `actionType` 取值
   （`RETURN_STAGE` / `JUMP_STAGE` / `CALLBACK_HANGUP` / `REJECT_HANGUP` / `END_CALL`）。
4. 垫场话术保持一行一句、不要包含标点以外的特殊符号。
