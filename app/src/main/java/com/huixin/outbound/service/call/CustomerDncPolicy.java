package com.huixin.outbound.service.call;

import com.huixin.outbound.data.db.entity.CustomerEntity;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 全局禁止外呼（DNC）策略：对明确拒绝联系、错号/非本人、投诉或标记无效号码的客户跨任务硬拦截。
 *
 * <p>恢复方法：操作员可在客户资料中把「跟进状态」改回常规跟进状态（如待跟进/待回访），保存时自动解除拦截。
 */
public final class CustomerDncPolicy {

    public static final String STATUS_DO_NOT_CALL = "拒绝联系";
    public static final String STATUS_WRONG_NUMBER = "错号/非本人";
    public static final String STATUS_INVALID_NUMBER = "无效号码";

    private static final Set<String> DNC_FOLLOW_STATUSES = new HashSet<>(Arrays.asList(
            STATUS_DO_NOT_CALL,
            STATUS_WRONG_NUMBER,
            STATUS_INVALID_NUMBER,
            "黑名单",
            "投诉拒访",
            "拒绝再次联系"
    ));

    private CustomerDncPolicy() {
    }

    /** 判断跟进状态文案是否属于禁止外呼语义。 */
    public static boolean isDncStatus(String followStatus) {
        if (followStatus == null) {
            return false;
        }
        String trimmed = followStatus.trim();
        return DNC_FOLLOW_STATUSES.contains(trimmed);
    }

    /** 判断客户当前是否应当禁止发起外呼（涵盖批量任务与手动拨号）。 */
    public static boolean isBlocked(CustomerEntity customer) {
        if (customer == null) {
            return false;
        }
        return customer.doNotCall || isDncStatus(customer.followStatus);
    }

    /** 若被拦截则返回面向操作员的可读拦截原因，未拦截返回空串。 */
    public static String blockReason(CustomerEntity customer) {
        if (!isBlocked(customer)) {
            return "";
        }
        String detail = customer.dncReason == null ? "" : customer.dncReason.trim();
        if (detail.isEmpty() && customer.followStatus != null) {
            detail = customer.followStatus.trim();
        }
        if (detail.isEmpty()) {
            detail = "禁止外呼";
        }
        return "禁止外呼（" + detail + "）：如需恢复请在客户详情修改跟进状态";
    }
}
