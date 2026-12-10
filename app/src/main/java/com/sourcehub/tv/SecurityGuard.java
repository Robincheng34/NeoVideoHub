package com.sourcehub.tv;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;
import android.os.Debug;

import java.io.BufferedReader;
import java.io.FileReader;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 运行时防篡改：签名校验（覆盖 APK/dex/so 完整性）+ 防调试 + 注入检测 + root 记录。
 * 严格模式下仅「签名不匹配」强制退出；调试/注入/root 只记录告警，避免误杀 TV 定制机。
 *
 * @author AI-Generated
 */
public final class SecurityGuard {
    private static final String TAG = "SecurityGuard";
    /** 强制校验开关 prop：设为 0 可整体关闭（调试期逃生口） */
    private static final String PROP_ENFORCE = "persist.sourcehub.security.enforce";

    private SecurityGuard() {}

    /** 在 TvApp.onCreate 尽早调用 */
    public static void install(Context ctx) {
        // AGP 8 默认不生成 BuildConfig，改用标准 ApplicationInfo.FLAG_DEBUGGABLE 判据
        boolean debugBuild = (ctx.getApplicationInfo().flags
                & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        boolean enforce = !"0".equals(SystemProps.get(PROP_ENFORCE));
        Report r = inspect(ctx);

        Api.debug(TAG + " signature=" + (r.signatureTrusted ? "trusted" : "UNTRUSTED")
                + " sha256=" + r.signatureSha256
                + " debugger=" + r.debuggerConnected
                + " injector=" + r.injectorDetected
                + " root=" + r.rootDetected
                + " risk=" + r.risk + " enforce=" + enforce + " debugBuild=" + debugBuild);

        if (SecurityLogic.shouldBlock(debugBuild, enforce, r.signatureTrusted)) {
            Api.debug(TAG + " BLOCK: untrusted signature on release build, exiting");
            // 重签名包：记录后立即退出，防止被二次打包注入广告/恶意代码
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(2);
        }
    }

    /** 汇总一次安全体检结果 */
    static Report inspect(Context ctx) {
        Report r = new Report();
        r.signatureSha256 = signatureSha256(ctx);
        r.signatureTrusted = SecurityLogic.isTrustedSignature(r.signatureSha256);
        r.debuggerConnected = debuggerConnected();
        r.injectorDetected = injectorDetected();
        r.rootDetected = rootDetected();
        r.risk = SecurityLogic.riskLevel(r.signatureTrusted, r.debuggerConnected,
                r.injectorDetected, r.rootDetected);
        return r;
    }

    static final class Report {
        String signatureSha256 = "";
        boolean signatureTrusted;
        boolean debuggerConnected;
        boolean injectorDetected;
        boolean rootDetected;
        int risk;
    }

    /** 读取自身签名证书 SHA-256（兼容 Android 12+ signingInfo 与旧版 signatures） */
    private static String signatureSha256(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(ctx.getPackageName(),
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                            ? PackageManager.GET_SIGNING_CERTIFICATES
                            : PackageManager.GET_SIGNATURES);
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                SigningInfo si = pi.signingInfo;
                if (si == null) return "";
                sigs = si.hasMultipleSigners()
                        ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
            } else {
                sigs = pi.signatures;
            }
            if (sigs == null || sigs.length == 0) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(sigs[0].toByteArray()));
        } catch (Exception e) {
            Api.debug(TAG + " signature read fail " + e);
            return "";
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    /** 调试器连接检测：标准 API + /proc/self/status TracerPid 双通道 */
    private static boolean debuggerConnected() {
        try {
            if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) return true;
            BufferedReader br = new BufferedReader(new FileReader("/proc/self/status"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("TracerPid:")) {
                    String v = line.substring("TracerPid:".length()).trim();
                    br.close();
                    return !"0".equals(v);
                }
            }
            br.close();
        } catch (Exception ignored) { }
        return false;
    }

    /** 注入检测：扫描 /proc/self/maps 中的可疑 so（frida/xposed 等） */
    private static boolean injectorDetected() {
        try {
            BufferedReader br = new BufferedReader(new FileReader("/proc/self/maps"));
            String line;
            while ((line = br.readLine()) != null) {
                String low = line.toLowerCase(Locale.US);
                if (SecurityLogic.isSuspiciousLibrary(low)) {
                    br.close();
                    return true;
                }
            }
            br.close();
        } catch (Exception ignored) { }
        return false;
    }

    /** root 检测：仅记录，不强制阻断（TV 定制机/开发机可能已 root） */
    private static boolean rootDetected() {
        String[] paths = {"/system/app/Superuser.apk", "/sbin/su", "/system/bin/su",
                "/system/xbin/su", "/data/local/xbin/su", "/data/local/bin/su",
                "/vendor/bin/su"};
        for (String p : paths) {
            try {
                if (new java.io.File(p).exists()) return true;
            } catch (Exception ignored) { }
        }
        String tags = SystemProps.get("ro.build.tags");
        return tags != null && tags.contains("test-keys");
    }
}
