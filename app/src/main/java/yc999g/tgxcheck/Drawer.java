package yc999g.tgxcheck;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import static yc999g.tgxcheck.SignEngine.accountOrder;
import static yc999g.tgxcheck.SignEngine.appCtx;
import static yc999g.tgxcheck.SignEngine.dexClassNames;
import static yc999g.tgxcheck.SignEngine.handler;
import static yc999g.tgxcheck.SignEngine.hostVersionCode;
import static yc999g.tgxcheck.SignEngine.log;
import static yc999g.tgxcheck.SignEngine.logErr;
import static yc999g.tgxcheck.SignEngine.panelActivity;
import static yc999g.tgxcheck.SignEngine.prefs;
import static yc999g.tgxcheck.SignEngine.tdlibByUser;
import static yc999g.tgxcheck.SignEngine.tryLoad;
import static yc999g.tgxcheck.SignEngine.uiHandler;

/**
 * Drawer —— 侧边抽屉「自动签到」入口（v1.1.0 从 SignEngine 拆出）。
 *
 * v1.0.9 起符号全自适应：资源 id 用 getIdentifier 实时解析，ListItem / SettingsAdapter /
 * DrawerController 用运行时指纹发现并按宿主版本缓存；TGX 升级后无需改代码。
 * 与原引擎同包，直接使用包内静态状态（appCtx / handler / panelActivity 等）。
 */
final class Drawer {

    private Drawer() {
    }

    // ==================== 抽屉入口 Hook（侧边菜单注入「自动签到」） ====================

    /** 抽屉 Hook 安装器：Entry 提供 libxposed 实现；before 返回 true 表示已处理并跳过原方法。 */
    public interface DrawerHookInstaller {
        interface VetoBefore {
            boolean before(Object thisObject, Object[] args);
        }

        void hookBefore(Method target, VetoBefore cb);
    }

    /** 自定义视图 ID：避开 TGX 0x7f 资源段，任何版本都不与宿主资源冲突。 */
    public static final int DRAWER_ENTRY_ID = 0x00A10001;
    // 0.29.1.1817 实测兜底值（优先用资源名实时解析，TGX 升级后资源 id 变了也能用）
    static final int TGX_ID_BTN_SETTINGS = 0x7f090362;
    static final int TGX_ICON_DONE_ALL = 0x7f0800cf;
    static volatile boolean drawerHookInstalled = false;

    // ---- 抽屉符号（自适应发现，按宿主版本缓存；不再依赖单一版本的混淆名） ----
    static volatile Class<?> drawerItemCls;   // ListItem：构造器指纹发现
    static volatile Class<?> drawerBaseCls;   // SettingsAdapter 基类：setItems(List,Z)I + (ListItem)I
    static volatile Class<?> drawerCtrlCls;    // DrawerController：onClick(View) + 持有适配器字段
    static volatile String drawerIdField;      // 列表项 id 字段名（混淆名随版本变，运行时学习）
    static volatile long drawerIdScanAt;       // 学习扫描限流：非抽屉的设置页列表没有「设置」项，避免每次都全量扫
    static volatile int drawerBtnSettingsId = TGX_ID_BTN_SETTINGS;
    static volatile int drawerIconId = TGX_ICON_DONE_ALL;

