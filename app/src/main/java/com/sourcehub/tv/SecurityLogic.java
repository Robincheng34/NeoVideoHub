package com.sourcehub.tv;

import java.util.Locale;

/**
 * 安全校验纯逻辑（无 Android 依赖，可 JVM 单测）。
 * 指纹比对统一转小写去空白，避免因格式差异误判。
 *
 * @author AI-Generated
 */
public final class SecurityLogic {
    private SecurityLogic() {}

    /** release 包签名证书 SHA-256（与 sourcehub-release.jks 一致） */
    public static final String RELEASE_CERT_SHA256 =
            "31072bb30f56ee796ae308ac09d9a42932d67bc23203ed9244a67a014786485f";

    /** 归一化指纹：小写 + 去掉冒号/空格，便于 human-readable 与 hex 两种格式比对 */
    public static String normalizeFingerprint(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.US).replace(":", "").replace(" ", "").trim();
    }

    /** 签名指纹是否可信（等于内置 release 指纹） */
    public static boolean isTrustedSignature(String actualSha256) {
        return RELEASE_CERT_SHA256.equals(normalizeFingerprint(actualSha256));
    }

    /**
     * 是否需要强制退出：仅当「非 debug 构建 + 强制校验开启 + 签名不受信」时为 true。
     * debug 构建签名不同属预期，绝不强制退出，避免破坏真机调试。
     */
    public static boolean shouldBlock(boolean debugBuild, boolean enforceEnabled,
                                      boolean signatureTrusted) {
        return !debugBuild && enforceEnabled && !signatureTrusted;
    }

    /** 检测报告的风险等级：0 安全 / 1 可疑(仅告警) / 2 高危(可强制退出) */
    public static int riskLevel(boolean signatureTrusted, boolean debuggerConnected,
                                boolean injectorDetected, boolean rootDetected) {
        if (!signatureTrusted) return 2;          // 重签名 = 高危
        if (debuggerConnected || injectorDetected) return 1;  // 调试/注入 = 可疑
        if (rootDetected) return 1;               // root 环境记录但不强制（TV 定制机常见）
        return 0;
    }

    /** 可疑 so 名匹配（Frida / Xposed / 常见注入框架） */
    public static boolean isSuspiciousLibrary(String libName) {
        if (libName == null) return false;
        String n = libName.toLowerCase(Locale.US);
        return n.contains("frida") || n.contains("gum-js") || n.contains("xposed")
                || n.contains("substrate") || n.contains("riru") || n.contains("magisk");
    }
}
