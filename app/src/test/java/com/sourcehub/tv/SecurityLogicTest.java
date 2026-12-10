package com.sourcehub.tv;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 安全校验纯逻辑单元测试。
 *
 * @author AI-Generated
 */
public class SecurityLogicTest {

    @Test
    public void normalizeFingerprint_handlesColonAndCase() {
        assertEquals("abc123",
                SecurityLogic.normalizeFingerprint("AB:C1:23"));
        assertEquals(SecurityLogic.RELEASE_CERT_SHA256,
                SecurityLogic.normalizeFingerprint(
                        "31:07:2B:B3:0F:56:EE:79:6A:E3:08:AC:09:D9:A4:29:32:D6:7B:C2:32:03:ED:92:44:A6:7A:01:47:86:48:5F"));
    }

    @Test
    public void isTrustedSignature_acceptsReleaseCert() {
        assertTrue(SecurityLogic.isTrustedSignature(SecurityLogic.RELEASE_CERT_SHA256));
        assertTrue(SecurityLogic.isTrustedSignature("31072bb30f56ee796ae308ac09d9a42932d67bc23203ed9244a67a014786485f"));
    }

    @Test
    public void isTrustedSignature_rejectsDebugAndForged() {
        assertFalse(SecurityLogic.isTrustedSignature(""));
        assertFalse(SecurityLogic.isTrustedSignature("deadbeef"));
        assertFalse(SecurityLogic.isTrustedSignature(null));
    }

    @Test
    public void shouldBlock_onlyReleaseWithEnforceAndBadSig() {
        // release + 强制校验 + 签名不受信 → 阻断
        assertTrue(SecurityLogic.shouldBlock(false, true, false));
        // debug 构建绝不阻断（调试签名不同属预期）
        assertFalse(SecurityLogic.shouldBlock(true, true, false));
        // 关闭强制校验 → 不阻断（逃生口）
        assertFalse(SecurityLogic.shouldBlock(false, false, false));
        // 签名可信 → 不阻断
        assertFalse(SecurityLogic.shouldBlock(false, true, true));
    }

    @Test
    public void riskLevel_badSignatureIsCritical() {
        assertEquals(2, SecurityLogic.riskLevel(false, false, false, false));
    }

    @Test
    public void riskLevel_debuggerOrInjectorIsSuspicious() {
        assertEquals(1, SecurityLogic.riskLevel(true, true, false, false));
        assertEquals(1, SecurityLogic.riskLevel(true, false, true, false));
        assertEquals(1, SecurityLogic.riskLevel(true, false, false, true));
    }

    @Test
    public void riskLevel_cleanIsZero() {
        assertEquals(0, SecurityLogic.riskLevel(true, false, false, false));
    }

    @Test
    public void isSuspiciousLibrary_detectsCommonFrameworks() {
        assertTrue(SecurityLogic.isSuspiciousLibrary("libfrida-gadget.so"));
        assertTrue(SecurityLogic.isSuspiciousLibrary("/data/local/tmp/gum-js-loop.so"));
        assertTrue(SecurityLogic.isSuspiciousLibrary("libxposed_art.so"));
        assertTrue(SecurityLogic.isSuspiciousLibrary("libmagiskinit.so"));
    }

    @Test
    public void isSuspiciousLibrary_ignoresNormalLibs() {
        assertFalse(SecurityLogic.isSuspiciousLibrary("libffmpegJNI.so"));
        assertFalse(SecurityLogic.isSuspiciousLibrary("libncnn.so"));
        assertFalse(SecurityLogic.isSuspiciousLibrary(null));
    }
}
