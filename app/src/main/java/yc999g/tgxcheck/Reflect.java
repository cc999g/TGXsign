package yc999g.tgxcheck;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import static yc999g.tgxcheck.SignEngine.loader;

/**
 * Reflect —— 从 SignEngine 拆出的职责模块（v1.17.0 结构重构）。
 *
 * 与原引擎同包，使用包内可见的静态状态；方法均为静态无状态调用。
 */
final class Reflect {

    static {
        Field mf;
        try {
            mf = FieldCacheHolder.class.getDeclaredField("missing");
            mf.setAccessible(true);
        } catch (Throwable t) {
            mf = null;
        }
        MISSING_FIELD = mf;
    }

    static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Field>> FIELD_CACHE =
            new ConcurrentHashMap<>();

    static final ConcurrentHashMap<Class<?>, Method> GET_CTOR_CACHE = new ConcurrentHashMap<>();

    static final Field MISSING_FIELD;

    static final class FieldCacheHolder {
        private int missing;
    }

    static int ctorOf(String cls) throws Exception {
        Class<?> c = loader.loadClass(cls);
        return ((Number) c.getField("CONSTRUCTOR").get(null)).intValue();
    }

    static int ctor(Object obj) throws Exception {
        Method m = GET_CTOR_CACHE.get(obj.getClass());
        if (m == null) {
            m = obj.getClass().getMethod("getConstructor");
            m.setAccessible(true);
            GET_CTOR_CACHE.put(obj.getClass(), m);
        }
        return ((Number) m.invoke(obj)).intValue();
    }

    static Object getField(Object obj, String name) throws Exception {
        Field f = cachedField(obj.getClass(), name);
        if (f == null || f == MISSING_FIELD) return null;
        return f.get(obj);
    }

    static Field cachedField(Class<?> cls, String name) {
        ConcurrentHashMap<String, Field> byName = FIELD_CACHE.get(cls);
        if (byName == null) {
            byName = new ConcurrentHashMap<>();
            FIELD_CACHE.putIfAbsent(cls, byName);
            byName = FIELD_CACHE.get(cls);
        }
        Field f = byName.get(name);
        if (f != null) return f;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field nf = c.getDeclaredField(name);
                nf.setAccessible(true);
                Field prev = byName.putIfAbsent(name, nf);
                return prev != null ? prev : nf;
            } catch (NoSuchFieldException ignored) {
            }
        }
        if (MISSING_FIELD != null) byName.putIfAbsent(name, MISSING_FIELD);
        return null;
    }

    static long getLong(Object obj, String name) {
        try {
            Object v = getField(obj, name);
            return v instanceof Number ? ((Number) v).longValue() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    static boolean getBool(Object obj, String name) {
        try {
            Object v = getField(obj, name);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable t) {
            return false;
        }
    }

    static List<?> asList(Object v) {
        if (v instanceof List) return (List<?>) v;
        if (v != null && v.getClass().isArray()) {
            int len = Array.getLength(v);
            List<Object> out = new ArrayList<>(len);
            for (int i = 0; i < len; i++) out.add(Array.get(v, i));
            return out;
        }
        // 常见容器兜底：取其值集合
        if (v instanceof java.util.Collection) return new ArrayList<>((java.util.Collection<?>) v);
        if (v instanceof java.util.Map) return new ArrayList<>(((java.util.Map<?, ?>) v).values());
        return null;
    }

    static Method findZeroArgReturning(Class<?> cls, Class<?> targetCls) {
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getParameterTypes().length == 0 && m.getReturnType() == targetCls) {
                return m;
            }
        }
        return null;
    }

    static String errorText(Object error) {
        try {
            int code = (int) getLong(error, "code");
            String msg = String.valueOf(getField(error, "message"));
            return code + " " + msg;
        } catch (Throwable t) {
            return String.valueOf(error);
        }
    }
}
