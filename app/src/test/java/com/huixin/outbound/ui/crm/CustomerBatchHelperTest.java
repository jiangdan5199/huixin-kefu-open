package com.huixin.outbound.ui.crm;

import com.huixin.outbound.data.db.entity.CustomerEntity;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

public class CustomerBatchHelperTest {

    @Test
    public void parsesMixedTokensNumbersAndLandlines() {
        String text = "王总 13800138000 50万\n"
                + "张2,13900139000,上海\n"
                + "李四\t010-88886666\n"
                + "重复 13800138000\n";
        List<CustomerEntity> rows = CustomerBatchHelper.parseFreeText(text, "手动粘贴");
        Assert.assertEquals(3, rows.size());
        Assert.assertEquals("王总", rows.get(0).name);
        Assert.assertEquals("13800138000", rows.get(0).phone);
        Assert.assertEquals("张2", rows.get(1).name);
        Assert.assertEquals("13900139000", rows.get(1).phone);
        Assert.assertEquals("李四", rows.get(2).name);
    }
}
