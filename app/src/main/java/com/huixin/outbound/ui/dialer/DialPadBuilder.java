package com.huixin.outbound.ui.dialer;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;

import com.huixin.outbound.databinding.DialItemDialKeyBinding;

/**
 * 拨号键盘构建器：按 3 列排布 12 个按键，点击后回调对应字符。
 */
final class DialPadBuilder {

    private static final int COLUMNS = 3;

    private static final String[][] KEYS = {
            {"1", ""}, {"2", "ABC"}, {"3", "DEF"},
            {"4", "GHI"}, {"5", "JKL"}, {"6", "MNO"},
            {"7", "PQRS"}, {"8", "TUV"}, {"9", "WXYZ"},
            {"*", ""}, {"0", "+"}, {"#", ""}};

    interface OnDigitListener {
        void onDigit(String digit);
    }

    private DialPadBuilder() {
    }

    /** 清空并重建键盘。 */
    static void build(LinearLayout container, OnDigitListener listener) {
        if (container == null || listener == null) {
            return;
        }
        Context context = container.getContext();
        LayoutInflater inflater = LayoutInflater.from(context);
        container.removeAllViews();
        for (int row = 0; row * COLUMNS < KEYS.length; row++) {
            LinearLayout rowView = new LinearLayout(context);
            rowView.setOrientation(LinearLayout.HORIZONTAL);
            for (int column = 0; column < COLUMNS; column++) {
                int index = row * COLUMNS + column;
                if (index >= KEYS.length) {
                    break;
                }
                final String digit = KEYS[index][0];
                String letters = KEYS[index][1];
                DialItemDialKeyBinding key = DialItemDialKeyBinding.inflate(inflater, rowView, false);
                key.dialKeyDigit.setText(digit);
                key.dialKeyLetters.setText(letters);
                key.dialKeyLetters.setVisibility(letters.isEmpty() ? View.GONE : View.VISIBLE);
                key.dialKeyRoot.setOnClickListener(v -> listener.onDigit(digit));
                rowView.addView(key.getRoot());
            }
            container.addView(rowView);
        }
    }
}
