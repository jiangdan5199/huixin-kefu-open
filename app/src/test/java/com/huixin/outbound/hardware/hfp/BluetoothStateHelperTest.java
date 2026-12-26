package com.huixin.outbound.hardware.hfp;

import android.bluetooth.BluetoothAdapter;

import org.junit.Assert;
import org.junit.Test;

public class BluetoothStateHelperTest {

    @Test
    public void classifiesMissingAdapterAndPermissionFirst() {
        Assert.assertEquals(
                BluetoothStateHelper.Status.NO_ADAPTER,
                BluetoothStateHelper.classify(false, false, false, BluetoothAdapter.SCAN_MODE_NONE));
        Assert.assertEquals(
                BluetoothStateHelper.Status.PERMISSION_MISSING,
                BluetoothStateHelper.classify(true, false, true,
                        BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE));
    }

    @Test
    public void classifiesDisabledEnabledAndDiscoverableStates() {
        Assert.assertEquals(
                BluetoothStateHelper.Status.DISABLED,
                BluetoothStateHelper.classify(true, true, false,
                        BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE));
        Assert.assertEquals(
                BluetoothStateHelper.Status.ENABLED_NOT_DISCOVERABLE,
                BluetoothStateHelper.classify(true, true, true, BluetoothAdapter.SCAN_MODE_CONNECTABLE));
        Assert.assertEquals(
                BluetoothStateHelper.Status.ENABLED_NOT_DISCOVERABLE,
                BluetoothStateHelper.classify(true, true, true, BluetoothAdapter.SCAN_MODE_NONE));
        Assert.assertEquals(
                BluetoothStateHelper.Status.READY_DISCOVERABLE,
                BluetoothStateHelper.classify(true, true, true,
                        BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE));
    }
}
