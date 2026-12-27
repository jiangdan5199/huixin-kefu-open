package com.huixin.outbound.ui.settings;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.core.content.ContextCompat;

import com.bumptech.glide.Glide;
import com.huixin.outbound.R;
import com.huixin.outbound.ui.common.WindowInsetsHelper;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 「个人资料与默认头像」子页：头像上传（SAF 拷贝到应用私有目录）、默认头像选择与姓名/团队保存。
 */
final class SettingsProfilePage implements SettingsSubPageFragment.Page {

    private static final String TAG = "SettingsProfile";
    private static final int COPY_BUFFER_SIZE = 8 * 1024;
    private static final String[] AVATAR_OPTIONS = {
            "avatar_lin_yue",
            "avatar_chen_an",
            "avatar_zhou_qing",
            "avatar_xiao_xin",
            "avatar_default_blue",
            "avatar_default_green",
            "avatar_default_orange"
    };

    private final SettingsSubPageFragment host;

    private ImageView avatarView;
    private LinearLayout avatarBar;
    private EditText nameInput;
    private EditText roleInput;
    private boolean fieldsBound;

    SettingsProfilePage(SettingsSubPageFragment host) {
        this.host = host;
    }

    @Override
    public View createView(LayoutInflater inflater, ViewGroup parent) {
        View root = inflater.inflate(R.layout.set_sub_profile, parent, false);
        if (root instanceof ViewGroup) {
            WindowInsetsHelper.applyScrollBottomInset((ViewGroup) root);
        } else {
            WindowInsetsHelper.applyBottomInset(root);
        }
        Context context = host.requireContext();

        avatarView = root.findViewById(R.id.setProfileAvatar);
        avatarBar = root.findViewById(R.id.setProfileAvatarBar);
        nameInput = root.findViewById(R.id.setProfileName);
        roleInput = root.findViewById(R.id.setProfileRole);

        root.findViewById(R.id.setProfilePick).setOnClickListener(v -> host.pickAvatar());
        root.findViewById(R.id.setProfileReset).setOnClickListener(v -> {
            SecurePrefsManager.get(context).setProfileAvatar("");
            host.showToast("已恢复默认头像");
            refresh();
        });
        root.findViewById(R.id.setProfileSave).setOnClickListener(v -> {
            saveProfile(context);
            host.showToast("资料已保存");
        });

        buildAvatarBar(context);
        refresh();
        return root;
    }

    @Override
    public void refresh() {
        if (avatarView == null || !host.isAdded()) {
            return;
        }
        Context context = host.requireContext();
        SecurePrefsManager prefs = SecurePrefsManager.get(context);
        loadAvatar(avatarView, prefs.getProfileAvatar());
        updateAvatarSelection(prefs.getProfileAvatar());
        if (!fieldsBound) {
            fieldsBound = true;
            nameInput.setText(prefs.getProfileName());
            roleInput.setText(prefs.getProfileRole());
        }
    }

    @Override
    public void flush() {
        if (nameInput == null || !host.isAdded()) {
            return;
        }
        saveProfile(host.requireContext());
    }

    private void saveProfile(Context context) {
        SecurePrefsManager prefs = SecurePrefsManager.get(context);
        prefs.setProfileName(nameInput.getText().toString().trim());
        prefs.setProfileRole(roleInput.getText().toString().trim());
    }

    // ---------------- 头像 ----------------

    private void buildAvatarBar(Context context) {
        avatarBar.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(context);
        for (String option : AVATAR_OPTIONS) {
            View item = inflater.inflate(R.layout.set_item_avatar_option, avatarBar, false);
            ImageView image = item.findViewById(R.id.setAvatarOptionImage);
            int resId = resolveDrawable(context, option);
            if (resId != 0) {
                Glide.with(host).load(resId).placeholder(R.drawable.ic_avatar_placeholder)
                        .circleCrop().into(image);
            } else {
                image.setImageResource(R.drawable.ic_avatar_placeholder);
            }
            item.setTag(option);
            item.setOnClickListener(v -> {
                SecurePrefsManager.get(context).setProfileAvatar(option);
                host.showToast("已切换默认头像");
                refresh();
            });
            avatarBar.addView(item);
        }
    }

