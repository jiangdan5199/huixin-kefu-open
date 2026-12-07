package com.huixin.outbound.ui.common;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PageSliceHelperTest {

    @Test
    public void clampPageStaysWithinValidBounds() {
        assertEquals(1, PageSliceHelper.clampPage(0, 0, 10));
        assertEquals(1, PageSliceHelper.clampPage(5, 0, 10));
        assertEquals(2, PageSliceHelper.clampPage(9, 15, 10));
        assertEquals(2, PageSliceHelper.clampPage(2, 20, 10));
    }

    @Test
    public void sliceReturnsExpectedWindowAndHandlesEmpty() {
        assertTrue(PageSliceHelper.slice(Collections.emptyList(), 1, 10).isEmpty());
        List<Integer> source = Arrays.asList(1, 2, 3, 4, 5);
        assertEquals(Arrays.asList(1, 2), PageSliceHelper.slice(source, 1, 2));
        assertEquals(Arrays.asList(3, 4), PageSliceHelper.slice(source, 2, 2));
        assertEquals(Collections.singletonList(5), PageSliceHelper.slice(source, 10, 2));
    }
}
