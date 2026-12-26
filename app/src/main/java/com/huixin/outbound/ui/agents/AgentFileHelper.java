package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.net.Uri;

import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.CsvCharsetParser;
import com.huixin.outbound.util.Logger;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 智能体表单的文件类操作：头像图片拷贝到应用私有目录、系统提示词模板读取。
 * 所有 IO 均在 {@link AppExecutors#io()} 执行，结果切回主线程。
 */
final class AgentFileHelper {

    private static final String TAG = "AgentFile";
    private static final String PROMPT_ASSET = "prompts/system_prompt_main.txt";
    private static final String AVATAR_DIR = "avatars";

    interface OnAvatarImportedListener {
        /** @param avatarUri 拷贝后的本地文件 URI */
        void onImported(String avatarUri);

        void onFailed();
    }

    interface OnPromptLoadedListener {
        void onLoaded(String prompt);
    }

    private AgentFileHelper() {
    }

    /** 把 SAF 选中的图片拷贝到 getExternalFilesDir("avatars") 并返回文件 URI。 */
    static void importAvatar(Context context, Uri uri, OnAvatarImportedListener listener) {
        Context app = context.getApplicationContext();
        AppExecutors.io().execute(() -> {
            File dir = app.getExternalFilesDir(AVATAR_DIR);
            if (dir == null) {
                dir = new File(app.getFilesDir(), AVATAR_DIR);
            }
            if (!dir.exists() && !dir.mkdirs()) {
                AppExecutors.runOnMain(listener::onFailed);
                return;
            }
            File target = new File(dir, "agent_" + System.currentTimeMillis() + extensionOf(app, uri));
            try (InputStream input = app.getContentResolver().openInputStream(uri);
                 OutputStream output = new FileOutputStream(target)) {
                if (input == null) {
                    throw new IOException("无法读取所选图片");
                }
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
            } catch (IOException | SecurityException error) {
                Logger.w(TAG, "头像导入失败", error);
                AppExecutors.runOnMain(listener::onFailed);
                return;
            }
            String fileUri = Uri.fromFile(target).toString();
            AppExecutors.runOnMain(() -> listener.onImported(fileUri));
        });
    }

    /** 读取内置系统提示词模板；读取失败时回调空串。 */
    static void loadPromptTemplate(Context context, OnPromptLoadedListener listener) {
        Context app = context.getApplicationContext();
        AppExecutors.io().execute(() -> {
            String prompt = "";
            try (InputStream input = app.getAssets().open(PROMPT_ASSET)) {
                prompt = new String(CsvCharsetParser.readAll(input), StandardCharsets.UTF_8).trim();
            } catch (IOException error) {
                Logger.w(TAG, "读取系统提示词模板失败", error);
            }
            String result = prompt;
            AppExecutors.runOnMain(() -> listener.onLoaded(result));
        });
    }

    private static String extensionOf(Context context, Uri uri) {
        String type = context.getContentResolver().getType(uri);
        if (type == null) {
            return ".jpg";
        }
        if (type.contains("png")) {
            return ".png";
        }
        if (type.contains("webp")) {
            return ".webp";
        }
        return ".jpg";
    }

    /** 若旧头像为本应用拷贝生成的本地自定义图片且无其他智能体引用，则从磁盘清理。 */
    static void deleteAvatarIfOwnedAndUnused(Context context, String avatarUri,
                                             java.util.List<com.huixin.outbound.data.db.entity.AgentEntity> agents,
                                             long excludedAgentId) {
        if (context == null || avatarUri == null || !avatarUri.startsWith("file://")) {
            return;
        }
        if (agents != null) {
            for (com.huixin.outbound.data.db.entity.AgentEntity other : agents) {
                if (other != null && other.id != excludedAgentId && avatarUri.equals(other.avatarUri)) {
                    return;
                }
            }
        }
        try {
            File target = new File(Uri.parse(avatarUri).getPath());
            if (!target.isFile()) {
                return;
            }
            Context app = context.getApplicationContext();
            File extDir = app.getExternalFilesDir(AVATAR_DIR);
            File intDir = new File(app.getFilesDir(), AVATAR_DIR);
            File parent = target.getParentFile();
            if (parent != null && (parent.equals(extDir) || parent.equals(intDir))) {
                if (!target.delete()) {
                    Logger.w(TAG, "删除孤儿头像文件失败: " + target.getAbsolutePath());
                }
            }
        } catch (Throwable error) {
            Logger.w(TAG, "清理头像文件异常", error);
        }
    }
}
