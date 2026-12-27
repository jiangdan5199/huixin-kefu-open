package com.huixin.outbound.service.call;

import android.content.Context;
import android.content.res.AssetManager;

import com.huixin.outbound.util.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 本地 DFA 敏感词实时检测（毫秒级、零网络开销）。
 *
 * <p>词库来自 assets/sensitive/words.txt，一行一个词，# 开头为注释。
 * 命中后由实况转写界面红色高亮并触发震动提醒，方便人工一键接管。
 */
public final class SensitiveWordFilter {

    private static final String TAG = "SensitiveWord";
    private static final String WORDS_ASSET = "sensitive/words.txt";

    /** 命中结果。 */
    public static final class Match {
        public final String word;
        public final int start;
        public final int end;

        Match(String word, int start, int end) {
            this.word = word;
            this.start = start;
            this.end = end;
        }
    }

    private static volatile SensitiveWordFilter instance;

    private volatile Node root = new Node();
    private final Object lock = new Object();
    private volatile boolean loaded;

    private SensitiveWordFilter() {
    }

    public static SensitiveWordFilter get() {
        if (instance == null) {
            synchronized (SensitiveWordFilter.class) {
                if (instance == null) {
                    instance = new SensitiveWordFilter();
                }
            }
        }
        return instance;
    }

    /** 异步加载词库（应用启动时调用一次）。 */
    public void loadAsync(Context context) {
        com.huixin.outbound.util.AppExecutors.io().execute(() -> load(context));
    }

    /** 同步加载词库。 */
    public void load(Context context) {
        if (loaded) {
            return;
        }
        synchronized (lock) {
            if (loaded) {
                return;
            }
            AssetManager assets = context.getApplicationContext().getAssets();
            List<String> words = new ArrayList<>();
            try (InputStream in = assets.open(WORDS_ASSET);
                 BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String word = line.trim();
                    if (word.isEmpty() || word.startsWith("#")) {
                        continue;
                    }
                    words.add(word);
                }
            } catch (IOException error) {
                Logger.e(TAG, "load sensitive words failed", error);
                return;
            }
            Node freshRoot = new Node();
            for (String word : words) {
                insert(freshRoot, word);
            }
            root = freshRoot;
            loaded = true;
            Logger.i(TAG, "sensitive words loaded: " + words.size());
        }
    }

    /** DFA 节点。 */
    private static final class Node {
        final Map<Character, Node> children = new HashMap<>();
        boolean end;
    }

    private static void insert(Node rootNode, String word) {
        Node current = rootNode;
        for (int i = 0; i < word.length(); i++) {
            char ch = word.charAt(i);
            Node next = current.children.get(ch);
            if (next == null) {
                next = new Node();
                current.children.put(ch, next);
            }
            current = next;
        }
        current.end = true;
    }

    /** 是否包含敏感词。 */
    public boolean contains(String text) {
        return !find(text).isEmpty();
    }

    /** 返回全部命中（按出现位置排序）。 */
    public List<Match> find(String text) {
        List<Match> matches = new ArrayList<>();
        if (text == null || text.isEmpty() || !loaded) {
            return matches;
        }
        for (int i = 0; i < text.length(); i++) {
            int length = matchLength(text, i);
            if (length > 0) {
                matches.add(new Match(text.substring(i, i + length), i, i + length));
                i += length - 1;
            }
        }
        return matches;
    }

    private int matchLength(String text, int start) {
        Node current = root;
        int matched = 0;
        int lastEndMatch = 0;
        for (int i = start; i < text.length(); i++) {
            Node next = current.children.get(text.charAt(i));
            if (next == null) {
                break;
            }
            current = next;
            matched++;
            if (current.end) {
                lastEndMatch = matched;
            }
        }
        return lastEndMatch;
    }

    /** 首个命中的敏感词（用于震动提醒与横幅）。 */
    public String firstMatch(String text) {
        List<Match> matches = find(text);
        return matches.isEmpty() ? null : matches.get(0).word;
    }

    public boolean isLoaded() {
        return loaded;
    }
}
