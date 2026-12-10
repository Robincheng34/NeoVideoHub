package com.sourcehub.tv;

import java.util.Locale;

/**
 * 厂商能力文本与开关判定。
 *
 * @author AI-Generated
 */
public final class VendorFeatureLogic {
    private VendorFeatureLogic() {}

    /**
     * 判断属性值是否表示开启。
     *
     * @param value 属性值
     * @return 开启返回 true
     */
    public static boolean isOn(String value) {
        if (value == null) return false;
        String v = value.trim().toLowerCase(Locale.US);
        return "1".equals(v) || "true".equals(v) || "on".equals(v) || "yes".equals(v);
    }

    /**
     * 判断任意属性值是否开启。
     *
     * @param values 属性值列表
     * @return 任意开启返回 true
     */
    public static boolean isAnyOn(String... values) {
        if (values == null) return false;
        for (String value : values) {
            if (isOn(value)) return true;
        }
        return false;
    }

    /**
     * 拼接能力描述。
     *
     * @param parts 能力项
     * @return 非空能力项以 " / " 连接
     */
    public static String join(String... parts) {
        if (parts == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(" / ");
            sb.append(part.trim());
        }
        return sb.toString();
    }
}
