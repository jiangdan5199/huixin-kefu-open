package com.huixin.outbound.service.ai;

import android.content.Context;

import com.google.gson.annotations.SerializedName;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 本地知识库同义词与上下文追问扩展：缓解口语同义表达与 ASR 同音偏差造成的空召回。
 */
public final class RagSynonymExpander {

    private static final String TAG = "RagSynonym";
    private static final String ASSET = "prompts/rag_synonyms.json";
    private static final int MAX_SYNONYM_ADDITIONS = 6;

    private static final class Config {
        @SerializedName("synonymGroups")
        List<List<String>> synonymGroups;
        @SerializedName("factualPolicyKeywords")
        List<String> factualPolicyKeywords;
        @SerializedName("followUpCues")
        List<String> followUpCues;

        Config() {
        }
    }

    private final List<List<String>> synonymGroups;
    private final List<String> factualKeywords;
    private final List<String> followUpCues;

    private RagSynonymExpander(List<List<String>> synonymGroups,
                               List<String> factualKeywords,
                               List<String> followUpCues) {
        this.synonymGroups = synonymGroups;
        this.factualKeywords = factualKeywords;
        this.followUpCues = followUpCues;
    }

    public static RagSynonymExpander fromContext(Context context) {
        if (context == null) {
            return fromJson("{}");
        }
        try (InputStream in = context.getApplicationContext().getAssets().open(ASSET);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return fromJson(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception error) {
            Logger.w(TAG, "load " + ASSET + " failed", error);
            return fromJson("{}");
        }
    }

    public static RagSynonymExpander fromJson(String json) {
        List<List<String>> groups = new ArrayList<>();
        List<String> factual = Collections.emptyList();
        List<String> cues = Collections.emptyList();
        try {
            Config cfg = JsonUtil.get().fromJson(
                    json == null || json.trim().isEmpty() ? "{}" : json, Config.class);
            if (cfg != null) {
                if (cfg.synonymGroups != null) {
                    for (List<String> rawGroup : cfg.synonymGroups) {
                        List<String> clean = cleanList(rawGroup);
                        if (clean.size() >= 2) {
                            groups.add(clean);
                        }
                    }
                }
                factual = cleanList(cfg.factualPolicyKeywords);
                cues = cleanList(cfg.followUpCues);
            }
        } catch (Exception error) {
            Logger.w(TAG, "parse rag synonyms failed", error);
        }
        return new RagSynonymExpander(groups, factual, cues);
    }

    /** 扩展同义词并在短追问场景结合上一句 AI 发言补全主题词。 */
    public String expandQuery(String userQuery, String lastAiSentence) {
        String cleanUser = userQuery == null ? "" : userQuery.trim();
        if (cleanUser.isEmpty()) {
            return "";
        }
        StringBuilder expanded = new StringBuilder(cleanUser);
        String lower = cleanUser.toLowerCase(Locale.CHINA);
        Set<String> additions = new LinkedHashSet<>();

        for (List<String> group : synonymGroups) {
            boolean hit = false;
            for (String word : group) {
                if (lower.contains(word.toLowerCase(Locale.CHINA))) {
                    hit = true;
                    break;
                }
            }
            if (hit) {
                for (String word : group) {
                    if (!lower.contains(word.toLowerCase(Locale.CHINA))) {
                        additions.add(word);
                        if (additions.size() >= MAX_SYNONYM_ADDITIONS) {
                            break;
                        }
                    }
                }
            }
            if (additions.size() >= MAX_SYNONYM_ADDITIONS) {
                break;
            }
        }

        if (needsFollowUpContext(cleanUser) && lastAiSentence != null && !lastAiSentence.trim().isEmpty()) {
            String aiLower = lastAiSentence.toLowerCase(Locale.CHINA);
            for (List<String> group : synonymGroups) {
                for (String word : group) {
                    if (aiLower.contains(word.toLowerCase(Locale.CHINA)) && additions.size() < MAX_SYNONYM_ADDITIONS + 3) {
                        additions.add(word);
                        break;
                    }
                }
            }
        }

        for (String extra : additions) {
            expanded.append(' ').append(extra);
        }
        return expanded.toString();
    }

    /** 判断客户发言是否在询问具体收费、折扣、补贴、合同等高幻觉风险事实。 */
    public boolean isFactualPolicyQuestion(String userQuery) {
        if (userQuery == null || userQuery.trim().isEmpty()) {
            return false;
        }
        String lower = userQuery.trim().toLowerCase(Locale.CHINA);
        for (String kw : factualKeywords) {
            if (lower.contains(kw.toLowerCase(Locale.CHINA))) {
                return true;
            }
        }
        return false;
    }

    private boolean needsFollowUpContext(String cleanUser) {
        if (cleanUser.length() <= 6) {
            return true;
        }
        for (String cue : followUpCues) {
            if (cleanUser.contains(cue)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> cleanList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>(raw.size());
        for (String item : raw) {
            if (item != null && !item.trim().isEmpty()) {
                list.add(item.trim());
            }
        }
        return list;
    }
}
