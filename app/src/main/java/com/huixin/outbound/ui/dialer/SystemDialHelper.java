package com.huixin.outbound.ui.dialer;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

import androidx.core.content.ContextCompat;

import com.huixin.outbound.util.Logger;

/**
 * 系统直拨：HFP 未连接时手动拨号的降级路径，用本机 SIM 卡直接拨出。
 *
 * <p>已授予「拨打电话」权限时直接拨出（{@code ACTION_CALL}）；未授予时打开系统拨号盘并预填号码
 * （{@code ACTION_DIAL}，无需权限），由用户点一下呼叫。
 *
 * <p>系统直拨不经过本应用的通话链路，因此<b>不会产生录音、转写、AI 纪要与意向分析</b>，也不写通话档案。
 */
public final class SystemDialHelper {

    private static final String TAG = "SystemDial";

    private SystemDialHelper() {
    }

    /**
     * 发起系统直拨。
     *
     * @return 实际走的方式：{@link #ONE_TAP} 直接拨出、{@link #DIAL_PAD} 打开拨号盘、{@link #FAILED} 无法拨出
     */
    public static int placeCall(Context context, String phone) {
        if (context == null || phone == null || phone.trim().isEmpty()) {
            return FAILED;
        }
        Uri uri = Uri.fromParts("tel", phone.trim(), null);
        boolean granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE)
                == PackageManager.PERMISSION_GRANTED;
        Intent intent = new Intent(granted ? Intent.ACTION_CALL : Intent.ACTION_DIAL, uri);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            return granted ? ONE_TAP : DIAL_PAD;
        } catch (Exception error) {
            Logger.w(TAG, "system dial failed, fallback to dial pad", error);
            if (granted) {
                try {
                    Intent fallback = new Intent(Intent.ACTION_DIAL, uri);
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(fallback);
                    return DIAL_PAD;
                } catch (Exception fallbackError) {
                    Logger.e(TAG, "system dial pad failed", fallbackError);
                }
            }
            return FAILED;
        }
    }

    /** 已授权，直接拨出。 */
    public static final int ONE_TAP = 1;
    /** 未授权，打开系统拨号盘并预填号码。 */
    public static final int DIAL_PAD = 2;
    /** 无法拨出（无 SIM / 无拨号应用等）。 */
    public static final int FAILED = 0;
}
