package com.huixin.outbound.ui.settings;

import android.widget.EditText;

/**
 * 数字输入框与配置项绑定：失焦、回车或页面离开时校验并写入，非法输入回退为已保存值。
 */
final class NumberPrefField {

    /** 读取当前已保存值。 */
    interface Reader {
        int read();
    }

    /** 写入新值。 */
    interface Saver {
        void save(int value);
    }

    private NumberPrefField() {
    }

    /**
     * @return 提交动作，供页面离开时统一调用
     */
    static Runnable bind(EditText input, int min, int max, Reader reader, Saver saver) {
        Runnable commit = () -> commit(input, min, max, reader, saver);
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                commit.run();
            }
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            commit.run();
            return false;
        });
        return commit;
    }

    private static void commit(EditText input, int min, int max, Reader reader, Saver saver) {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) {
            input.setText(String.valueOf(reader.read()));
            input.setError(null);
            return;
        }
        try {
            int value = Integer.parseInt(text);
            if (value < min || value > max) {
                input.setError("范围 " + min + "-" + max);
                input.setText(String.valueOf(reader.read()));
                return;
            }
            input.setError(null);
            saver.save(value);
        } catch (NumberFormatException error) {
            input.setError("请输入整数");
            input.setText(String.valueOf(reader.read()));
        }
    }
}
