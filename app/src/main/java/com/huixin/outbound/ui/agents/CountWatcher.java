package com.huixin.outbound.ui.agents;

import android.text.Editable;
import android.text.TextWatcher;
import android.widget.TextView;

/**
 * 多行输入框字数统计监听：输入完成后把字数刷新到计数器 TextView。
 */
final class CountWatcher implements TextWatcher {

    private final TextView counter;

    CountWatcher(TextView counter) {
        this.counter = counter;
    }

    @Override
    public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        // 字数统计无需前置处理
    }

    @Override
    public void onTextChanged(CharSequence s, int start, int before, int count) {
        // 字数统计在输入完成后刷新
    }

    @Override
    public void afterTextChanged(Editable editable) {
        counter.setText((editable == null ? 0 : editable.length()) + " 字");
    }
}
