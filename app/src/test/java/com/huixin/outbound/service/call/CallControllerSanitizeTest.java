package com.huixin.outbound.service.call;

import org.junit.Assert;
import org.junit.Test;

public class CallControllerSanitizeTest {

    @Test
    public void stripsAtCommandInjectionDelimiters() {
        Assert.assertEquals("", CallController.sanitizePhoneNumber(null));
        Assert.assertEquals("", CallController.sanitizePhoneNumber("   \r\n;  "));
        Assert.assertEquals("13800138000", CallController.sanitizePhoneNumber("13800138000;"));
        Assert.assertEquals("13800138000  AT+CHUP", CallController.sanitizePhoneNumber("13800138000\r\nAT+CHUP"));
        Assert.assertEquals("+8613800138000", CallController.sanitizePhoneNumber("  +8613800138000  "));
    }
}
