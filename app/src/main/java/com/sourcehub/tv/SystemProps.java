package com.sourcehub.tv;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 系统属性只读工具。
 *
 * @author AI-Generated
 */
public final class SystemProps {
    private SystemProps() {}

    /**
     * 读取系统属性。
     *
     * @param key 属性名
     * @return 属性值，读取失败返回空串
     */
    public static String get(String key) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            Method method = cls.getMethod("get", String.class);
            Object value = method.invoke(null, key);
            return value == null ? "" : value.toString();
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException
                | InvocationTargetException | SecurityException ignored) {
            return "";
        }
    }
}
