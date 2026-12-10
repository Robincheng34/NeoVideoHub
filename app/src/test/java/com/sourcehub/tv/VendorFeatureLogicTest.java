package com.sourcehub.tv;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 厂商能力逻辑测试。
 *
 * @author AI-Generated
 */
public class VendorFeatureLogicTest {
    @Test
    public void isOn_acceptsEnabledValues() {
        assertTrue(VendorFeatureLogic.isOn("1"));
        assertTrue(VendorFeatureLogic.isOn(" TRUE "));
        assertTrue(VendorFeatureLogic.isOn("on"));
        assertTrue(VendorFeatureLogic.isOn("yes"));
        assertFalse(VendorFeatureLogic.isOn("0"));
        assertFalse(VendorFeatureLogic.isOn(null));
    }

    @Test
    public void isAnyOn_checksAllValues() {
        assertFalse(VendorFeatureLogic.isAnyOn("0", "", null));
        assertTrue(VendorFeatureLogic.isAnyOn("0", "1", null));
        assertFalse(VendorFeatureLogic.isAnyOn((String[]) null));
    }

    @Test
    public void join_skipsEmptyParts() {
        assertEquals("MEMC / eARC", VendorFeatureLogic.join("MEMC", "", null, "  eARC "));
        assertEquals("", VendorFeatureLogic.join(null, " "));
        assertEquals("", VendorFeatureLogic.join((String[]) null));
    }
}
