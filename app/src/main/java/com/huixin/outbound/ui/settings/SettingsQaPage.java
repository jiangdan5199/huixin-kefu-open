package com.huixin.outbound.ui.settings;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.huixin.outbound.R;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.util.PhoneUtil;

/**
 * 「通话质检与隐私偏好」子页：敏感词预警、静默超时处理、录音与纪要开关、手机号脱敏与隐私说明。
 */
final class SettingsQaPage implements SettingsSubPageFragment.Page {

    private static final int DEFAULT_SILENCE_SEC = 20;

    private final SettingsSubPageFragment host;

    private MaterialSwitch alertSwitch;
    private MaterialSwitch vibrateSwitch;
    private MaterialSwitch silenceSwitch;
    private EditText silenceSecInput;
    private MaterialSwitch autoRecordSwitch;
    private MaterialSwitch autoSummarySwitch;
    private MaterialSwitch phoneMaskSwitch;
    private boolean refreshing;

    SettingsQaPage(SettingsSubPageFragment host) {
        this.host = host;
    }

    @Override
    public View createView(LayoutInflater inflater, ViewGroup parent) {
        View root = inflater.inflate(R.layout.set_sub_qa, parent, false);
        Context context = host.requireContext();
        SecurePrefsManager prefs = SecurePrefsManager.get(context);

        alertSwitch = root.findViewById(R.id.setQaAlert);
        vibrateSwitch = root.findViewById(R.id.setQaVibrate);
        silenceSwitch = root.findViewById(R.id.setQaSilence);
        silenceSecInput = root.findViewById(R.id.setQaSilenceSec);
        autoRecordSwitch = root.findViewById(R.id.setQaAutoRecord);
        autoSummarySwitch = root.findViewById(R.id.setQaAutoSummary);
        phoneMaskSwitch = root.findViewById(R.id.setQaPhoneMask);

        TextView recordPath = root.findViewById(R.id.setQaRecordPath);
        recordPath.setText("录音存放于应用私有目录 Android/data/" + context.getPackageName()
                + "/files/recordings，仅本应用可读写，卸载应用后自动清除。");

        alertSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (refreshing) {
                return;
            }
            prefs.setSensitiveWordAlertEnabled(isChecked);
            syncVibrateEnabled(isChecked);
        });
        vibrateSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (refreshing) {
                return;
            }
            prefs.setVibrateOnSensitiveWord(isChecked);
        });
        silenceSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (refreshing) {
                return;
            }
            if (isChecked) {
                int sec = Math.max(3, Math.min(120, parseSilenceSec()));
                if (parseSilenceSec() < 3) {
                    sec = DEFAULT_SILENCE_SEC;
                }
                silenceSecInput.setText(String.valueOf(sec));
                silenceSecInput.setEnabled(true);
                prefs.setSilenceCheckSec(sec);
            } else {
                silenceSecInput.setText("0");
                silenceSecInput.setEnabled(false);
                prefs.setSilenceCheckSec(0);
            }
        });
        silenceSecInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus && !refreshing) {
                commitSilenceSec(prefs);
            }
        });
        silenceSecInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                commitSilenceSec(prefs);
                v.clearFocus();
                return true;
            }
            return false;
        });
        autoRecordSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (refreshing) {
                return;
            }
            prefs.setAutoSaveRecordingEnabled(isChecked);
        });
        autoSummarySwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (refreshing) {
                return;
            }
            prefs.setAutoGenerateSummaryEnabled(isChecked);
        });
        phoneMaskSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (refreshing) {
                return;
            }
            prefs.setPhoneMaskEnabled(isChecked);
            PhoneUtil.setMaskEnabled(isChecked);
        });

        if (root instanceof ViewGroup) {
            com.huixin.outbound.ui.common.WindowInsetsHelper.applyScrollBottomInset((ViewGroup) root);
        } else {
            com.huixin.outbound.ui.common.WindowInsetsHelper.applyBottomInset(root);
        }
        refresh();
        return root;
    }

    @Override
    public void refresh() {
        if (alertSwitch == null || !host.isAdded()) {
            return;
        }
        SecurePrefsManager prefs = SecurePrefsManager.get(host.requireContext());
        refreshing = true;
        try {
            boolean alertOn = prefs.isSensitiveWordAlertEnabled();
            alertSwitch.setChecked(alertOn);
            vibrateSwitch.setChecked(prefs.isVibrateOnSensitiveWord());
            syncVibrateEnabled(alertOn);
            int silenceSec = prefs.getSilenceCheckSec();
            silenceSecInput.setText(String.valueOf(silenceSec));
            silenceSwitch.setChecked(silenceSec > 0);
            silenceSecInput.setEnabled(silenceSec > 0);
            autoRecordSwitch.setChecked(prefs.isAutoSaveRecordingEnabled());
            autoSummarySwitch.setChecked(prefs.isAutoGenerateSummaryEnabled());
            phoneMaskSwitch.setChecked(prefs.isPhoneMaskEnabled());
        } finally {
            refreshing = false;
        }
    }

    @Override
    public void flush() {
        if (alertSwitch == null || !host.isAdded()) {
            return;
        }
        SecurePrefsManager prefs = SecurePrefsManager.get(host.requireContext());
        prefs.setSensitiveWordAlertEnabled(alertSwitch.isChecked());
        prefs.setVibrateOnSensitiveWord(vibrateSwitch.isChecked());
        commitSilenceSec(prefs);
        prefs.setAutoSaveRecordingEnabled(autoRecordSwitch.isChecked());
        prefs.setAutoGenerateSummaryEnabled(autoSummarySwitch.isChecked());
        prefs.setPhoneMaskEnabled(phoneMaskSwitch.isChecked());
        PhoneUtil.setMaskEnabled(phoneMaskSwitch.isChecked());
    }

    private void syncVibrateEnabled(boolean alertEnabled) {
        vibrateSwitch.setEnabled(alertEnabled);
        vibrateSwitch.setAlpha(alertEnabled ? 1f : 0.45f);
    }

    private void commitSilenceSec(SecurePrefsManager prefs) {
        if (!silenceSwitch.isChecked()) {
            prefs.setSilenceCheckSec(0);
            return;
        }
        int parsed = parseSilenceSec();
        int clamped = Math.max(3, Math.min(120, parsed > 0 ? parsed : prefs.getSilenceCheckSec()));
        if (clamped != parsed) {
            silenceSecInput.setText(String.valueOf(clamped));
        }
        prefs.setSilenceCheckSec(clamped);
    }

    private int parseSilenceSec() {
        try {
            return Integer.parseInt(silenceSecInput.getText().toString().trim());
        } catch (Exception error) {
            return 0;
        }
    }
}
