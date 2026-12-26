package com.huixin.outbound.ui.kb;

import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.util.DocTextExtractor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 知识库切片构造：统一文本切分、关键词提取、预览截断与文件类型推断。
 *
 * <p>所有方法均为纯计算，调用方必须自行放到 {@code AppExecutors.io()} 上执行。
 */
public final class KbChunkFactory {

    /** 单片最大字符数。 */
    public static final int MAX_CHARS = 300;
    /** 相邻切片重叠字符数。 */
    public static final int OVERLAP_CHARS = 40;
    /** 单片关键词上限。 */
    public static final int MAX_KEYWORDS = 12;
    /** 列表卡片与详情页展示的正文预览长度。 */
    public static final int PREVIEW_CHARS = 200;

    private KbChunkFactory() {
    }

    /** 按句末标点切分长文本。 */
    public static List<String> splitText(String text) {
        return DocTextExtractor.chunk(text, MAX_CHARS, OVERLAP_CHARS);
    }

    /**
     * FAQ 切分：先按空行拆成 Q/A 块，超长块再按句切分，保证一条问答对应一个切片。
     */
    public static List<String> splitFaq(String text) {
        List<String> blocks = new ArrayList<>();
        if (text == null) {
            return blocks;
        }
        String normalized = text.replace("\r\n", "\n").trim();
        if (normalized.isEmpty()) {
            return blocks;
        }
        for (String raw : normalized.split("\\n\\s*\\n+")) {
            String block = raw.trim();
            if (block.isEmpty()) {
                continue;
            }
            if (block.length() <= MAX_CHARS) {
                blocks.add(block);
            } else {
                blocks.addAll(DocTextExtractor.chunk(block, MAX_CHARS, OVERLAP_CHARS));
            }
        }
        if (blocks.isEmpty()) {
            blocks.addAll(splitText(normalized));
        }
        return blocks;
    }

    /** 由切分文本构造切片实体（自动编号并提取关键词）。 */
    public static List<KnowledgeChunkEntity> build(List<String> texts) {
        List<KnowledgeChunkEntity> chunks = new ArrayList<>();
        if (texts == null) {
            return chunks;
        }
        int index = 0;
        for (String text : texts) {
            if (text == null || text.trim().isEmpty()) {
                continue;
            }
            KnowledgeChunkEntity chunk = new KnowledgeChunkEntity();
            chunk.chunkIndex = index++;
            chunk.chunkText = text.trim();
            chunk.keywords = DocTextExtractor.keywordsOf(chunk.chunkText, MAX_KEYWORDS);
            chunks.add(chunk);
        }
        return chunks;
    }

    /** 将切片列表还原为编辑文本框原文，自动去除非 FAQ 切片拼接时产生的 40 字 overlap 重叠片段。 */
    public static String joinChunksForEditing(List<KnowledgeChunkEntity> chunks, boolean isFaq) {
        if (chunks == null || chunks.isEmpty()) {
            return "";
        }
        if (isFaq) {
            StringBuilder builder = new StringBuilder();
            for (KnowledgeChunkEntity chunk : chunks) {
                if (chunk == null || chunk.chunkText == null || chunk.chunkText.trim().isEmpty()) {
                    continue;
                }
                if (builder.length() > 0) {
                    builder.append("\n\n");
                }
                builder.append(chunk.chunkText.trim());
            }
            return builder.toString();
        }
        StringBuilder merged = new StringBuilder();
        for (KnowledgeChunkEntity chunk : chunks) {
            if (chunk == null || chunk.chunkText == null) {
                continue;
            }
            String piece = chunk.chunkText.trim();
            if (piece.isEmpty()) {
                continue;
            }
            if (merged.length() == 0) {
                merged.append(piece);
                continue;
            }
            int maxOverlap = Math.min(OVERLAP_CHARS + 20, Math.min(merged.length(), piece.length()));
            int overlap = 0;
            for (int len = maxOverlap; len >= 6; len--) {
                if (merged.substring(merged.length() - len).equals(piece.substring(0, len))) {
                    overlap = len;
                    break;
                }
            }
            String appendPart = overlap > 0 ? piece.substring(overlap) : ("\n\n" + piece);
            merged.append(appendPart);
        }
        return merged.toString();
    }

    /** 正文预览：取前 200 个字符。 */
    public static String previewOf(String text) {
        if (text == null) {
            return "";
        }
        String normalized = text.trim();
        return normalized.length() > PREVIEW_CHARS ? normalized.substring(0, PREVIEW_CHARS) : normalized;
    }

    /** 由文件扩展名推断文档类型：PDF / WORD / CSV / TXT / MD。 */
    public static String docTypeOf(String fileName) {
        String extension = extensionOf(fileName);
        switch (extension) {
            case "pdf":
                return "PDF";
            case "doc":
            case "docx":
                return "WORD";
            case "csv":
                return "CSV";
            case "md":
            case "markdown":
                return "MD";
            default:
                return "TXT";
        }
    }

    /** 去掉扩展名的文档标题。 */
    public static String titleOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        String name = fileName.trim();
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            return name.substring(0, dot);
        }
        return name;
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        String name = fileName.trim();
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot >= name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.CHINA);
    }
}
