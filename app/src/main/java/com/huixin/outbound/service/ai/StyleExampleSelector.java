package com.huixin.outbound.service.ai;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 精选正例语感选择器：从 {@code assets/prompts/style_examples.txt} 按客户当前语句检索 1–2 条最贴近的话术示范，
 * 避免全量拼进 System Prompt 膨胀 token。
 */
final class StyleExampleSelector {

    private static final String ASSET_PATH = "prompts/style_examples.txt";

    static final class Pair {
        final String[] keywords;
        final String customer;
        final String goodReply;

        Pair(String[] keywords, String customer, String goodReply) {
            this.keywords = keywords;
            this.customer = customer;
            this.goodReply = goodReply;
        }
    }

    private static volatile List<Pair> cachedPairs;

    private StyleExampleSelector() {
    }

    static String selectForTurn(Context context, String userText) {
        return selectForTurn(context, userText, "慧欣顾问");
    }

    static String selectForTurn(Context context, String userText, String personaName) {
        List<Pair> pairs = loadPairs(context);
        if (pairs.isEmpty()) {
            return "";
        }
        String text = userText == null ? "" : userText.trim();
        String safePersona = personaName == null || personaName.trim().isEmpty()
                ? "慧欣顾问" : personaName.trim();
        List<Pair> picked = new ArrayList<>(2);
        for (Pair pair : pairs) {
            if (matchesAny(text, pair.keywords)) {
                picked.add(pair);
                if (picked.size() >= 1) {
                    break;
                }
            }
        }
        if (picked.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Pair p : picked) {
            sb.append("客户：").append(p.customer).append('\n')
                    .append("示范：").append(p.goodReply.replace("{{ai_persona_name}}", safePersona))
                    .append('\n');
        }
        return sb.toString().trim();
    }

    private static boolean matchesAny(String text, String[] keywords) {
        if (text.isEmpty() || keywords == null) {
            return false;
        }
        for (String kw : keywords) {
            String trimmedKw = kw == null ? "" : kw.trim();
            if (!trimmedKw.isEmpty() && text.contains(trimmedKw)) {
                return true;
            }
        }
        return false;
    }

    private static List<Pair> loadPairs(Context context) {
        List<Pair> existing = cachedPairs;
        if (existing != null) {
            return existing;
        }
        List<Pair> loaded = new ArrayList<>();
        if (context == null) {
            return loaded;
        }
        try (InputStream in = context.getApplicationContext().getAssets().open(ASSET_PATH);
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                String[] parts = trimmed.split("\\|");
                if (parts.length >= 3) {
                    String[] kws = parts[0].split("[,，]");
                    loaded.add(new Pair(kws, parts[1].trim(), parts[2].trim()));
                }
            }
            cachedPairs = loaded;
        } catch (Exception ignored) {
            return loaded;
        }
        return loaded;
    }
}