    /** 用资源名解析宿主 id（TGX 升级后资源表变化也不怕）；失败回退实测值。 */
    static int hostResId(String name, String type, int fallback) {
        try {
            int id = appCtx.getResources().getIdentifier(name, type, appCtx.getPackageName());
            if (id != 0) return id;
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /** 抽屉符号缓存是否与当前宿主版本一致（一致则直接用缓存，跳过扫描）。 */
    private static boolean drawerSymVerOk() {
        try {
            return prefs().getLong("drawer_sym_ver", -1L) == hostVersionCode();
        } catch (Throwable t) {
            return false;
        }
    }

    private static void cacheDrawerSym(String key, Class<?> c) {
        try {
            prefs().edit().putLong("drawer_sym_ver", hostVersionCode())
                    .putString(key, c.getName()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** ListItem 指纹：同时具备 (int,int,int,int) 与 (int,int,int,int,CharSequence,int,boolean) 构造器。 */
    static boolean hasDrawerItemCtors(Class<?> c) {
        if (c == null || c.isInterface() || Modifier.isAbstract(c.getModifiers())) return false;
        boolean four = false, seven = false;
        try {
            for (java.lang.reflect.Constructor<?> ct : c.getDeclaredConstructors()) {
                Class<?>[] p = ct.getParameterTypes();
                if (p.length == 4 && p[0] == int.class && p[1] == int.class
                        && p[2] == int.class && p[3] == int.class) four = true;
                if (p.length == 7 && p[0] == int.class && p[1] == int.class
                        && p[2] == int.class && p[3] == int.class
                        && CharSequence.class.isAssignableFrom(p[4])
                        && p[5] == int.class && p[6] == boolean.class) seven = true;
            }
        } catch (Throwable ignored) {
        }
        return four && seven;
    }

    /** SettingsAdapter 基类指纹：声明 setItems(List,boolean)->int，
     *  且声明 getItem(int)->ListItem（真机 R8 会裁掉 indexOfView(ListItem)，
     *  v1.1.1 实测修正：0.29.1.1817 的 q45 只有 (I)u13 与 (List,Z)I 两个可锚点）。 */
    static boolean isDrawerBase(Class<?> c, Class<?> itemCls) {
        if (c == null || c.isInterface() || Modifier.isAbstract(c.getModifiers())) return false;
        boolean setItems = false, getItem = false, indexOfItem = false;
        try {
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getReturnType() == int.class && p.length == 2
                        && p[0] == java.util.List.class && p[1] == boolean.class) setItems = true;
                if (itemCls != null && m.getReturnType() == itemCls
                        && p.length == 1 && p[0] == int.class) getItem = true;
                if (itemCls != null && m.getReturnType() == int.class
                        && p.length == 1 && p[0] == itemCls) indexOfItem = true;
            }
        } catch (Throwable ignored) {
        }
        return setItems && (getItem || indexOfItem);
    }

    /** DrawerController 指纹：声明 onClick(View)，有非静态字段类型为适配器基类（或其子类），
     *  且有非静态字段类型为列表项（真机 R8 会内联 setDrawerItem 方法，只能靠字段锚定，
     *  v1.1.1 实测修正：hf1 持有 Lpf0; 与 Lu13; 字段）。三重条件避免把其它设置页控制器误当抽屉。 */
    static boolean isDrawerCtrl(Class<?> c, Class<?> itemCls, Class<?> baseCls) {
        if (c == null || c.isInterface() || Modifier.isAbstract(c.getModifiers())) return false;
        try {
            c.getDeclaredMethod("onClick", android.view.View.class);
        } catch (Throwable t) {
            return false;
        }
        boolean hasItemField = false, hasAdapterField = false;
        try {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == itemCls) hasItemField = true;
                for (Class<?> t = f.getType(); t != null && t != Object.class; t = t.getSuperclass()) {
                    if (t == baseCls) {
                        hasAdapterField = true;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return hasItemField && hasAdapterField;
    }

    /** 三级查找：缓存（版本匹配时）→ 上一版实测名 → 全量指纹扫描（只认短名类，防把整个 dex 都加载一遍）。 */
    static Class<?> findDrawerSym(String prefKey, String legacyName, java.util.function.Predicate<Class<?>> verify) {
        try {
            if (drawerSymVerOk()) {
                String saved = prefs().getString(prefKey, "");
                if (!saved.isEmpty()) {
                    Class<?> c = tryLoad(saved);
                    if (verify.test(c)) return c;
                }
            }
        } catch (Throwable ignored) {
        }
        Class<?> hard = tryLoad(legacyName);
        if (verify.test(hard)) {
            cacheDrawerSym(prefKey, hard);
            return hard;
        }
        for (String n : dexClassNames()) {
            if (n.length() > 12) continue;   // 混淆短名；长名直接跳过省时间
            Class<?> c = tryLoad(n);
            if (verify.test(c)) {
                cacheDrawerSym(prefKey, c);
                return c;
            }
        }
        return null;
    }

    /** 后台线程挂接抽屉 Hook：列表构建（适配器 setItems）注入入口行 + 点击分发（控制器 onClick）拦截。
     *  类与字段全部运行时发现（v1.0.9 起不再硬编码 q45/hf1/pf0/u13/资源 id）。 */
    public static void setupDrawerEntry(DrawerHookInstaller installer) {
        handler.post(() -> {
            try {
                if (drawerHookInstalled) return;
                drawerBtnSettingsId = hostResId("btn_settings", "id", TGX_ID_BTN_SETTINGS);
                drawerIconId = hostResId("baseline_done_all_24", "drawable", TGX_ICON_DONE_ALL);

                Class<?> itemCls = findDrawerSym("drawer_item_cls", "u13", Drawer::hasDrawerItemCtors);
                if (itemCls == null) throw new IllegalStateException("ListItem（抽屉列表项）未找到");
                final Class<?> fItem = itemCls;
                Class<?> baseCls = findDrawerSym("drawer_base_cls", "q45", c -> isDrawerBase(c, fItem));
                if (baseCls == null) throw new IllegalStateException("SettingsAdapter 基类未找到");
                Class<?> ctrlCls = findDrawerSym("drawer_ctrl_cls", "hf1",
                        c -> isDrawerCtrl(c, fItem, baseCls));
                drawerItemCls = itemCls;
                drawerBaseCls = baseCls;
                drawerCtrlCls = ctrlCls;

                // 1) 适配器基类的列表数据入口：签名 (List, boolean) -> int
                Method i0 = null;
                for (Method m : baseCls.getDeclaredMethods()) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (m.getReturnType() == int.class && ps.length == 2
                            && ps[0] == java.util.List.class && ps[1] == boolean.class) {
                        i0 = m;
                        break;
                    }
                }
                if (i0 == null) throw new IllegalStateException("setItems(List,Z)I 未找到");
                i0.setAccessible(true);
                installer.hookBefore(i0, (thiz, args) -> {
                    try {
                        if (args != null && args.length >= 1 && args[0] instanceof java.util.List) {
                            @SuppressWarnings("unchecked")
                            java.util.List<Object> items = (java.util.List<Object>) args[0];
                            injectDrawerEntry(thiz, items);
                        }
                    } catch (Throwable t) {
                        logErr("injectDrawerEntry failed", t);
                    }
                    return false;   // 永不跳过原方法，只改入参列表
                });

                // 2) 抽屉控制器点击分发（找不到控制器只影响点击，注入的行会显示但点不开）
                Method onClick = null;
                if (ctrlCls != null) {
                    try {
                        onClick = ctrlCls.getDeclaredMethod("onClick", android.view.View.class);
                    } catch (Throwable ignored) {
                    }
                }
                if (onClick != null) {
                    onClick.setAccessible(true);
                    installer.hookBefore(onClick, (thiz, args) -> {
                        try {
                            if (args != null && args.length == 1 && args[0] instanceof android.view.View) {
                                android.view.View v = (android.view.View) args[0];
                                if (v.getId() == DRAWER_ENTRY_ID) {
                                    log("抽屉入口点击：唤起面板");
                                    openPanelFromView(v);
                                    return true;    // 已处理，跳过原 onClick
                                }
                            }
                        } catch (Throwable t) {
                            logErr("drawer click failed", t);
                        }
                        return false;
                    });
                }
                drawerHookInstalled = true;
                log("已挂接抽屉入口（自适应符号：item=" + itemCls.getName() + " base=" + baseCls.getName()
                        + " ctrl=" + (ctrlCls != null ? ctrlCls.getName() : "未发现") + "）");
            } catch (Throwable t) {
                logErr("setupDrawerEntry failed（抽屉入口不可用，其余功能不受影响）", t);
            }
        });
    }

    /** 列表构建回调：仅处理设置类适配器（drawerBaseCls 实例），把入口行插到「设置」后面（去重）。 */
    static void injectDrawerEntry(Object adapter, java.util.List<Object> items) {
        if (adapter == null || items == null || items.isEmpty()) return;
        Class<?> base = drawerBaseCls;
        if (base == null || !base.isInstance(adapter)) return;
        int idx = indexItemById(items, drawerBtnSettingsId);
        if (idx < 0) return;
        if (indexItemById(items, DRAWER_ENTRY_ID) >= 0) return;
        // viewType：取「设置」行自身的 viewType（小于 4096 的 int 字段；资源 id 都是 0x7f… 不会误取）
        int viewType = 79;  // TYPE_DRAWER_ITEM
        try {
            Object settings = items.get(idx);
            for (Field f : settings.getClass().getDeclaredFields()) {
                if (f.getType() != int.class || Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                int v = f.getInt(settings);
                if (v >= 0 && v < 4096) {
                    viewType = v;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        Object item = buildDrawerEntryItem(viewType);
        if (item == null) return;
        items.add(idx + 1, item);
        log("抽屉入口已注入（「设置」下方）");
    }

    /** 构造入口行：优先 7 参构造（支持 CharSequence 中文标题），回退 4 参构造。 */
    static Object buildDrawerEntryItem(int viewType) {
        try {
            Class<?> itemCls = drawerItemCls != null ? drawerItemCls : tryLoad("u13");
            if (itemCls == null) return null;
            for (java.lang.reflect.Constructor<?> c : itemCls.getDeclaredConstructors()) {
                Class<?>[] ps = c.getParameterTypes();
                if (ps.length == 7 && ps[0] == int.class && ps[1] == int.class && ps[2] == int.class
                        && ps[3] == int.class && CharSequence.class.isAssignableFrom(ps[4])
                        && ps[5] == int.class && ps[6] == boolean.class) {
                    c.setAccessible(true);
                    return c.newInstance(viewType, DRAWER_ENTRY_ID, drawerIconId, 0,
                            "自动签到", DRAWER_ENTRY_ID, false);
                }
            }
            for (java.lang.reflect.Constructor<?> c : itemCls.getDeclaredConstructors()) {
                Class<?>[] ps = c.getParameterTypes();
                if (ps.length == 4 && ps[0] == int.class && ps[1] == int.class
                        && ps[2] == int.class && ps[3] == int.class) {
                    c.setAccessible(true);
                    return c.newInstance(viewType, DRAWER_ENTRY_ID, drawerIconId, 0);
                }
            }
            logErr("抽屉列表项构造器未找到（抽屉入口跳过）", null);
        } catch (Throwable t) {
            logErr("buildDrawerEntryItem failed", t);
        }
        return null;
    }

    /** 按视图 ID 找列表下标。id 字段名随版本混淆：先快路径用学到的字段名，
     *  没学过（或学到的失效）则逐项扫 int 字段找「值 == 目标 id」的项，并记住字段名（只学一次）。 */
    static int indexItemById(java.util.List<Object> items, int targetId) {
        String known = drawerIdField;
        if (known != null) {
            try {
                for (int i = 0; i < items.size(); i++) {
                    Object o = items.get(i);
                    if (o == null) continue;
                    Field f = Reflect.cachedField(o.getClass(), known);
                    if (f != null && f != Reflect.MISSING_FIELD && f.getInt(o) == targetId) return i;
                }
            } catch (Throwable ignored) {
            }
            drawerIdField = null;   // 学到的字段名失效（宿主更新）：清掉重新学
        }
        long nowMs = System.currentTimeMillis();
        if (nowMs - drawerIdScanAt < 10_000L) return -1;   // 10 秒内不重复全量扫描
        drawerIdScanAt = nowMs;
        try {
            for (int i = 0; i < items.size(); i++) {
                Object o = items.get(i);
                if (o == null) continue;
                for (Field f : o.getClass().getDeclaredFields()) {
                    if (f.getType() != int.class || Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    try {
                        if (f.getInt(o) == targetId) {
                            drawerIdField = f.getName();   // 学到 id 字段名，之后走快路径
                            return i;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** 抽屉点击打开面板：优先取点击视图所属 Activity，回退已跟踪的前台 Activity。 */
    public static void openPanelFromView(android.view.View v) {
        try {
            android.app.Activity act = null;
            if (v != null) {
                android.content.Context c = v.getContext();
                while (c instanceof android.content.ContextWrapper) {
                    if (c instanceof android.app.Activity) {
                        act = (android.app.Activity) c;
                        break;
                    }
                    c = ((android.content.ContextWrapper) c).getBaseContext();
                }
            }
            if (act == null) act = panelActivity;
            final android.app.Activity actF = act;
            long last = Panel.currentAccount();
            long acc = last > 0 && tdlibByUser.containsKey(last)
                    ? last
                    : (accountOrder.isEmpty() ? 0L : accountOrder.get(accountOrder.size() - 1));
            uiHandler.post(() -> Panel.open(actF, acc));
        } catch (Throwable t) {
            logErr("openPanelFromView failed", t);
        }
    }

}