    private void updateAvatarSelection(String current) {
        String value = current == null ? "" : current;
        for (int index = 0; index < avatarBar.getChildCount(); index++) {
            View item = avatarBar.getChildAt(index);
            boolean selected = value.equals(item.getTag());
            GradientDrawable ring = new GradientDrawable();
            ring.setShape(GradientDrawable.OVAL);
            ring.setColor(Color.TRANSPARENT);
            if (selected) {
                ring.setStroke(dp(2), ContextCompat.getColor(host.requireContext(), R.color.brand_primary));
            }
            item.setBackground(ring);
        }
    }

    private void loadAvatar(ImageView view, String value) {
        if (value == null || value.isEmpty()) {
            view.setImageResource(R.drawable.ic_avatar_placeholder);
            return;
        }
        if (value.startsWith("content:") || value.startsWith("file:") || value.startsWith("http")) {
            Glide.with(host).load(value).placeholder(R.drawable.ic_avatar_placeholder)
                    .error(R.drawable.ic_avatar_placeholder).circleCrop().into(view);
            return;
        }
        int resId = resolveDrawable(host.requireContext(), value);
        if (resId != 0) {
            Glide.with(host).load(resId).placeholder(R.drawable.ic_avatar_placeholder)
                    .circleCrop().into(view);
        } else {
            view.setImageResource(R.drawable.ic_avatar_placeholder);
        }
    }

    private static int resolveDrawable(Context context, String name) {
        return context.getResources().getIdentifier(name, "drawable", context.getPackageName());
    }

    /** SAF 选图后拷贝到应用私有外部目录，避免长期持有外部内容授权。 */
    void onAvatarPicked(Uri uri) {
        final Context context = host.requireContext();
        host.showToast("正在保存头像…");
        AppExecutors.io().execute(() -> {
            try {
                File dir = context.getExternalFilesDir("avatars");
                if (dir == null) {
                    dir = new File(context.getFilesDir(), "avatars");
                }
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("无法创建头像目录");
                }
                File target = new File(dir, "avatar_" + System.currentTimeMillis() + ".jpg");
                try (InputStream in = context.getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(target)) {
                    if (in == null) {
                        throw new IOException("无法读取所选图片");
                    }
                    byte[] buffer = new byte[COPY_BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                }
                SecurePrefsManager prefs = SecurePrefsManager.get(context);
                String previousAvatar = prefs.getProfileAvatar();
                prefs.setProfileAvatar(Uri.fromFile(target).toString());
                cleanupOldAvatar(context, previousAvatar, target);
                Logger.i(TAG, "avatar copied, bytes=" + target.length());
                AppExecutors.runOnMain(() -> {
                    host.showToast("头像已更新");
                    refresh();
                });
            } catch (Throwable error) {
                Logger.w(TAG, "头像保存失败", error);
                AppExecutors.runOnMain(() -> host.showError(error));
            }
        });
    }

    private static void cleanupOldAvatar(Context context, String previousUri, File currentFile) {
        if (previousUri == null || !previousUri.startsWith("file:")) {
            return;
        }
        try {
            String path = Uri.parse(previousUri).getPath();
            if (path == null || path.isEmpty()) {
                return;
            }
            File oldFile = new File(path);
            if (oldFile.equals(currentFile) || !oldFile.exists()) {
                return;
            }
            File extDir = context.getExternalFilesDir("avatars");
            File intDir = new File(context.getFilesDir(), "avatars");
            File parent = oldFile.getParentFile();
            if (parent != null && (parent.equals(extDir) || parent.equals(intDir))) {
                //noinspection ResultOfMethodCallIgnored
                oldFile.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                host.getResources().getDisplayMetrics()));
    }
}
