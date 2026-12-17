package yc999g.tgxcheck;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import dalvik.system.DexFile;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TgxAutoSign 核心引擎（混淆自适应版 v2）。
 *
 * 针对 Telegram X 正式版（R8 混淆）的实测结构（0.29.1.1817）：
 *   - org.drinkless.tdlib.** 全部保留（JNI 依赖）→ TdApi/Client 可直接按名使用；
 *   - Tdlib/TdlibManager/TdlibAccount 等业务类被混淆成短名，且部分访问器被内联删除：
 *       · Tdlib：含 (X, TdApi.Update) 双参更新入口、多个返回 ClientHolder 的零参方法；
 *       · ClientHolder：持有 Tdlib 与 Client 实例字段；
 *       · TdlibManager.tdlib(int) 等访问器不存在，无法按名调用。
 *
 * 因此采用"运行时对象图遍历"而非固定类名/方法名反射：
 *   1. 符号发现：Tdlib 指纹（双参 Update 入口 + 大量方法）；Manager 指纹
 *      （静态自返回 + 静态 (int) 自返回），并做运行时校验（字段里能找到
 *      "元素具有返回 Tdlib 的零参方法" 的列表）；
 *   2. 账号枚举：从 Manager 实例的字段（账号列表）逐元素调用"返回 Tdlib 的
 *      零参方法"唤醒每个账号的 TDLib 实例；Manager 不可用时回退到
 *      "更新流里出现过的活跃实例"模式；
 *   3. 账号标识：TDLib GetMe 取 userId（稳定、跨重排），配置按 userId 存储；
 *   4. 发送：Tdlib 实例 → 找 Holder 字段 → Holder 里取 Client 实例 →
 *      调用保留类 Client.send(Function, ResultHandler)；
 *   5. 更新捕获：Hook 更新入口（优先 (X, Update) 双参方法），统一回调
 *      onUpdateHookFired(thisObject, args)。
 *
 * 配置方式不变：在「收藏夹」里给自己的任意账号发 /sign 命令（详见 help 输出）。
 */
public final class SignEngine {

    // ==================== 可调参数 ====================

    /** 机器人回复匹配超时（毫秒）。 */
    static final long REPLY_TIMEOUT_MS = 120_000L;

    /** 回复不符 / 发送或按压失败 / 账号未就绪时的重试延迟（毫秒）。 */
    static final long RETRY_DELAY_MS = 30 * 60_000L;

    /** 同一目标连续失败 N 次后本轮周期放弃，等下一周期。 */
    static final int MAX_FAIL_PER_CYCLE = 2;

    /** 相邻两个目标执行的最小间隔（秒）。 */
    static final int TARGET_SPACING_SECONDS = 15;

    /** 每目标执行时机的随机抖动（秒）。 */
    static final int TARGET_JITTER_SECONDS = 20;

    /** 宿主启动后首次检查延迟（秒）。 */
    static final int FIRST_CHECK_DELAY_SECONDS = 45;

    /** 调度扫描周期（分钟）。 */
    static final int CHECK_PERIOD_MINUTES = 15;

    // ==================== 常量 ====================

    static final String TAG = "TGX自动签到";
    static final String CMD_PREFIX = "/sign";
    static final String CLIENT_CLS = "org.drinkless.tdlib.Client";
    static final String TD_OBJECT_CLS = "org.drinkless.tdlib.TdApi$Object";
    static final String TD_UPDATE_CLS = "org.drinkless.tdlib.TdApi$Update";
    static final String DIRECT_TDLIB = "org.thunderdog.challegram.telegram.Tdlib";
    static final String DIRECT_MANAGER = "org.thunderdog.challegram.telegram.TdlibManager";

    /** 模块版本单源（说明页/自诊断显示；与 module.prop、build.gradle 同步维护）。 */
    public static final String MODULE_VERSION = "1.2.2";
    public static final int MODULE_VERSION_CODE = 15;

    static LogSink sink;
    static Context appCtx;
    static volatile boolean MAIN_PROCESS = false;
    static ClassLoader loader;
    static Handler handler;
    static Handler uiHandler;
    static volatile android.app.Activity panelActivity;

    // ---- 符号 ----
    static volatile Symbols sym;
    /** 热路径缓存：TdApi$Update 与 ReplyMarkupInline键盘类（每条消息都会做 instanceof）。 */
    static volatile Class<?> UPDATE_CLS_CACHE;
    static volatile Class<?> INLINE_KB_CLS;
    static final AtomicBoolean SCANNING = new AtomicBoolean(false);

    // ---- 账号状态 ----
    /** userId -> TDLib 实例（已发现并完成 GetMe）。跨线程访问，必须同步。 */
    static final Map<Long, Object> tdlibByUser =
            Collections.synchronizedMap(new HashMap<Long, Object>());
    /** TDLib 实例 -> userId。 */
    static final Map<Object, Long> userByTdlib = Collections.synchronizedMap(new IdentityHashMap<Object, Long>());
    /** userId -> 收藏夹 chatId。 */
    static final Map<Long, Long> ownChatByUser =
            Collections.synchronizedMap(new HashMap<Long, Long>());
    /** 已发起 GetMe、等待结果的 TDLib 实例。 */
    static final Set<Object> identityPending =
            Collections.synchronizedSet(new LinkedHashSet<Object>());
    /** 发现顺序（userId 列表）。 */
    static final List<Long> accountOrder =
            Collections.synchronizedList(new ArrayList<Long>());

    // ---- 更新流 ----
    static final AtomicBoolean UPDATE_HOOKED = new AtomicBoolean(false);
    static volatile boolean updateHookInstalled = false;
    static boolean scanning = false;

    // ---- 面板 ----
    static final java.util.ArrayDeque<String> LOG_RING = new java.util.ArrayDeque<>();
    static final int LOG_RING_MAX = 400;

    // TdApi 构造子常量（懒解析）
    static int CTOR_UPDATE_NEW_MESSAGE = -1;
    static int CTOR_MESSAGE_TEXT = -1;
    static int CTOR_ERROR = -1;
    static int CTOR_INLINE_BTN_CALLBACK = -1;
    static int CTOR_CALLBACK_ANSWER = -1;
    static int CTOR_REPLY_TO_MESSAGE = -1;
    static int CTOR_CHAT_TYPE_PRIVATE = -1;
    static int CTOR_USER_TYPE_BOT = -1;
    static int CTOR_CHAT_TYPE_BASIC_GROUP = -1;
    static int CTOR_CHAT_TYPE_SUPERGROUP = -1;
    static int CTOR_UPDATE_MESSAGE_CONTENT = -1;
    static int CTOR_UPDATE_AUTH_STATE = -1;
    static int CTOR_AUTH_STATE_READY = -1;

    private SignEngine() {
    }

    // ==================== 符号与账号模型 ====================

    static final class Symbols {
        final Class<?> tdlibCls;
        final Method updateEntry;      // 参数含 TdApi$Update（或 onResult 的 TdApi.Object）
        /** Manager（可空：不可用时回退活跃实例模式）。 */
        final Class<?> managerCls;
        final Method mInstance;        // static Manager instance()
        final Method mGetTdlib;        // static (int) -> Tdlib（TGX: TdlibManager.getTdlib）
        final Method mAccountNum;      // static () -> int（TGX: TdlibManager.readAccountNum）

        Symbols(Class<?> t, Method u, Class<?> m, Method i) {
            this(t, u, m, i, null, null);
        }

        Symbols(Class<?> t, Method u, Class<?> m, Method i, Method g, Method a) {
            tdlibCls = t;
            updateEntry = u;
            managerCls = m;
            mInstance = i;
            mGetTdlib = g;
            mAccountNum = a;
        }
    }

    public interface LogSink {
        void info(String tag, String msg);

        void error(String tag, String msg, Throwable t);
    }

    public static synchronized void init(LogSink logSink, Context baseContext) {
        if (handler != null) return;
        sink = logSink != null ? logSink : new LogSink() {
            @Override public void info(String tag, String msg) { Log.i(tag, msg); }
            @Override public void error(String tag, String msg, Throwable t) { Log.e(tag, msg, t); }
        };
        appCtx = baseContext.getApplicationContext() != null
                ? baseContext.getApplicationContext() : baseContext;
        loader = appCtx.getClassLoader();

        // 仅主进程初始化：子进程（push/service）各自持有一份静态状态会重复调度，
        // 且 SharedPreferences 不支持多进程并发写
        String proc = currentProcessName();
        if (proc != null && !proc.equals(appCtx.getPackageName())) {
            Log.i(TAG, "非主进程（" + proc + "），跳过初始化");
            handler = new Handler(android.os.Looper.getMainLooper());
            MAIN_PROCESS = false;
            return;
        }
        MAIN_PROCESS = true;

        HandlerThread thread = new HandlerThread("tgx-autosign");
        thread.start();
        handler = new Handler(thread.getLooper());
        uiHandler = new Handler(android.os.Looper.getMainLooper());
        handler.postDelayed(SignEngine::tick, FIRST_CHECK_DELAY_SECONDS * 1000L);
        handler.postDelayed(SignEngine::refreshAccounts, 6_000L);
        handler.postDelayed(SignEngine::refreshAccounts, 25_000L);
        // 每日首次打开自动补签：冷启动路径（onResume Hook 为热路径，两条路都走同一日期闸门）
        if (OPEN_RUN_QUEUED.compareAndSet(false, true)) {
            handler.postDelayed(() -> maybeBootSignIn("进程启动"), 12_000L);
        }
        // 一次性迁移：默认调度模式从"每 24 小时"改为"每天 23:00"（v1.0.2），
        // 已有目标的 nextAt 仍是旧排程，按新默认重算一次（只跑一次，带标记；
        // 不在每次启动跑——那会重置失败目标的退避，造成重启即重试风暴）
        if (!prefs().getBoolean("sched_migrated_v102", false)) {
            prefs().edit().putBoolean("sched_migrated_v102", true).apply();
            handler.postDelayed(() -> rescheduleAll("默认调度升级为每天 23:00"), 15_000L);
        }
        // 一次性迁移：默认定时从 23:00 调整为 01:00（v1.0.3）。
        // 只在用户从未显式设置过时间（prefs 无 time_anchor 键）时重算，
        // 显式设置过的用户不动（数据忠实性优先）
        if (!prefs().getBoolean("sched_migrated_v103", false)) {
            prefs().edit().putBoolean("sched_migrated_v103", true).apply();
            if (!prefs().contains("time_anchor")) {
                handler.postDelayed(() -> rescheduleAll("默认定时调整为每天 01:00"), 20_000L);
            }
        }
        // 通知入口 + 事件接收器（best-effort，失败不影响签到）
        try {
            Notify.registerPanelReceiver(appCtx);
        } catch (Throwable ignored) {
        }
        handler.postDelayed(() -> {
            try {
                Notify.postEntryNotification(appCtx);
            } catch (Throwable ignored) {
            }
        }, 8_000L);
        log("已初始化。简化流程：私聊 bot 发来带「签到」按钮的消息会自动加入并签到；在群/频道里点一次按钮即学会签到；也可发 " + CMD_PREFIX + " help 手动配置");
        showInjectToast("TGX自动签到 已注入 Telegram X");
    }

    /** 当前进程名：API 28+ 用 Application.getProcessName，低版本（minSdk 26/27）反射 ActivityThread。 */
    static String currentProcessName() {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                return android.app.Application.getProcessName();
            } catch (Throwable ignored) {
            }
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getDeclaredMethod("currentProcessName");
            m.setAccessible(true);
            Object v = m.invoke(null);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 是否主进程（子进程不装 Hook、不调度）。 */
    public static boolean isMainProcess() {
        return MAIN_PROCESS;
    }

    /** 注入成功可见反馈：Toast 走主线程，失败静默（不影响宿主）。 */
    static void showInjectToast(String msg) {
        try {
            android.os.Looper mainLooper = android.os.Looper.getMainLooper();
            Runnable r = () -> {
                try {
                    android.widget.Toast.makeText(appCtx, msg, android.widget.Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {
                }
            };
            if (android.os.Looper.myLooper() == mainLooper) {
                r.run();
            } else {
                new Handler(mainLooper).post(r);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 更新流 Hook 占位标记：由 Entry（libxposed）抢注。 */
    public static boolean markUpdateHooked() {
        return UPDATE_HOOKED.compareAndSet(false, true);
    }

    /** 更新流安装器：符号发现完成后由后台线程回调。 */
    public interface UpdateHookInstaller {
        void install(Method target);
    }

    /** 解析宿主符号并安装更新流 Hook（后台线程执行，不阻塞宿主主线程）；失败重试最多 10 次。 */
    static int updateHookAttempts = 0;
    static UpdateHookInstaller pendingUpdateInstaller;

    public static void setupUpdateHook(UpdateHookInstaller installer) {
        pendingUpdateInstaller = installer;
        handler.post(() -> {
            try {
                if (updateHookInstalled) return;
                if (!markUpdateHooked()) return;
                Symbols s = resolveSymbols();
                if (s.updateEntry == null) {
                    throw new IllegalStateException("宿主符号已发现但更新流入口为空");
                }
                s.updateEntry.setAccessible(true);
                installer.install(s.updateEntry);
                updateHookInstalled = true;
                log("已挂接更新流监听：" + s.updateEntry.getDeclaringClass().getName()
                        + "." + s.updateEntry.getName());
                showInjectToast("TGX自动签到 消息流已挂接");
                // 更新流就绪后立即做一次账号发现
                handler.post(SignEngine::refreshAccounts);
            } catch (Throwable t) {
                logErr("setupUpdateHook failed", t);
                UPDATE_HOOKED.set(false);   // 允许下轮重试
                updateHookAttempts++;
                if (updateHookAttempts <= 10) {
                    log("60 秒后重试挂接更新流（第 " + updateHookAttempts + "/10 次）");
                    handler.postDelayed(() -> {
                        UpdateHookInstaller inst = pendingUpdateInstaller;
                        if (inst != null && !updateHookInstalled) setupUpdateHook(inst);
                    }, 60_000L);
                } else {
                    logErr("更新流挂接重试已达上限：回复捕获不可用（签到退化为发后即记成功模式）", null);
                    showInjectToast("TGX自动签到 已注入，但消息流挂接失败");
                }
            }
        });
    }

    // ==================== 符号发现 ====================

    static final class Fingerprint {
        final Class<?> cls;
        final Method updateEntry;
        Fingerprint(Class<?> c, Method u) {
            cls = c;
            updateEntry = u;
        }
    }

    static Symbols resolveSymbols() throws Exception {
        Symbols s = sym;
        if (s != null) return s;
        synchronized (SignEngine.class) {
            if (sym != null) return sym;
            s = tryCachedSymbols();
            if (s == null) s = scanSymbols();
            if (s == null) throw new IllegalStateException("宿主符号发现失败：未找到 Tdlib（TGX 结构可能大改）");
            sym = s;
            log("符号就绪：tdlib=" + s.tdlibCls.getName()
                    + " manager=" + (s.managerCls != null ? s.managerCls.getName() : "未发现（回退活跃实例模式）")
                    + " updateEntry=" + (s.updateEntry != null ? s.updateEntry.getName() : "无"));
            showInjectToast("已定位 TDLib：" + s.tdlibCls.getName());
            installTdlibCtorHooks(s.tdlibCls);
            cacheSymbols(s);
            return s;
        }
    }

    static Symbols tryCachedSymbols() {
        try {
            if (prefs().getLong("sym_ver", -1) != hostVersionCode()) return null;
            String tn = prefs().getString("sym_tdlib", "");
            String mn = prefs().getString("sym_manager", "");
            if (tn.isEmpty()) return null;
            Fingerprint tf = verifyTdlib(tryLoad(tn));
            if (tf == null) return null;
            Class<?> mc = mn.isEmpty() ? null : tryLoad(mn);
            Method mi = null, mg = null, ma = null;
            if (mc != null) {
                for (Method m : mc.getDeclaredMethods()) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length == 0 && m.getReturnType() == mc && Modifier.isStatic(m.getModifiers())) {
                        mi = m;
                        break;
                    }
                }
                if (mi == null) mc = null;
                if (mc != null) {
                    mg = findStaticIntToTdlib(mc, tf.cls);
                    if (mg != null) ma = findStaticNoArgInt(mc);
                }
            }
            return new Symbols(tf.cls, tf.updateEntry, mc, mi, mg, ma);
        } catch (Throwable t) {
            return null;
        }
    }

    static Symbols scanSymbols() throws Exception {
        long t0 = System.currentTimeMillis();
        Class<?> updateCls = loader.loadClass(TD_UPDATE_CLS);

        // 1) 找 Tdlib：指纹 = 存在 (X, TdApi.Update) 双参方法 且 方法数>=100
        Fingerprint tf = verifyTdlib(tryLoad(DIRECT_TDLIB));
        if (tf == null) {
            List<String> names = dexClassNames();
            int probed = 0;
            for (String n : names) {
                if (!isCandidateName(n)) continue;
                Class<?> c = tryLoad(n);
                if (c == null || c.isInterface() || Modifier.isAbstract(c.getModifiers())) continue;
                probed++;
                try {
                    tf = verifyTdlib(c);
                    if (tf != null) {
                        log("指纹命中 Tdlib：" + c.getName() + "（探测 " + probed + " 类）");
                        break;
                    }
                } catch (Throwable ignored) {
                    /* 探测异常直接跳过 */
                }
            }
            log("Tdlib 扫描完成：探测 " + probed + " 类，耗时 " + (System.currentTimeMillis() - t0) + "ms");
        }
        if (tf == null) return null;

        // 2) 找 Manager：快速路径（Application 字段）→ 原名 → 全量类名扫描
        //    指纹：static ()->self 且（static (int)->Tdlib 或 字段列表含账号对象）
        ManagerHit hit = null;
        try {
            hit = findManagerFromApp(tf.cls);
            if (hit == null) hit = matchManager(tryLoad(DIRECT_MANAGER), tf.cls);
            if (hit == null) {
                log("Manager 快速定位失败，开始全量类名扫描（较慢）");
                hit = scanManagerByNames(tf.cls);
            }
        } catch (Throwable t) {
            logErr("Manager 发现失败（将回退活跃实例模式）", t);
        }
        return new Symbols(tf.cls, tf.updateEntry,
                hit != null ? hit.cls : null,
                hit != null ? hit.instance : null,
                hit != null ? hit.getTdlib : null,
                hit != null ? hit.accountNum : null);
    }

    static final class ManagerHit {
        Class<?> cls;
        Method instance;
        Method getTdlib;
        Method accountNum;
    }

    static Method findStaticSelf(Class<?> c) {
        for (Method m : c.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) && m.getParameterTypes().length == 0
                    && m.getReturnType() == c) return m;
        }
        return null;
    }

    static Method findStaticIntToTdlib(Class<?> c, Class<?> tdlibCls) {
        for (Method m : c.getDeclaredMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (Modifier.isStatic(m.getModifiers()) && ps.length == 1 && ps[0] == int.class
                    && m.getReturnType() == tdlibCls) return m;
        }
        return null;
    }

    static Method findStaticNoArgInt(Class<?> c) {
        for (Method m : c.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) && m.getParameterTypes().length == 0
                    && m.getReturnType() == int.class) return m;
        }
        return null;
    }

    static ManagerHit matchManager(Class<?> c, Class<?> tdlibCls) {
        if (c == null || c == tdlibCls || c.isInterface()) return null;
        try {
            // 关键：不需要 static ()->self（R8 常把这种访问器内联删除）
            Method getTdlib = findStaticIntToTdlib(c, tdlibCls);
            Method self = findStaticSelf(c);
            if (getTdlib == null) {
                if (self == null) return null;
                if (!managerHoldsAccounts(c, self, tdlibCls)) return null;
            }
            ManagerHit h = new ManagerHit();
            h.cls = c;
            h.instance = self;
            h.getTdlib = getTdlib;
            h.accountNum = getTdlib != null ? findStaticNoArgInt(c) : null;
            log("指纹命中 TdlibManager：" + c.getName()
                    + "（getTdlib(int)=" + (getTdlib != null)
                    + "，readAccountNum=" + (h.accountNum != null)
                    + "，instance()=" + (self != null) + "）");
            return h;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 快速路径：从 Application 实例字段里找 Manager（避免全量 dex 扫描）。 */
    static ManagerHit findManagerFromApp(Class<?> tdlibCls) {
        Object app = appCtx;
        for (Class<?> c = app.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(app);
                    if (v == null) continue;
                    ManagerHit h = matchManager(v.getClass(), tdlibCls);
                    if (h != null) return h;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** 慢路径：全量 dex 类名扫描 Manager。 */
    static ManagerHit scanManagerByNames(Class<?> tdlibCls) {
        for (String n : dexClassNames()) {
            ManagerHit h = matchManager(tryLoad(n), tdlibCls);
            if (h != null) return h;
        }
        return null;
    }

    /** 运行时校验：mgr 实例的字段（含 List）里能找到"元素具有返回 Tdlib 的零参方法"。 */
    static boolean managerHoldsAccounts(Class<?> managerCls, Method self, Class<?> tdlibCls) {
        try {
            Object mgr = self.invoke(null);
            if (mgr == null) return false;
            for (Field f : managerCls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object v;
                try { v = f.get(mgr); } catch (Throwable ignored) { continue; }
                List<?> list = Reflect.asList(v);
                if (list == null || list.isEmpty()) continue;
                for (Object elem : list) {
                    if (elem == null) continue;
                    if (Reflect.findZeroArgReturning(elem.getClass(), tdlibCls) != null) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Tdlib 指纹校验：存在 (X, TdApi.Update) 双参方法 且 方法数 >= 100。 */
    static Fingerprint verifyTdlib(Class<?> c) {
        if (c == null || c.isInterface() || Modifier.isAbstract(c.getModifiers())) return null;
        try {
            Class<?> updateCls = loader.loadClass(TD_UPDATE_CLS);
            Method[] ms = c.getDeclaredMethods();
            if (ms.length < 100) return null;
            Method twoParam = null;
            for (Method m : ms) {
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length == 2 && ps[1] == updateCls) {
                    twoParam = m;
                    break;
                }
            }
            if (twoParam == null) return null;
            return new Fingerprint(c, twoParam);
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean isCandidateName(String name) {
        if (!name.contains(".")) return true;
        return name.startsWith("org.thunderdog.challegram.");
    }

    static List<String> dexClassNames() {
        Set<String> out = new HashSet<>();
        try {
            ApplicationInfo ai = appCtx.getApplicationInfo();
            List<String> paths = new ArrayList<>();
            if (ai.sourceDir != null) paths.add(ai.sourceDir);
            if (ai.splitSourceDirs != null) {
                for (String p : ai.splitSourceDirs) if (p != null) paths.add(p);
            }
            for (String p : paths) {
                DexFile df = null;
                try {
                    df = new DexFile(p);
                    java.util.Enumeration<String> e = df.entries();
                    while (e.hasMoreElements()) out.add(e.nextElement());
                } finally {
                    if (df != null) {
                        try { df.close(); } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable t) {
            logErr("枚举宿主类名失败", t);
        }
        log("宿主类名枚举完成：" + out.size() + " 个");
        return new ArrayList<>(out);
    }

    static void cacheSymbols(Symbols s) {
        try {
            prefs().edit()
                    .putLong("sym_ver", hostVersionCode())
                    .putString("sym_tdlib", s.tdlibCls.getName())
                    .putString("sym_manager", s.managerCls != null ? s.managerCls.getName() : "")
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    // ==================== 账号发现与身份 ====================

    /** 刷新账号：Manager 路径唤醒全部账号实例；随后对每个实例做 GetMe 取 userId。 */
    static void refreshAccounts() {
        try {
            Symbols s = resolveSymbols();
            int before = tdlibByUser.size();
            boolean viaManager = false;
            if (s.managerCls != null && s.mAccountNum != null && s.mGetTdlib != null) {
                try {
                    int n = ((Number) s.mAccountNum.invoke(null)).intValue();
                    int woken = 0;
                    for (int i = 0; i < n; i++) {
                        try {
                            Object tdl = s.mGetTdlib.invoke(null, i);
                            if (tdl != null) {
                                registerTdlib(tdl);
                                woken++;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    viaManager = true;
                    log("Manager 枚举：账号槽位 " + n + " 个，取到 TDLib 实例 " + woken + " 个");
                } catch (Throwable t) {
                    logErr("Manager.getTdlib 枚举失败，回退字段列表", t);
                }
            }
            if (!viaManager && s.managerCls != null && s.mInstance != null) {
                Object mgr = s.mInstance.invoke(null);
                if (mgr != null) {
                    int woken = 0;
                    for (Field f : s.managerCls.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        f.setAccessible(true);
                        Object v;
                        try { v = f.get(mgr); } catch (Throwable ignored) { continue; }
                        List<?> list = Reflect.asList(v);
                        if (list == null) continue;
                        for (Object elem : list) {
                            if (elem == null) continue;
                            Method m = Reflect.findZeroArgReturning(elem.getClass(), s.tdlibCls);
                            if (m == null) continue;
                            m.setAccessible(true);
                            Object tdlib;
                            try { tdlib = m.invoke(elem); } catch (Throwable ignored) { continue; }
                            if (tdlib != null) {
                                registerTdlib(tdlib);
                                woken++;
                            }
                        }
                    }
                    if (woken > 0) log("Manager 路径唤醒 TDLib 实例 " + woken + " 个");
                }
            } else if (!viaManager) {
                log("Manager 不可用：仅处理更新流中出现的活跃实例");
            }
            // 先重置上一轮可能卡死的身份重验（GetMe 回调丢失兑底），
            // 再做 Client 变更检测：官方 Tdlib 在重登/冻结恢复时会 newClient() 换掉 Client
            //（旧缓存 Client 已 close，发不出任何请求），且同槽位可能已换成另一个账号
            synchronized (VERIFY_PENDING) {
                VERIFY_PENDING.clear();
            }
            detectClientChanges();
            // 对所有已注册实例补 userId；同时清理卡死的 pending（回调丢失时允许重试）
            long nowMs = System.currentTimeMillis();
            synchronized (identityPending) {
                identityPending.removeIf(t -> {
                    Long id = userByTdlib.get(t);
                    return id == null && pendingSinceOf(t) > 0 && nowMs - pendingSinceOf(t) > 120_000L;
                });
            }
            for (Object tdlib : new HashSet<>(userByTdlib.keySet())) {
                requestUserId(tdlib);
            }
            if (tdlibByUser.size() != before) {
                log("当前可用账号 " + tdlibByUser.size() + " 个");
            }
        } catch (Throwable t) {
            logErr("refreshAccounts failed", t);
        }
    }

    static void registerTdlib(Object tdlib) {
        if (tdlib == null || userByTdlib.containsKey(tdlib)) return;
        userByTdlib.put(tdlib, null); // 先占位，GetMe 后回填
        requestUserId(tdlib);
    }

    static final Map<Object, Long> identityPendingSince =
            Collections.synchronizedMap(new IdentityHashMap<Object, Long>());

    static long pendingSinceOf(Object tdlib) {
        Long v = identityPendingSince.get(tdlib);
        return v != null ? v : 0L;
    }

    static void requestUserId(Object tdlib) {
        requestUserId(tdlib, 0);
    }

    /** GetMe 重试间隔（自适应）：冷启动时账号 Client 分批就绪，早期密探测、后期拉长；
     *  总窗口约 2 分钟，与旧版 12×10s 覆盖相当，但 Client 就绪后基本 1 秒内即可识别。 */
    static final long[] GETME_RETRY_MS =
            {500, 1000, 2000, 3000, 5000, 8000, 10000, 15000, 15000, 20000, 20000, 20000};

    /** 带自适应重试的 GetMe：发送失败（Client 未就绪等）时按 GETME_RETRY_MS 间隔重试。 */
    static void requestUserId(final Object tdlib, final int attempt) {
        if (userByTdlib.get(tdlib) != null) return;
        if (!identityPending.add(tdlib)) return;
        identityPendingSince.put(tdlib, System.currentTimeMillis());
        try {
            Object getMe = loader.loadClass("org.drinkless.tdlib.TdApi$GetMe")
                    .getConstructor().newInstance();
            boolean sent = sendFn(tdlib, getMe, result -> {
                identityPending.remove(tdlib);
                onGetMeResult(tdlib, result);
            });
            if (!sent) {
                identityPending.remove(tdlib);
                if (attempt < GETME_RETRY_MS.length) {
                    final int next = attempt + 1;
                    handler.postDelayed(() -> {
                        try {
                            requestUserId(tdlib, next);
                        } catch (Throwable ignored) {
                        }
                    }, GETME_RETRY_MS[attempt]);
                    if (attempt == 0) {
                        log("Client 未就绪，自适应间隔重试（0.5s 起，共 " + GETME_RETRY_MS.length + " 次）");
                    }
                } else {
                    logErr("GetMe 重试 " + GETME_RETRY_MS.length + " 次仍失败，放弃该实例（可在面板点「识别账号」重试）", null);
                }
            }
        } catch (Throwable t) {
            identityPending.remove(tdlib);
            logErr("GetMe send failed", t);
        }
    }

    /** 身份重验在途集合（与 identityPending 分开：那个在已有身份时直接短路）。 */
    static final Set<Object> VERIFY_PENDING =
            Collections.synchronizedSet(new LinkedHashSet<Object>());

    /** 重验账号身份：Client 更换（重登/冻结恢复）或登录就绪时触发。
     *  GetMe 结果走 onGetMeResult 统一处理：userId 变化自动迁移映射、显示名顺带刷新。 */
    static void verifyIdentity(Object tdlib, String trigger) {
        if (tdlib == null || !VERIFY_PENDING.add(tdlib)) return;
        try {
            refreshClientOf(tdlib);   // 确保用当前 Client 发（旧缓存可能已 close）
            Object getMe = loader.loadClass("org.drinkless.tdlib.TdApi$GetMe")
                    .getConstructor().newInstance();
            boolean sent = sendFn(tdlib, getMe, result -> {
                VERIFY_PENDING.remove(tdlib);
                onGetMeResult(tdlib, result);
            });
            if (!sent) {
                VERIFY_PENDING.remove(tdlib);
                log("身份重验（" + trigger + "）：发送失败（Client 未就绪），下轮刷新再试");
            } else {
                log("身份重验（" + trigger + "）：GetMe 已发出");
            }
        } catch (Throwable t) {
            VERIFY_PENDING.remove(tdlib);
            logErr("verifyIdentity failed", t);
        }
    }

    /** 重扫各账号当前 Client：与缓存不同的（官方 newClient() 换新，旧 Client 已 close）
     *  重建发送映射并触发身份重验（同槽位可能已换成另一个账号）。 */
    static void detectClientChanges() {
        Object[] tdl;
        synchronized (userByTdlib) {
            tdl = userByTdlib.keySet().toArray();
        }
        for (Object t : tdl) {
            if (t == null) continue;
            try {
                Object before = clientByTdlib.get(t);
                Object cur = refreshClientOf(t);
                if (cur != null && cur != before) {
                    verifyIdentity(t, "Client 更换");
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 刷新单个槽位的 Client 缓存：与缓存不同则重建双向映射（返回当前 Client）。 */
    static Object refreshClientOf(Object tdlib) {
        try {
            Object cur = scanClientOf(tdlib);
            if (cur == null) return clientByTdlib.get(tdlib);   // 未就绪：保持现状
            Object cached = clientByTdlib.get(tdlib);
            if (cur != cached) {
                if (cached != null) {
                    if (tdlibByClient.get(cached) == tdlib) tdlibByClient.remove(cached);
                    clientByTdlib.remove(tdlib);
                }
                clientByTdlib.put(tdlib, cur);
                tdlibByClient.put(cur, tdlib);
                // 按钮学习监听：具体 Client 类首次出现时挂上全部 send 重载
                maybeHookConcreteSends(cur);
                log("检测到 Client 更换（重登/冻结恢复）：发送映射已重建");
            }
            return cur;
        } catch (Throwable t) {
            return clientByTdlib.get(tdlib);
        }
    }

    /** GetMe 结果统一处理（requestUserId / verifyIdentity 共用）：
     *  未登录 → 解绑；userId 变化（同槽位换号）→ 迁移映射；顺带刷新显示名与收藏夹。 */
    static void onGetMeResult(Object tdlib, Object result) {
        try {
            if (Reflect.ctor(result) == CTOR_ERROR) {
                String err = Reflect.errorText(result);
                // 未登录/未授权：解绑该槽位（旧账号配置保留）；其它错误保留现状，
                // 每轮 refreshAccounts（15 分钟）会重新 GetMe
                if (err != null && (err.contains("not authorized") || err.contains("AUTH"))) {
                    unbindIdentity(tdlib, "GetMe 失败（未登录账号，已解绑）: " + err);
                } else {
                    log("GetMe 暂时失败: " + err + "，下一轮自动重试");
                }
                return;
            }
            long id = Reflect.getLong(result, "id");
            if (id <= 0) {
                userByTdlib.remove(tdlib);
                return;
            }
            Long prev = userByTdlib.get(tdlib);
            if (prev != null && prev == id) {
                refreshAccountName(id, result);   // 同一账号：只刷新显示名（用户改名也能跟上）
                return;
            }
            if (prev != null && prev != id) {
                // 同一槽位换了账号（官方 Tdlib 重登复用实例）：解绑旧 userId、绑定新 userId，
                // 否则后续学习/判定/配置全归错账号——“当前账号识别错误”的根因
                if (tdlibByUser.get(prev) == tdlib) tdlibByUser.remove(prev);
                if (ownChatByUser.get(prev) != null) ownChatByUser.remove(prev);
                log("账号槽位身份已变更：" + prev + " → " + id + "（重登/换号），映射已迁移");
            }
            userByTdlib.put(tdlib, id);
            tdlibByUser.put(id, tdlib);
            identityPendingSince.remove(tdlib);
            synchronized (accountOrder) {
                if (!accountOrder.contains(id)) accountOrder.add(id);
            }
            log("账号已识别：userId=" + id + "（共 " + tdlibByUser.size() + " 个）");
            refreshAccountName(id, result);
            // 新账号的 Client 也登记进学习映射，否则手动点按钮无法定位到该账号
            ensureClientsRegistered();
            // 不逐个弹 Toast：TGX 启动会连发约 10 个账号识别，逐个弹会互相覆盖轰炸；
            // 识别进度看运行日志 / 面板·诊断页
            // TDLib 里「收藏夹」的 chatId 就是自己的 userId：直接写入，免去“先发一条命令学习”
            if (ownChatOf(id) == null) {
                prefs().edit().putLong("ownchat_u" + id, id).apply();
                ownChatByUser.put(id, id);
                log(accTag(id) + " 收藏夹 chatId 已自动设为 " + id + "（无需再发命令学习）");
            }
        } catch (Throwable ex) {
            logErr("onGetMeResult failed", ex);
        }
    }

    /** GetMe 成功后记录/刷新账号显示名（firstName + lastName，面板区分账号用）。 */
    static void refreshAccountName(long id, Object result) {
        try {
            Object f1 = Reflect.getField(result, "firstName");
            Object f2 = Reflect.getField(result, "lastName");
            String nm = ((f1 instanceof String ? (String) f1 : "") + " "
                    + (f2 instanceof String ? (String) f2 : "")).trim();
            if (!nm.isEmpty()) {
                String old = prefs().getString("accname_u" + id, "");
                prefs().edit().putString("accname_u" + id, nm).apply();
                if (!nm.equals(old)) {
                    log(accTag(id) + " 的显示名" + (old.isEmpty() ? "：" : "已更新：") + nm);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 解绑某 TDLib 槽位的账号身份（登出/未授权）：清两个方向的映射，旧账号配置保留。 */
    static void unbindIdentity(Object tdlib, String reason) {
        Long prev = userByTdlib.remove(tdlib);
        if (prev != null && tdlibByUser.get(prev) == tdlib) {
            tdlibByUser.remove(prev);
        }
        log(reason);
    }

    static long accountKey(Object tdlib) {
        Long id = userByTdlib.get(tdlib);
        return id != null ? id : 0L;
    }

    /** 通知栏入口广播回调：唤起 /sign 面板（无 Activity 时提示用户先打开 TGX）。 */
    public static void openPanelFromNotification() {
        try {
            android.app.Activity act = panelActivity;
            if (act == null || act.isFinishing() || act.isDestroyed()) {
                // 界面不在前台（TGX 只在后台服务）：挂起，等下次回到前台自动弹
                pendingPanelOpen = true;
                log("通知入口：当前无前台界面，已挂起，TGX 回到前台时自动打开面板");
                return;
            }
            // 优先展示面板上次浏览的账号，避免每次都是“最后识别的”
            long last = Panel.currentAccount();
            long acc = last > 0 && tdlibByUser.containsKey(last)
                    ? last
                    : (accountOrder.isEmpty() ? 0L : accountOrder.get(accountOrder.size() - 1));
            uiHandler.post(() -> Panel.open(act, acc));
            log("通知入口：已唤起面板");
        } catch (Throwable t) {
            logErr("openPanelFromNotification failed", t);
        }
    }

    /** 供 Notify 调用的静态日志入口。 */
    static void logStatic(String msg) {
        try {
            log(msg);
        } catch (Throwable ignored) {
        }
    }

    // ==================== 面板支撑 ====================

    /** 目标改写器：拿到目标列表与命中下标做原子修改（save 由 editTarget 统一负责）。 */
    @FunctionalInterface
    interface TargetEditor {
        void edit(List<ConfigStore.Target> targets, int idx);
    }

    /** 引擎线程统一改写入口：load → 按 bot 定位 → 编辑 → save；找不到目标返回 false。 */
    static boolean editTarget(String key, String bot, TargetEditor editor) {
        List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
        int idx = ConfigStore.indexOf(targets, bot);
        if (idx < 0) return false;
        editor.edit(targets, idx);
        ConfigStore.save(appCtx, key, targets);
        return true;
    }

    /** UI 线程调用入口：切到引擎线程再改写。 */
    static void postEditTarget(long acc, String bot, TargetEditor editor) {
        // 面板在 UI 线程调用：所有配置读写统一切到引擎线程，避免与调度/判定并发丢写
        handler.post(() -> editTarget("u" + acc, bot, editor));
    }

    // ---- Tdlib 构造器 Hook（不依赖 Manager 的账号发现） ----
    static java.util.function.Consumer<java.lang.reflect.Constructor<?>> ctorHookInstaller;
    static volatile int tdlibCtorHooked = 0;

    public static void setCtorHookInstaller(
            java.util.function.Consumer<java.lang.reflect.Constructor<?>> c) {
        ctorHookInstaller = c;
    }

    static void installTdlibCtorHooks(Class<?> tdlibCls) {
        if (ctorHookInstaller == null) {
            log("无构造器 Hook 安装器（非 libxposed 入口），跳过 Tdlib 构造器 Hook");
            return;
        }
        int n = 0;
        for (java.lang.reflect.Constructor<?> ct : tdlibCls.getDeclaredConstructors()) {
            try {
                ctorHookInstaller.accept(ct);
                n++;
            } catch (Throwable t) {
                logErr("Tdlib 构造器 Hook 失败", t);
            }
        }
        tdlibCtorHooked = n;
        log("已挂接 Tdlib 构造器 Hook：" + n + " 个（新实例创建即自动登记账号）");
    }

    /** 构造器 Hook 回调：延迟 2 秒再登记（等构造完成、Client 就绪）。 */
    public static void onTdlibCreated(Object tdlib) {
        try {
            if (tdlib == null) return;
            log("捕获到新建 Tdlib 实例：" + tdlib.getClass().getName());
            handler.postDelayed(() -> {
                try {
                    registerTdlib(tdlib);
                } catch (Throwable t) {
                    logErr("registerTdlib(Reflect.ctor) failed", t);
                }
            }, 2000L);
        } catch (Throwable ignored) {
        }
    }

    /** 宿主 Activity 跟踪 Hook 安装器（由 Entry 提供具体框架实现）。 */
    public interface FrameworkHooker {
        interface AfterHook {
            void after(Object thisObject);
        }

        void hookAfter(Method m, AfterHook cb);
    }

    /** 在宿主进程里跟踪栈顶 Activity，供 /sign 面板挂载 AlertDialog；
     *  同时作为「每日首次打开自动签到」的热路径触发点（一处 Hook 两个用途）。 */
    public static void installFrameworkHooks(FrameworkHooker hooker) {
        try {
            hooker.hookAfter(android.app.Activity.class.getDeclaredMethod("onResume"),
                    act -> {
                        if (act instanceof android.app.Activity) {
                            panelActivity = (android.app.Activity) act;
                            // 通知入口在无界面时被点击 → 挂起，等这次回到前台再打开
                            if (pendingPanelOpen) {
                                pendingPanelOpen = false;
                                try {
                                    long last = Panel.currentAccount();
                                    long acc = last > 0 && tdlibByUser.containsKey(last)
                                            ? last
                                            : (accountOrder.isEmpty() ? 0L
                                            : accountOrder.get(accountOrder.size() - 1));
                                    android.app.Activity a = (android.app.Activity) act;
                                    uiHandler.post(() -> Panel.open(a, acc));
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        try {
                            onAppForeground(act);   // 首开补签（内部有日期闸门，幂等）
                        } catch (Throwable ignored) {
                        }
                    });
            log("已跟踪宿主 Activity（/sign 面板就绪）");
        } catch (Throwable t) {
            logErr("hook Activity.onResume failed（面板将不可用，命令仍可用）", t);
        }
    }

    /** 通知入口点击时还没有可用界面：记下来，等 TGX 下次回到前台自动弹面板。 */
    static volatile boolean pendingPanelOpen = false;

    static void openPanelFor(long acc) {
        uiHandler.post(() -> {
            android.app.Activity act = panelActivity;
            if (act == null || act.isFinishing() || act.isDestroyed()) {
                pendingPanelOpen = true;   // 无前台界面：等下次回到前台自动打开
                return;
            }
            long id = acc > 0 ? acc
                    : (accountOrder.isEmpty() ? 0L : accountOrder.get(accountOrder.size() - 1));
            Panel.open(act, id);
        });
    }

    static List<Long> knownAccounts() {
        synchronized (accountOrder) {
            return new ArrayList<>(accountOrder);
        }
    }

    static List<Long> snapshotAccounts() {
        return knownAccounts();
    }

    static boolean isUpdateHookInstalled() {
        return updateHookInstalled;
    }

    static void testTargetNow(long acc, String bot) {
        handler.post(() -> {
            // 只重置调度状态；FORCE_PRESS 令牌允许当天针对已签目标再按一次
            boolean ok = editTarget("u" + acc, bot, (ts, i) -> {
                ts.get(i).nextAt = 0L;
                ts.get(i).pendingSince = 0L;
                ts.get(i).pendingMsgId = 0L;
            });
            if (ok) {
                FORCE_PRESS.add(acc + "#" + bot);
                handler.postDelayed(() -> startCycle(System.currentTimeMillis()), 2000L);
                log("面板触发立即签到：账号" + acc + " " + bot);
            }
        });
    }

    static void addTargetFor(long acc, String bot, String command, String keywords) {
        handler.post(() -> Commands.addTarget("u" + acc, bot, command, keywords));
    }

    static void removeTargetFor(long acc, String bot) {
        handler.post(() -> Commands.removeTarget("u" + acc, bot));
    }

    static void setTargetEnabledFor(long acc, String bot, boolean enabled) {
        postEditTarget(acc, bot, (ts, i) -> {
            ConfigStore.Target t = ts.get(i);
            t.enabled = enabled;
            if (!enabled) {
                t.pendingSince = 0L;
                t.pendingMsgId = 0L;
            } else {
                t.nextAt = 0L;
            }
        });
        log("面板" + (enabled ? "恢复" : "冻结") + "目标：账号" + acc + " " + bot);
    }

    static void clearAccountTargets(long acc) {
        handler.post(() -> {
            ConfigStore.save(appCtx, "u" + acc, new ArrayList<ConfigStore.Target>());
            log("面板清空账号" + acc + " 全部目标");
        });
    }

    /** 面板：暂停目标 N 天（days<=0 表示立即恢复）。 */
    static void pauseTargetFor(long acc, String bot, int days) {
        final String label = bot;
        postEditTarget(acc, bot, (ts, i) -> {
            ConfigStore.Target t = ts.get(i);
            if (days <= 0) {
                t.pauseUntil = 0L;
            } else {
                t.pauseUntil = System.currentTimeMillis() + days * 86_400_000L;
                t.pendingSince = 0L;
                t.pendingMsgId = 0L;
            }
            log("面板" + (t.pauseUntil > 0 ? "暂停" : "恢复") + "目标：" + label);
        });
    }

    /** 面板：编辑某个目标的判定词（csv，可为空表示任意回复即成功）。 */
    static void setKeywordsFor(long acc, String bot, String csv) {
        postEditTarget(acc, bot, (ts, i) -> {
            ts.get(i).keywords = Text.parseKeywords(csv);
            log("面板更新 " + bot + " 判定词：" + (csv.isEmpty() ? "（空）" : csv));
        });
    }

    /** 面板：手动触发账号识别（不等消息、不等定时）。 */
    static void refreshAccountsNow() {
        handler.post(() -> {
            refreshAccounts();
            ensureClientsRegistered();
        });
        log("面板触发立即识别账号");
    }

    /** 调度配置（定时时间/间隔/窗口）变化后重算所有目标的下次执行时间。
     *  已在今日签到的目标推到下一个周期，避免改配置导致当天重复签到；
     *  锚点已过时 computeNext 本身已指向明天，此时不再叠加一天（否则跳签）。
     *  遍历 ConfigStore 已落盘的账号键而非运行时识别列表——一次性迁移可能跑在
     *  账号识别完成之前，用运行时列表会漏算尚未识别账号的目标。 */
    static void rescheduleAll(String reason) {
        handler.post(() -> {
            try {
                long now = System.currentTimeMillis();
                long today = todayStartMs();
                long midnight = today + 86_400_000L;
                int n = 0;
                for (String key : ConfigStore.knownAccountKeys(appCtx)) {
                    List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                    boolean dirty = false;
                    for (ConfigStore.Target t : targets) {
                        if (!t.enabled || t.pauseUntil > now) continue;
                        long base = computeNext(now);
                        // 今日已签且 computeNext 给的是"今天还没到的锚点"→ 推到明天同一时间；
                        // computeNext 若已指向明天（今天锚点已过），保持不变
                        if (t.last >= today && base < midnight) base += 86_400_000L;
                        if (base != t.nextAt) {
                            t.nextAt = base;
                            dirty = true;
                            n++;
                        }
                    }
                    if (dirty) ConfigStore.save(appCtx, key, targets);
                }
                log("调度已重算（" + reason + "）：更新 " + n + " 个目标的下次执行时间");
            } catch (Throwable t) {
                logErr("rescheduleAll failed", t);
            }
        });
    }

    static void rescanNow() {
        handler.post(() -> {
            sym = null;
            userByTdlib.clear();
            tdlibByUser.clear();
            accountOrder.clear();
        });
        handler.postDelayed(() -> {
            refreshAccounts();
            startCycle(System.currentTimeMillis());
        }, 1000L);
        log("面板触发符号/账号重新发现");
    }

    static String hostVersionName() {
        try {
            return appCtx.getPackageManager().getPackageInfo(appCtx.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    // ==================== 调度 ====================

    static void tick() {
        try {
            if (ConfigStore.enabled(appCtx) && !scanning) {
                scanning = true;
                try {
                    startCycle(System.currentTimeMillis());
                } finally {
                    scanning = false;
                }
            }
            maybeDailySummary();
            flushPendingDeletes();
        } catch (Throwable t) {
            logErr("tick failed", t);
        }
        handler.postDelayed(SignEngine::tick, CHECK_PERIOD_MINUTES * 60_000L);
    }

    // ==================== 每日首次打开自动签到 ====================

    /** 本地日期键（yyyyMMdd）：首开补签的当日闸门。 */
    static String dayKeyNow() {
        return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.getDefault())
                .format(new java.util.Date());
    }

    /** 就绪账号数（已识别 userId 且有可用的 TDLib 实例）。 */
    static int readyAccountCount() {
        int n = 0;
        for (long uid : snapshotAccounts()) {
            if (tdlibByUser.get(uid) != null) n++;
        }
        return n;
    }

    /** 首开补签就绪重试间隔（冷启动时 Client 分批就绪，前紧后松，总窗口约 7 分钟）。 */
    static final long[] OPEN_RUN_RETRY_MS = {10_000L, 20_000L, 30_000L, 60_000L, 120_000L, 180_000L};
    static int openRunAttempt = 0;
    /** 排队闸门：防止频繁回前台叠加多条重试链。 */
    static final AtomicBoolean OPEN_RUN_QUEUED = new AtomicBoolean(false);

    /** 热路径：TGX 任一界面回到前台（Entry 的 Activity.onResume Hook 调用，任意线程）。
     *  只做廉价判定后排队，真正的就绪等待与执行在模块线程的 maybeBootSignIn。 */
    public static void onAppForeground(Object activity) {
        try {
            if (!MAIN_PROCESS || handler == null || appCtx == null) return;
            if (!ConfigStore.openRun(appCtx) || !ConfigStore.enabled(appCtx)) return;
            if (dayKeyNow().equals(prefs().getString("open_run_date", ""))) return;
            if (!OPEN_RUN_QUEUED.compareAndSet(false, true)) return;   // 已有等待链
            openRunAttempt = 0;
            try {
                handler.postDelayed(() -> maybeBootSignIn("打开 TGX"), 3_000L);
            } catch (Throwable t) {
                OPEN_RUN_QUEUED.set(false);
            }
        } catch (Throwable t) {
            logErr("onAppForeground failed", t);
        }
    }

    /** 每日首次打开自动补签：等账号/TDLib 就绪（有限重试）后，把「今日未签」的目标置为到期，
     *  交给 startCycle 统一排程（沿用 15 秒错峰与随机抖动）；今日已签的目标不重复。
     *  闸门写在 prefs（open_run_date），多进程启动/多次回前台都只跑一次。 */
    static void maybeBootSignIn(String trigger) {
        try {
            if (!MAIN_PROCESS || handler == null || appCtx == null) {
                OPEN_RUN_QUEUED.set(false);
                return;
            }
            if (!ConfigStore.openRun(appCtx) || !ConfigStore.enabled(appCtx)
                    || dayKeyNow().equals(prefs().getString("open_run_date", ""))) {
                OPEN_RUN_QUEUED.set(false);
                return;
            }
            if (readyAccountCount() == 0) {
                if (openRunAttempt < OPEN_RUN_RETRY_MS.length) {
                    long wait = OPEN_RUN_RETRY_MS[openRunAttempt++];
                    log("首次打开自动签到：账号/TDLib 未就绪，"
                            + (wait / 1000) + " 秒后重试（第 " + openRunAttempt + " 次）");
                    handler.postDelayed(() -> maybeBootSignIn(trigger), wait);
                } else {
                    log("首次打开自动签到：多次等待仍未就绪，本轮放弃（下次打开再试）");
                    OPEN_RUN_QUEUED.set(false);
                }
                return;
            }
            long now = System.currentTimeMillis();
            long today0 = todayStartMs();
            int due = 0, already = 0;
            for (long uid : snapshotAccounts()) {
                if (tdlibByUser.get(uid) == null) continue;
                String key = "u" + uid;
                List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                boolean dirty = false;
                for (ConfigStore.Target t : targets) {
                    if (!t.enabled || t.pauseUntil > now) continue;
                    if (t.pendingSince > 0) continue;              // 在途：等上一轮结论
                    if (t.last >= today0) { already++; continue; }  // 今日已签：不重复
                    if (t.nextAt > now) { t.nextAt = now; dirty = true; }
                    due++;
                }
                if (dirty) ConfigStore.save(appCtx, key, targets);
            }
            if (due == 0) {
                // 今日无待签：也记下日期，避免每次回前台重复判定
                prefs().edit().putString("open_run_date", dayKeyNow()).apply();
                log("首次打开自动签到（" + trigger + "）：今日无待签目标（已签 " + already + " 个）");
                OPEN_RUN_QUEUED.set(false);
                return;
            }
            log("首次打开自动签到（" + trigger + "）：今日未签 " + due + " 个目标，立即排程"
                    + (already > 0 ? "（已签 " + already + " 个不重复）" : ""));
            startCycle(now);
            // 排程成功后再记日期：startCycle 抛异常时留到下次重试（目标 nextAt 已置为到期，下个 tick 也会补上）
            prefs().edit().putString("open_run_date", dayKeyNow()).apply();
            OPEN_RUN_QUEUED.set(false);
        } catch (Throwable t) {
            OPEN_RUN_QUEUED.set(false);
            logErr("maybeBootSignIn failed", t);
        }
    }

    /** 每日摘要：每天首条 tick；账号/收藏夹未就绪时顺延到下一 tick（不吞摘要）。 */
    static void maybeDailySummary() {
        try {
            if (!ConfigStore.summaryEnabled(appCtx)) return;
            String today = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.getDefault())
                    .format(new java.util.Date());
            String last = prefs().getString("summary_date", "");
            if (today.equals(last)) return;
            // 就绪检查：任一账号未就绪则不标记日期，下一个 tick（15 分钟）重试
            boolean anyReady = false;
            for (long uid : knownAccounts()) {
                if (tdlibByUser.get(uid) != null && ownChatOf(uid) != null) {
                    anyReady = true;
                    break;
                }
            }
            if (!anyReady) {
                log("每日摘要顺延：账号/收藏夹尚未就绪");
                return;
            }
            prefs().edit().putString("summary_date", today).apply();
            long t0 = todayStartMs();
            for (long uid : knownAccounts()) {
                Object tdlib = tdlibByUser.get(uid);
                if (tdlib == null || ownChatOf(uid) == null) continue;
                List<ConfigStore.Target> targets = ConfigStore.load(appCtx, "u" + uid);
                int signed = 0, enabledN = 0;
                StringBuilder misses = new StringBuilder();
                for (ConfigStore.Target t : targets) {
                    if (!t.enabled || t.pauseUntil > System.currentTimeMillis()) continue;
                    enabledN++;
                    if (t.last >= t0) {
                        signed++;
                        prefs().edit().putInt(failDaysKey(uid, t.bot), 0).apply();
                    } else {
                        int fd = prefs().getInt(failDaysKey(uid, t.bot), 0) + 1;
                        prefs().edit().putInt(failDaysKey(uid, t.bot), fd).apply();
                        misses.append("· ").append(t.bot)
                                .append("（已连续 ").append(fd).append(" 天未签）\n");
                        if (fd == 3) {
                            sendToSaved(tdlib, uid, "[TGX自动签到] ⚠ 账号" + uid + " 的 " + t.bot
                                    + " 已连续 3 天未签到，请检查目标是否仍有效");
                        }
                    }
                }
                if (enabledN == 0) continue;
                StringBuilder sb = new StringBuilder();
                sb.append("[TGX自动签到] 每日摘要 · ").append(accTag(uid)).append('\n');
                sb.append("已签 ").append(signed).append('/').append(enabledN);
                if (misses.length() == 0) {
                    sb.append("，全部完成");
                } else {
                    sb.append("，未签：\n").append(misses);
                }
                notifyEvent(tdlib, uid, sb.toString());
            }
        } catch (Throwable t) {
            logErr("daily summary failed", t);
        }
    }

    static long todayStartMs() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    static String failDaysKey(long uid, String bot) {
        return "faildays_u" + uid + "_" + bot;
    }

    static long cycleMs() {
        return Math.max(1, ConfigStore.intervalHours(appCtx)) * 3_600_000L;
    }

    /** 失败退避阶梯（毫秒）：5m→15m→45m→2h→4h。 */
    static long backoffMs(int fails) {
        long[] ladder = {5 * 60_000L, 15 * 60_000L, 45 * 60_000L, 2 * 3_600_000L, 4 * 3_600_000L};
        int idx = Math.min(Math.max(fails, 1) - 1, ladder.length - 1);
        return ladder[idx];
    }

    /** FLOOD_WAIT_X 预编译正则（错误路径也避免每次重编译）。 */
    static final java.util.regex.Pattern FLOOD_WAIT_P =
            java.util.regex.Pattern.compile("FLOOD_WAIT_(\\d+)");

    /** 从 TdApi Error 里解析 FLOOD_WAIT_X（秒），没有返回 0。 */
    static long floodWaitSec(Object error) {
        try {
            String msg = String.valueOf(Reflect.getField(error, "message"));
            java.util.regex.Matcher m = FLOOD_WAIT_P.matcher(msg);
            if (m.find()) return Long.parseLong(m.group(1));
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    static int getFailCountFor(long accId, long chatId, String bot) {
        List<ConfigStore.Target> targets = ConfigStore.load(appCtx, "u" + accId);
        int idx = indexOfTarget(targets, chatId, bot);
        return idx >= 0 ? targets.get(idx).failCount : 1;
    }

    /** 执行期定位：先按 (chatId, bot) 精确匹配（同一群里可能有多个 bot 目标），
     *  再退到同 chatId（旧配置未记录 bot 名），最后退到同名 bot（未解析目标）。 */
    static int indexOfTarget(List<ConfigStore.Target> targets, long chatId, String bot) {
        if (chatId != 0L && bot != null && !bot.isEmpty()) {
            for (int i = 0; i < targets.size(); i++) {
                ConfigStore.Target t = targets.get(i);
                if (t.chatId == chatId && t.bot.equalsIgnoreCase(bot)) return i;
            }
        }
        if (chatId != 0L) {
            int i = ConfigStore.indexOfChat(targets, chatId);
            if (i >= 0) return i;
        }
        return ConfigStore.indexOf(targets, bot);
    }

    static void startCycle(long now) {
        try {
            handler.post(SignEngine::refreshAccounts);
            int scheduled = 0;
            for (long userId : snapshotAccounts()) {
                String key = "u" + userId;
                List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                boolean dirty = false;
                for (int i = 0; i < targets.size(); i++) {
                    ConfigStore.Target t = targets.get(i);
                    if (!t.enabled) continue;
                    if (t.pauseUntil > now) continue;
                    long makeupMs = Math.max(1, ConfigStore.makeupHours(appCtx)) * 3_600_000L;
                    if (t.nextAt > 0 && now - t.nextAt > makeupMs) {
                        t.nextAt = now + 60 * 60_000L;
                        dirty = true;
                        log(accTag(userId) + " " + t.bot + " 超过补签截止（"
                                + ConfigStore.makeupHours(appCtx) + " 小时），本轮跳过");
                        continue;
                    }
                    if (t.pendingSince > 0 && now - t.pendingSince > REPLY_TIMEOUT_MS) {
                        // 发出后超时无结论：宽松模式按成功计，否则计失败进退避，避免静默 bot 无限重发
                        t.pendingSince = 0L;
                        t.pendingMsgId = 0L;
                        dirty = true;
                        if (ConfigStore.lenient(appCtx)) {
                            t.last = now;
                            t.successCount++;
                            t.failCount = 0;
                            t.nextAt = computeNext(now);
                            log(accTag(userId) + " " + t.bot + " 宽松模式：超时无回复，按成功计");
                        } else {
                            t.failCount = t.failCount + 1;
                            long delay = backoffMs(t.failCount);
                            t.nextAt = now + delay;
                            log(accTag(userId) + " " + t.bot + " 回复超时无结论，按失败计（"
                                    + t.failCount + "），退避 " + (delay / 60000) + " 分钟");
                        }
                        continue;
                    }
                    if (t.pendingSince > 0) continue;
                    if (now < t.nextAt) continue;
                    // 每日重置失败计数：历史上失败过但今日还没签的目标，每个周期重新获得重试额度
                    if (t.failCount > 0 && t.last < todayStartMs()) {
                        t.failCount = 0;
                        dirty = true;
                    }
                    t.nextAt = now + 10 * 60_000L; // 在途锁
                    dirty = true;
                    final long uid = userId;
                    final String botKey = t.bot;
                    final long chatKey = t.chatId;
                    long delay = scheduled * TARGET_SPACING_SECONDS * 1000L
                            + (long) (Math.random() * TARGET_JITTER_SECONDS * 1000L);
                    // 用 (bot, chatId) 作为执行键而非列表下标：期间增删/重排目标不会错位命中其他目标
                    handler.postDelayed(() -> runTarget(uid, botKey, chatKey), delay);
                    scheduled++;
                }
                if (dirty) ConfigStore.save(appCtx, key, targets);
            }
            if (scheduled == 0) {
                log("本轮无到期目标（已知账号 " + accountOrder.size() + " 个）");
            } else {
                log("已为 " + scheduled + " 个目标排程签到");
            }
        } catch (Throwable t) {
            logErr("startCycle failed", t);
        }
    }

    /** 执行一个目标：按 (bot, chatId) 键定位——排程到执行之间目标被删/重排也不会错位。 */
    static void runTarget(long userId, String bot, long chatId) {
        try {
            Object tdlib = tdlibByUser.get(userId);
            if (tdlib == null) {
                log("userId=" + userId + " 的 TDLib 实例不可用，跳过");
                return;
            }
            String key = "u" + userId;
            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
            int tgtIdx = indexOfTarget(targets, chatId, bot);
            if (tgtIdx < 0) {
                log(accTag(userId) + " 目标 " + bot + " 已被删除，跳过本次执行");
                return;
            }
            ConfigStore.Target t = targets.get(tgtIdx);

            if (!t.btnData.isEmpty()) {
                // 按钮型目标（用户手动点过一次学会的）：优先按压已学按钮，无票据则发命令换新键盘
                if (t.lastMsgId > 0) {
                    pressStoredButton(tdlib, userId, t);
                } else if (t.chatId < 0 && t.command.isEmpty()) {
                    // 群按钮目标没有票据：不发任何消息，退避 6 小时等 bot 发新键盘
                    log(accTag(userId) + " " + t.bot + " 群按钮目标暂无可用票据，等待新按钮消息");
                    setNextAtFor(userId, t.chatId, t.bot, System.currentTimeMillis() + 6 * 3_600_000L);
                } else {
                    sendCommandText(tdlib, userId, t, t.command.isEmpty() ? "/start" : t.command);
                }
                return;
            }
            if (t.chatId == 0L) {
                resolveBotAndSend(tdlib, userId, t);
            } else {
                sendCommandText(tdlib, userId, t, t.command);
            }
        } catch (Throwable t) {
            logErr("runTarget(" + userId + "," + bot + ") failed", t);
        }
    }

    // ==================== 更新流处理 ====================

    static void dispatchUpdate(Object tdlib, Object update) {
        try {
            ensureCtors();
            int c = Reflect.ctor(update);
            if (c == CTOR_UPDATE_AUTH_STATE) {
                // 登录就绪即时重验身份：官方 Tdlib 重登会 newClient() 换 Client，
                // 同一槽位可能已换成一个不同的 Telegram 账号（映射过期会归错账号）
                Object st = Reflect.getField(update, "authorizationState");
                if (st != null && Reflect.ctor(st) == CTOR_AUTH_STATE_READY) {
                    final Object ftd = tdlib;
                    handler.post(() -> {
                        try {
                            verifyIdentity(ftd, "登录就绪");
                        } catch (Throwable t) {
                            logErr("auth-ready 身份重验失败", t);
                        }
                    });
                }
                return;
            }
            if (c == CTOR_UPDATE_MESSAGE_CONTENT) {
                // bot 把占位消息编辑成结果：编辑后重新判定
                final long chatId = Reflect.getLong(update, "chatId");
                final long msgId = Reflect.getLong(update, "messageId");
                Object nc = Reflect.getField(update, "newContent");
                String text = null;
                if (nc != null && Reflect.ctor(nc) == CTOR_MESSAGE_TEXT) {
                    Object ft = Reflect.getField(nc, "text");
                    text = ft != null ? String.valueOf(Reflect.getField(ft, "text")) : null;
                }
                if (text != null) {
                    final String ftext = text;
                    handler.post(() -> handleEditedMessage(tdlib, chatId, msgId, ftext));
                }
                return;
            }
            if (c != CTOR_UPDATE_NEW_MESSAGE) return;
            Object msg = Reflect.getField(update, "message");
            if (msg == null) return;
            handler.post(() -> handleNewMessage(tdlib, msg));
        } catch (Throwable t) {
            logErr("dispatchUpdate failed", t);
        }
    }

    static volatile long lastScanFailAt = 0L;

    /** Hook 回调统一入口：thisObject/args 由具体 API 的 Hook 提供。 */
    public static void onUpdateHookFired(Object thisObject, Object[] args) {
        try {
            ensureCtors();
            // 符号未就绪：把首次扫描放到后台线程，避免阻塞宿主 TDLib 派发线程
            if (sym == null) {
                if (System.currentTimeMillis() - lastScanFailAt > 60_000L) {
                    lastScanFailAt = System.currentTimeMillis();
                    handler.post(() -> {
                        try {
                            resolveSymbols();
                        } catch (Throwable t) {
                            logErr("后台符号扫描失败（下一条更新再试）", t);
                        }
                    });
                }
                return;
            }
            Symbols s = sym;
            Class<?> updateCls = UPDATE_CLS_CACHE;
            if (updateCls == null) {
                updateCls = loader.loadClass(TD_UPDATE_CLS);
                UPDATE_CLS_CACHE = updateCls;
            }
            Object update = null;
            if (args != null) {
                for (Object a : args) {
                    if (a != null && updateCls.isInstance(a)) {
                        update = a;
                        break;
                    }
                }
            }
            if (update == null) return;
            Object tdlib = s.tdlibCls.isInstance(thisObject)
                    ? thisObject : tdlibFromContainer(thisObject, s);
            if (tdlib == null) return;
            if (!userByTdlib.containsKey(tdlib)) registerTdlib(tdlib);
            dispatchUpdate(tdlib, update);
        } catch (Throwable t) {
            logErr("onUpdateHookFired failed", t);
        }
    }

    /** 从容器对象（如 ClientHolder）里找 Tdlib 实例字段。 */
    static Object tdlibFromContainer(Object o, Symbols s) {
        if (o == null) return null;
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v != null && s.tdlibCls.isInstance(v)) return v;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

/** bot 编辑消息后重新判定（占位 → 结果）。
     *  群内编辑消息不带 sender：先取回该消息确认发送者是目标 bot 才判定，
     *  防止群友编辑任意消息被误当成本次签到结果；私聊只有一个对话对象，直接判。 */
    static void handleEditedMessage(Object tdlib, long chatId, long msgId, String text) {
        try {
            long accId = accountKey(tdlib);
            if (accId <= 0) return;
            if (chatId >= 0) {
                judgeEditedText(tdlib, accId, chatId, text, null);
                return;
            }
            try {
                Object getMsg = loader.loadClass("org.drinkless.tdlib.TdApi$GetMessage")
                        .getConstructor(long.class, long.class).newInstance(chatId, msgId);
                boolean sent = sendFn(tdlib, getMsg, res -> handler.post(() -> {
                    try {
                        if (res == null || Reflect.ctor(res) == CTOR_ERROR) return;   // 取不回：宁可漏判不误判
                        Object[] snd = Learning.senderOf(res);
                        if (snd == null || ((Number) snd[0]).intValue() != 1) return;
                        String un = cachedUsername(tdlib, ((Number) snd[1]).longValue());
                        if (un == null || un.isEmpty()) return;   // 未缓存/非 bot：不判
                        judgeEditedText(tdlib, accId, chatId, text, "@" + un);
                    } catch (Throwable t) {
                        logErr("edit-verify failed", t);
                    }
                }));
                if (!sent) return;
            } catch (Throwable t) {
                logErr("edit-verify send failed", t);
            }
        } catch (Throwable t) {
            logErr("handleEditedMessage failed", t);
        }
    }

    /** 编辑消息的文本判定：senderBot 非空时只判该 bot 的目标（群内多 bot 不串判）。 */
    private static void judgeEditedText(Object tdlib, long accId, long chatId, String text, String senderBot) {
        try {
            String key = "u" + accId;
            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
            boolean dirty = false;
            long now = System.currentTimeMillis();
            for (int i = 0; i < targets.size(); i++) {
                ConfigStore.Target t = targets.get(i);
                if (t.chatId != chatId) continue;
                if (senderBot != null && !t.bot.equalsIgnoreCase(senderBot)) continue;
                if (t.pendingSince <= 0) continue;
                t.pendingSince = 0L;
                t.pendingMsgId = 0L;
                dirty = true;
                boolean ok = !Text.looksLikeFailure(text) && (t.keywords.isEmpty()
                        ? (text != null && !text.isEmpty())
                        : (text != null && Text.containsAny(text, t.keywords)));
                if (ok) {
                    markDone(targets, i, now);
                    notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + t.bot
                            + " 签到成功（编辑消息判定）： " + Text.firstLine(text));
                } else {
                    int fails = getFailCount(targets, i) + 1;
                    setFailCount(targets, i, fails);
                    Diag.addToUnk(accId, t.bot, text);
                    setNextAt(targets, i, now + backoffMs(fails));
                }
            }
            if (dirty) ConfigStore.save(appCtx, key, targets);
        } catch (Throwable t) {
            logErr("judgeEditedText failed", t);
        }
    }

    /** 命令前缀严格匹配：/sign 后必须是空白或结尾（防 /signal、/sign123 误命中）。 */
    static boolean isSignCommand(String trimmedLower) {
        if (!trimmedLower.startsWith(CMD_PREFIX)) return false;
        if (trimmedLower.length() == CMD_PREFIX.length()) return true;
        char next = trimmedLower.charAt(CMD_PREFIX.length());
        return next == ' ' || next == '\n' || next == '\t' || next == '\u3000';
    }

    static void handleNewMessage(Object tdlib, Object msg) {
        try {
            final long accId = accountKey(tdlib);
            boolean outgoing = Reflect.getBool(msg, "isOutgoing");
            long chatId = Reflect.getLong(msg, "chatId");

            if (outgoing) {
                final String text = messageText(msg);
                if (text == null) return;
                final String trimmedLower = text.trim().toLowerCase(java.util.Locale.ROOT);
                if (!isSignCommand(trimmedLower)) {
                    // 命令式签到学习：自己在群里发过 /命令@bot 的，视为该群该 bot 的签到方式
                    // （不是模块 /sign 命令——后者以 /sign+空白 开头，不会进到这里）
                    if (accId > 0) {
                        if (chatId < 0) {
                            Learning.maybeLearnGroupCommand(tdlib, accId, chatId, text.trim(), msg);
                        } else if (chatId > 0) {
                            // 私聊：给 bot 手动发过「签到」等签到指令 → 学成该 bot 的每日命令签到
                            Learning.maybeLearnPrivateCommand(tdlib, accId, chatId, text.trim(), msg);
                        }
                    } else {
                        registerTdlib(tdlib);   // 身份未就绪：补发 GetMe，本条学习先忽略
                    }
                    return;
                }
                final String cmd = text.trim();
                final String lowerCmd = cmd.toLowerCase(java.util.Locale.ROOT);
                if (lowerCmd.equals(CMD_PREFIX) || lowerCmd.equals(CMD_PREFIX + " panel")
                        || lowerCmd.equals(CMD_PREFIX + "面板")) {
                    openPanelFor(accId);
                    return;
                }
                showInjectToast("TGX自动签到 收到命令");
                if (accId > 0) {
                    // 配置命令：仅当消息确实发在自己的收藏夹
                    Long own = ownChatOf(accId);
                    if (own != null && own > 0 && own != chatId) return;
                    if (own == null) {
                        learnOwnChatThen(tdlib, accId, chatId, () -> Commands.doCommand(tdlib, accId, cmd));
                    } else {
                        Commands.doCommand(tdlib, accId, cmd);
                    }
                } else {
                    // 身份未就绪：先 GetMe，命中后再执行
                    withIdentity(tdlib, new IdentityCallback() {
                        @Override public void onReady(long userId) {
                            Long own = ownChatOf(userId);
                            if (own != null && own > 0 && own != chatId) return;
                            if (own == null) {
                                learnOwnChatThen(tdlib, userId, chatId, () -> Commands.doCommand(tdlib, userId, cmd));
                            } else {
                                Commands.doCommand(tdlib, userId, cmd);
                            }
                        }
                        @Override public void onUnavailable(String reason) {
                            logErr("处理 /sign 命令时账号未就绪：" + reason, null);
                        }
                    });
                }
                return;
            }

            // 机器人回复捕获（仅处理已知账号）
            if (accId > 0) handleBotReply(tdlib, accId, msg, chatId);
        } catch (Throwable t) {
            logErr("handleNewMessage failed", t);
        }
    }

    private interface IdentityCallback {
        void onReady(long userId);

        void onUnavailable(String reason);
    }

    static void withIdentity(Object tdlib, IdentityCallback cb) {
        long id = accountKey(tdlib);
        if (id > 0) {
            cb.onReady(id);
            return;
        }
        registerTdlib(tdlib);
        // 稍后重试一次（GetMe 在途）
        handler.postDelayed(() -> {
            long id2 = accountKey(tdlib);
            if (id2 > 0) cb.onReady(id2);
            else cb.onUnavailable("GetMe 未完成");
        }, 5000L);
    }

    static Long ownChatOf(long userId) {
        Long cached = ownChatByUser.get(userId);
        if (cached != null && cached > 0) return cached;
        long stored = prefs().getLong("ownchat_u" + userId, 0L);
        if (stored > 0) {
            ownChatByUser.put(userId, stored);
            return stored;
        }
        return null;
    }

    /** 首次收到命令时学习收藏夹 chatId：getChat 验证「与自己的私聊」后落盘，验证通过才执行回调。 */
    static void learnOwnChatThen(Object tdlib, long userId, long chatId, Runnable action) {
        try {
            Object getChat = loader.loadClass("org.drinkless.tdlib.TdApi$GetChat")
                    .getConstructor(long.class).newInstance(chatId);
            final boolean[] okFlag = {false};
            sendFn(tdlib, getChat, result -> {
                try {
                    if (result != null && Reflect.ctor(result) == Reflect.ctorOf("org.drinkless.tdlib.TdApi$Chat")) {
                        Object type = Reflect.getField(result, "type");
                        if (type != null && Reflect.ctor(type) == CTOR_CHAT_TYPE_PRIVATE
                                && Reflect.getLong(type, "userId") == userId) {
                            okFlag[0] = true;
                        }
                    }
                    if (okFlag[0]) {
                        prefs().edit().putLong("ownchat_u" + userId, chatId).apply();
                        ownChatByUser.put(userId, chatId);
                        log(accTag(userId) + " 收藏夹 chatId 已记录: " + chatId);
                    } else {
                        log(accTag(userId) + " 命令所在聊天非收藏夹（chatId=" + chatId + "），命令已丢弃");
                    }
                } catch (Throwable t) {
                    logErr("learnOwnChat failed", t);
                }
                // 仅当确认是收藏夹才执行命令；非收藏夹（或校验失败）直接丢弃，防止任意聊天误触发
                if (okFlag[0]) {
                    action.run();
                }
            });
        } catch (Throwable t) {
            logErr("learnOwnChat send failed（命令丢弃）", t);
        }
    }

    static void handleBotReply(Object tdlib, long accId, Object msg, long chatId) {
        String key = "u" + accId;
        List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
        // 零点击：私聊 bot 发来带「签到」按钮的新消息 → 自动学习并立即按压（不用先手动点）
        // 复用本次已加载的目标列表做去重判断，免去每条消息二次解析 JSON；目标为空时直接返回
        Learning.maybeAutoLearn(tdlib, accId, msg, chatId, targets);
        // 群回复键盘/纯文本：机器人对「我们刚发的签到文本」有回复 → 学成该群该 bot 的命令签到
        Learning.maybeLearnGroupTextReply(tdlib, accId, msg, chatId);
        if (targets.isEmpty()) return;
        boolean dirty = false;
        long now = System.currentTimeMillis();
        long replyToId = replyToMessageId(msg);

        for (int i = 0; i < targets.size(); i++) {
            ConfigStore.Target t = targets.get(i);
            if (t.chatId != chatId) continue;

            String text = messageText(msg);
            Object keyboard = inlineKeyboard(msg);

            // 按钮型目标：bot 每次发新键盘（含主动推送）都刷新票据，保证次日能直接按压最新消息；
            // 克隆目标（只有文案、无票据）也从 bot 主动消息里升级为有票据状态
            boolean wantsTicket = !t.btnData.isEmpty() || (!t.btnText.isEmpty() && chatId > 0);
            if (keyboard != null && wantsTicket && allowRefresh(accId, chatId)) {
                BtnHit refresh = null;
                if (!t.btnData.isEmpty()) {
                    byte[] oldData = decodeB64(t.btnData);
                    if (oldData == null) {
                        // 历史脏数据：清掉票据，避免每次解析抛异常中断整个处理
                        t.btnData = "";
                        dirty = true;
                        log(accTag(accId) + " " + t.bot + " 按钮数据损坏，已清除票据");
                    } else {
                        refresh = findButtonByData(keyboard, oldData);
                    }
                }
                // 按文案兑底只在私聊做：群里同文案的其他消息会把票据挂错消息
                if (refresh == null && chatId > 0 && !t.btnText.isEmpty()) {
                    refresh = findButtonByText(keyboard, t.btnText);
                }
                if (refresh != null) {
                    long mid = Reflect.getLong(msg, "id");
                    if (mid != t.lastMsgId) {
                        t.lastMsgId = mid;
                        dirty = true;
                        log(accTag(accId) + " " + t.bot + " 按钮票据刷新为消息 id=" + mid);
                    }
                    t.btnRow = refresh.row;
                    t.btnCol = refresh.col;
                    t.btnText = refresh.text;
                    if (refresh.data != null) {
                        t.btnData = android.util.Base64.encodeToString(
                                refresh.data, android.util.Base64.NO_WRAP);
                    }
                }
            }

            // ---- 多步确认（v1.0.7）：bot 对本次签到要求「确认」（如「请确认签到」+ [确认] 按钮）→
            //      直接按压确认按钮；不把确认按钮存成票据（它是临时的，存下来明天必失效），
            //      也防止「请确认签到」这类中间消息被当成签到成功（旧版会误判）
            if (ConfigStore.autoLearn(appCtx) && t.last < todayStartMs()
                    && getFailCount(targets, i) < 3) {
                long msgDate2 = Reflect.getLong(msg, "date") * 1000L;
                boolean fresh2 = msgDate2 > 0 && System.currentTimeMillis() - msgDate2 < 10 * 60_000L;
                boolean strongPress = replyToId != 0 && replyToId == t.pendingMsgId;
                boolean inPendingWin = t.pendingSince > 0
                        && System.currentTimeMillis() - t.pendingSince <= REPLY_TIMEOUT_MS;
                String msgText = text;
                boolean confirmReq = Learning.isConfirmRequestText(msgText);
                boolean confirmCtx = strongPress
                        || (inPendingWin && (t.chatId > 0 || confirmReq));
                if (fresh2 && confirmCtx) {
                    BtnHit chit = keyboard != null ? Learning.confirmLikeButton(keyboard) : null;
                    // 没有「回复指向我们的命令」时加严：消息正文或按钮文案须带签到词（「确认签到」），
                    // 防止私聊里 bot 顺带发来的无关「确认」按钮被误按并误判成功
                    boolean chitSigned = chit != null && Text.isSignButtonText(chit.text);
                    if (chit != null && (strongPress || confirmReq || chitSigned)) {
                        long mid = Reflect.getLong(msg, "id");
                        log(accTag(accId) + " " + t.bot + " 多步确认：按压「" + chit.text + "」（消息 id=" + mid + "）");
                        // 后续 bot 的成功回复多半指向这条确认消息：把 pending 指过去，保证能判定结果
                        t.pendingMsgId = mid;
                        t.pendingSince = System.currentTimeMillis();
                        dirty = true;
                        ConfigStore.save(appCtx, key, targets);
                        // 保留已学票据字段（确认按钮只是本次流程用）
                        pressButton(tdlib, accId, t.bot,
                                new BtnHit(chit.data, t.btnData.isEmpty() ? "" : t.btnText, t.btnRow, t.btnCol),
                                chatId, mid);
                        return;
                    }
                    if (confirmReq) {
                        // 要求确认但没给出可按压按钮：不计成功/失败，保持等待下一轮
                        log(accTag(accId) + " " + t.bot + " bot 要求确认但没有可按压按钮，保持等待");
                        notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + t.bot
                                + " 提示需要确认签到，但消息里没有可点的按钮；若你有手动步骤请先手动完成一次");
                        if (dirty) ConfigStore.save(appCtx, key, targets);
                        return;
                    }
                }
            }

            // 目标已存在但尚未绑定按钮：bot 消息里出现签到类按钮就自动绑定并立即按压
            // （群里不用再手点一次；命令式目标也会自动升级为按钮式）
            if (keyboard != null && t.btnData.isEmpty() && t.btnText.isEmpty()
                    && ConfigStore.autoLearn(appCtx)) {
                long msgDate = Reflect.getLong(msg, "date") * 1000L;
                boolean fresh = msgDate > 0 && System.currentTimeMillis() - msgDate < 30 * 60_000L;
                BtnHit autoHit = fresh ? Learning.signLikeButton(keyboard) : null;
                if (autoHit != null) {
                    // 命令式目标的「确认签到」按钮不存为票据（临时按钮，存了明天必失效），
                    // 只在确认上下文里按压（见上方多步确认块）
                    if (!t.command.isEmpty() && Learning.isConfirmButtonText(autoHit.text)) {
                        log(accTag(accId) + " " + t.bot + " 「" + autoHit.text
                                + "」是确认按钮，不存为票据，等确认上下文再按");
                        continue;
                    }
                    long mid = Reflect.getLong(msg, "id");
                    t.btnData = android.util.Base64.encodeToString(autoHit.data, android.util.Base64.NO_WRAP);
                    t.lastMsgId = mid;
                    t.btnText = autoHit.text;
                    t.btnRow = autoHit.row;
                    t.btnCol = autoHit.col;
                    t.pendingSince = 0L;
                    t.pendingMsgId = 0L;
                    dirty = true;
                    log(accTag(accId) + " " + t.bot + " 自动绑定签到按钮「" + autoHit.text
                            + "」（chatId=" + chatId + "）");
                    ConfigStore.save(appCtx, key, targets);  // 先落盘再按压
                    // 今日已签则不重复按压（群里人多时消息很多，只靠这条限制防反复触发）
                    if (t.last >= todayStartMs()) {
                        log(accTag(accId) + " " + t.bot + " 今日已签，只更新按钮票据，不再按压");
                        return;
                    }
                    if (getFailCount(targets, i) >= 3) {
                        log(accTag(accId) + " " + t.bot + " 今日失败已达上限，不再自动按压");
                        return;
                    }
                        pressButton(tdlib, accId, t.bot, autoHit, chatId, mid);
                    return;
                }
            }

            if (t.learn) {
                t.learn = false;
                t.pendingSince = 0L;
                t.pendingMsgId = 0L;
                dirty = true;
                if (keyboard != null) {
                    List<String> lines = describeKeyboard(keyboard);
                    StringBuilder sb = new StringBuilder("[TGX自动签到] " + accTag(accId)
                            + " " + t.bot + " 的按钮清单，用 " + CMD_PREFIX + " btn " + t.bot + " 行:列 学习：\n");
                    for (String line : lines) sb.append(line).append('\n');
                    sendToSaved(tdlib, accId, sb.toString());
                } else {
                    sendToSaved(tdlib, accId, "[TGX自动签到] " + t.bot + " 的回复里没有内联键盘，无需学习按钮");
                }
                continue;
            }

            boolean strongMatch = replyToId != 0 && replyToId == t.pendingMsgId;
            // 群目标（chatId<0）无判定词时不能「任意回复即成功」：群内闲聊也会命中，
            // 必须回复指向我们的命令消息（strongMatch）才判定。
            boolean groupLike = t.chatId < 0;
            // 先排除「不在等待结果」的群消息：避免为每条群聊消息都去查询发送者
            if (t.pendingSince <= 0 && !strongMatch) continue;
            if (!strongMatch && now - t.pendingSince > REPLY_TIMEOUT_MS) {
                t.pendingSince = 0L;
                t.pendingMsgId = 0L;
                dirty = true;
                continue;
            }
            // 群内非「回复我们」的消息：只认目标 bot 自己发的（群友/其它 bot 说「签到成功」不能算数）
            if (groupLike && !strongMatch) {
                Object[] snd = Learning.senderOf(msg);
                if (snd == null || ((Number) snd[0]).intValue() != 1) continue;
                String un = cachedUsername(tdlib, ((Number) snd[1]).longValue());
                if (un == null) continue;   // 用户名未缓存（已排队查询）：本条跳过，下条再判
                if (un.isEmpty() || !t.bot.equalsIgnoreCase("@" + un)) continue;
            }
            // 群内消息已确认来自目标 bot（sender 校验），且处于本次 pending 窗口：
            // 不再额外要求「回复引用我们的命令」——很多 bot 不引用也能回复成功

            t.pendingSince = 0L;
            t.pendingMsgId = 0L;
            dirty = true;

            if ((t.btnRow >= 0 || !t.btnText.isEmpty()) && keyboard != null) {
                BtnHit hit = findButton(keyboard, t.btnRow, t.btnCol, t.btnText);
                if (hit != null) {
                    t.lastMsgId = Reflect.getLong(msg, "id");
                    t.btnRow = hit.row;
                    t.btnCol = hit.col;
                    t.btnText = hit.text;
                    if (hit.data != null) {
                        t.btnData = android.util.Base64.encodeToString(
                                hit.data, android.util.Base64.NO_WRAP);
                    }
                    // 先把票据与 pending 落盘，再发请求：异步回调里的 markDone 不会与本地保存竞争
                    ConfigStore.save(appCtx, key, targets);
                    pressButton(tdlib, accId, t.bot, hit, chatId, Reflect.getLong(msg, "id"));
                    return;
                }
                if (!t.btnData.isEmpty() || !t.btnText.isEmpty()) {
                    // 按钮型目标：键盘里确实没有那个按钮，不能再落到关键词判定（会误判成失败）
                    int fails = getFailCount(targets, i) + 1;
                    setFailCount(targets, i, fails);
                    long delay = backoffMs(fails);
                    setNextAt(targets, i, now + delay);
                notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + t.bot
                        + "：这次键盘里没有按钮「" + t.btnText + "」，" + (delay / 60000)
                        + " 分钟后重试。若 bot 改了按钮文案，请再点一次对应按钮重新学习");
                    continue;
                }
                notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + t.bot
                        + "：键盘里找不到按钮 " + t.btnRow + ":" + t.btnCol + "（"
                        + t.btnText + "），本轮未按压。用 " + CMD_PREFIX + " learn " + t.bot + " 重新学习");
            }

            boolean ok;
            if (Text.looksLikeFailure(text)) {
                // 「签到失败」这类回复即使命中判定词/任意回复，也不能算成功
                ok = false;
            } else if (t.keywords.isEmpty()) {
                ok = text != null && !text.isEmpty();
            } else {
                ok = text != null && Text.containsAny(text, t.keywords);
            }
            if (ok) {
                markDone(targets, i, now);
                notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + t.bot
                        + " 签到成功： " + Text.firstLine(text));
            } else {
                int fails = getFailCount(targets, i) + 1;
                setFailCount(targets, i, fails);
                Diag.addToUnk(accId, t.bot, text);
                if (fails >= MAX_FAIL_PER_CYCLE) {
                    markDone(targets, i, now);
                    notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + t.bot
                            + " 连续 " + fails + " 次未匹配关键词，本轮放弃。回复：" + Text.firstLine(text));
                } else {
                    long delay = backoffMs(fails);
                    setNextAt(targets, i, now + delay);
                    notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + t.bot
                            + " 未匹配关键词，" + (delay / 60000) + " 分钟后重试（" + fails + "/"
                            + MAX_FAIL_PER_CYCLE + "）。回复：" + Text.firstLine(text));
                }
            }
        }
        if (dirty) ConfigStore.save(appCtx, key, targets);
    }

    /** 群内发送者 userId → @username 缓存（"" = 不是 bot/查不到；键缺失 = 未知，已排队查询）。
     *  群消息判定用它确认「这条回复确实来自目标 bot」，避免群友或其他 bot 的消息被当成功。 */
    static final Map<Long, String> USERNAME_CACHE =
            Collections.synchronizedMap(new HashMap<Long, String>());

    static String cachedUsername(Object tdlib, long userId) {
        if (USERNAME_CACHE.containsKey(userId)) {
            String v = USERNAME_CACHE.get(userId);
            return v == null ? null : v;
        }
        try {
            Object getUser = loader.loadClass("org.drinkless.tdlib.TdApi$GetUser")
                    .getConstructor(long.class).newInstance(userId);
            sendFn(tdlib, getUser, res -> {
                String val = "";
                try {
                    if (res != null && Reflect.ctor(res) != CTOR_ERROR) {
                        Object ut = Reflect.getField(res, "type");
                        boolean isBot = ut != null && Reflect.ctor(ut) == CTOR_USER_TYPE_BOT;
                        Object un = Reflect.getField(res, "username");
                        if (isBot && un instanceof String) val = (String) un;
                    }
                } catch (Throwable ignored) {
                }
                USERNAME_CACHE.put(userId, val);
            });
        } catch (Throwable t) {
            USERNAME_CACHE.put(userId, "");
        }
        return null;   // 首次遇到：本条跳过，下条消息即可用
    }

    static void pressButton(Object tdlib, long accId, String bot,
                                    BtnHit hit, long chatId, long messageId) {
        try {
            Class<?> payloadCls = loader.loadClass("org.drinkless.tdlib.TdApi$CallbackQueryPayloadData");
            Object payload = payloadCls.getConstructor(byte[].class).newInstance((Object) hit.data);
            Object fn = loader.loadClass("org.drinkless.tdlib.TdApi$GetCallbackQueryAnswer")
                    .getConstructor(long.class, long.class,
                            loader.loadClass("org.drinkless.tdlib.TdApi$CallbackQueryPayload"))
                    .newInstance(chatId, messageId, payload);
            sendFn(tdlib, fn, result -> {
                try {
                    if (Reflect.ctor(result) == CTOR_ERROR) {
                        long fw = floodWaitSec(result);
                        final long delay = fw > 0 ? (fw + 5) * 1000L
                                : backoffMs(Math.max(1, getFailCountFor(accId, chatId, bot)));
                        if (fw > 0) log(accTag(accId) + " " + bot + " FLOOD_WAIT " + fw + " 秒，顺延重试");
                        handler.post(() -> setNextAtFor(accId, chatId, bot, System.currentTimeMillis() + delay));
                        notifyEvent(tdlib, accId, "[TGX自动签到] " + bot + " 按钮按压失败："
                                + Reflect.errorText(result) + "，" + (delay / 60000) + " 分钟后重试");
                    } else if (Reflect.ctor(result) == CTOR_CALLBACK_ANSWER) {
                        String answer = (String) Reflect.getField(result, "text");
                        handler.post(() -> markDoneFor(accId, chatId, bot, hit.text, hit.row, hit.col));
                        notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + bot
                                + " 已按压按钮（" + hit.text + "）"
                                + (Text.isBlank(answer) ? "" : "，弹窗：" + Text.firstLine(answer)));
                    }
                } catch (Throwable ex) {
                    logErr("pressButton result failed", ex);
                }
            });
            log(accTag(accId) + " 已按压 " + bot + " 按钮 " + hit.row + ":" + hit.col + " [" + hit.text + "]");
        } catch (Throwable ex) {
            logErr("pressButton failed", ex);
        }
    }

    // ==================== 配置命令 ====================




    // ==================== 发送与解析 ====================

    static void resolveBotAndSend(Object tdlib, long accId, ConfigStore.Target t) {
        String username = t.bot.startsWith("@") ? t.bot.substring(1) : t.bot;
        // 「群:标题」「频道:标题」目标：用户名不存在，改为按标题在服务器上搜索会话
        if (t.bot.startsWith("群:") || t.bot.startsWith("频道:")) {
            resolveByTitle(tdlib, accId, t, t.bot.substring(t.bot.indexOf(':') + 1));
            return;
        }
        try {
            Object fn = loader.loadClass("org.drinkless.tdlib.TdApi$SearchPublicChat")
                    .getConstructor(String.class).newInstance(username);
            sendFn(tdlib, fn, result -> {
                try {
                    if (Reflect.ctor(result) == CTOR_ERROR) {
                        log(accTag(accId) + " 解析 " + t.bot + " 失败: " + Reflect.errorText(result));
                        setNextAtFor(accId, t.chatId, t.bot, System.currentTimeMillis() + RETRY_DELAY_MS);
                        return;
                    }
                    Object type = Reflect.getField(result, "type");
                    if (type == null) {
                        rejectResolve(tdlib, accId, t.bot, "拿不到会话类型");
                        return;
                    }
                    int typeCtor = Reflect.ctor(type);
                    if (typeCtor == CTOR_CHAT_TYPE_BASIC_GROUP || typeCtor == CTOR_CHAT_TYPE_SUPERGROUP) {
                        // 群/超级群签到目标：落 chatId 后直接发送（回复判定按群内消息走）
                        final long chatId = Reflect.getLong(result, "id");
                        handler.post(() -> {
                            String key = "u" + accId;
                            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                            int idx = indexOfUnresolved(targets, t.bot);
                            if (idx >= 0) {
                                targets.get(idx).chatId = chatId;
                                ConfigStore.save(appCtx, key, targets);
                                log(accTag(accId) + " 群签到目标 " + t.bot + " -> chatId=" + chatId);
                                sendCommandText(tdlib, accId, targets.get(idx),
                                        triggerText(targets.get(idx)));
                            }
                        });
                        return;
                    }
                    if (typeCtor != CTOR_CHAT_TYPE_PRIVATE) {
                        rejectResolve(tdlib, accId, t.bot, "既不是 bot 会话也不是群聊");
                        return;
                    }
                    long botUserId = Reflect.getLong(type, "userId");
                    if (botUserId == 0L) {
                        rejectResolve(tdlib, accId, t.bot, "拿不到对方 userId");
                        return;
                    }
                    final long chatId = Reflect.getLong(result, "id");
                    Object getUser = loader.loadClass("org.drinkless.tdlib.TdApi$GetUser")
                            .getConstructor(long.class).newInstance(botUserId);
                    sendFn(tdlib, getUser, user -> {
                        try {
                            if (Reflect.ctor(user) == CTOR_ERROR) {
                                rejectResolve(tdlib, accId, t.bot, "GetUser 失败: " + Reflect.errorText(user));
                                return;
                            }
                            Object userType = Reflect.getField(user, "type");
                            if (userType == null || Reflect.ctor(userType) != CTOR_USER_TYPE_BOT) {
                                rejectResolve(tdlib, accId, t.bot, "对方不是机器人账号");
                                return;
                            }
                            handler.post(() -> {
                                String key = "u" + accId;
                                List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                                int idx = indexOfUnresolved(targets, t.bot);
                                if (idx >= 0) {
                                    targets.get(idx).chatId = chatId;
                                    ConfigStore.save(appCtx, key, targets);
                                    log(accTag(accId) + " 已解析 " + t.bot + " -> chatId=" + chatId + "（已确认是 bot）");
                                    sendCommandText(tdlib, accId, targets.get(idx),
                                            triggerText(targets.get(idx)));
                                }
                            });
                        } catch (Throwable ex) {
                            logErr("bot validation failed", ex);
                        }
                    });
                } catch (Throwable ex) {
                    logErr("resolveBot result failed", ex);
                }
            });
        } catch (Throwable ex) {
            logErr("resolveBot failed", ex);
        }
    }

    /** 标题目标解析：SearchChatsOnServer 按标题搜候选，逐个 GetChat 精确匹配后落 chatId。 */
    static void resolveByTitle(Object tdlib, long accId, ConfigStore.Target t, String title) {
        try {
            Object fn = loader.loadClass("org.drinkless.tdlib.TdApi$SearchChatsOnServer")
                    .getConstructor(String.class, int.class).newInstance(title, 5);
            sendFn(tdlib, fn, res -> handler.post(() -> {
                try {
                    long[] ids = null;
                    if (res != null && Reflect.ctor(res) != CTOR_ERROR) {
                        // TdApi$Chats 字段名是 chatIds（早期误写 chat_ids 导致按标题解析永远失败）
                        Object arr = Reflect.getField(res, "chatIds");
                        if (!(arr instanceof long[])) arr = Reflect.getField(res, "chat_ids");
                        if (arr instanceof long[]) ids = (long[]) arr;
                    }
                    if (ids == null || ids.length == 0) {
                        rejectResolve(tdlib, accId, t.bot, "按标题在服务器上找不到会话「" + title + "」");
                        return;
                    }
                    tryTitleCandidate(tdlib, accId, t, title, ids, 0);
                } catch (Throwable ex) {
                    logErr("resolveByTitle failed", ex);
                }
            }));
        } catch (Throwable ex) {
            logErr("resolveByTitle send failed", ex);
        }
    }

    /** 逐个候选 GetChat，标题精确匹配才算命中（避免搜到相似名的群）。 */
    static void tryTitleCandidate(Object tdlib, long accId, ConfigStore.Target t,
                                          String title, long[] ids, int i) {
        if (i >= ids.length) {
            rejectResolve(tdlib, accId, t.bot, "按标题找到候选但无一精确匹配「" + title + "」");
            return;
        }
        try {
            Object getChat = loader.loadClass("org.drinkless.tdlib.TdApi$GetChat")
                    .getConstructor(long.class).newInstance(ids[i]);
            sendFn(tdlib, getChat, chatRes -> handler.post(() -> {
                try {
                    if (chatRes != null && Reflect.ctor(chatRes) != CTOR_ERROR) {
                        Object tt = Reflect.getField(chatRes, "title");
                        if (tt instanceof String && ((String) tt).equalsIgnoreCase(title)) {
                            Object type = Reflect.getField(chatRes, "type");
                            boolean chatOk = type != null && (Reflect.ctor(type) == CTOR_CHAT_TYPE_BASIC_GROUP
                                    || Reflect.ctor(type) == CTOR_CHAT_TYPE_SUPERGROUP);
                            if (!chatOk) {
                                rejectResolve(tdlib, accId, t.bot, "标题命中的不是群/频道");
                                return;
                            }
                            long chatId = Reflect.getLong(chatRes, "id");
                            String key = "u" + accId;
                            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                            int idx = indexOfUnresolved(targets, t.bot);
                            if (idx >= 0) {
                                targets.get(idx).chatId = chatId;
                                ConfigStore.save(appCtx, key, targets);
                                log(accTag(accId) + " 标题目标 " + t.bot + " -> chatId=" + chatId);
                                sendCommandText(tdlib, accId, targets.get(idx),
                                        triggerText(targets.get(idx)));
                            }
                            return;
                        }
                    }
                    tryTitleCandidate(tdlib, accId, t, title, ids, i + 1);
                } catch (Throwable ex) {
                    logErr("tryTitleCandidate failed", ex);
                }
            }));
        } catch (Throwable ex) {
            logErr("tryTitleCandidate send failed", ex);
        }
    }

    /** 未解析目标的定位：优先找 chatId=0 且 bot 同名的那条（同名 bot 的群目标不会被误改）。 */
    static int indexOfUnresolved(List<ConfigStore.Target> targets, String bot) {
        for (int i = 0; i < targets.size(); i++) {
            ConfigStore.Target x = targets.get(i);
            if (x.chatId == 0L && x.bot.equalsIgnoreCase(bot)) return i;
        }
        return ConfigStore.indexOf(targets, bot);
    }

    static void rejectResolve(Object tdlib, long accId, String bot, String reason) {
        log(accTag(accId) + " 拒绝目标 " + bot + "：" + reason);
        setNextAtFor(accId, 0L, bot, System.currentTimeMillis() + backoffMs(1));
        notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " 的 " + bot + " 解析失败：" + reason
                + "。请用 " + CMD_PREFIX + " del " + bot + " 删除后重新添加正确机器人");
    }

    /** 触发键盘的文本：有命令用命令；按钮型目标无命令时发 /start 让 bot 重新发键盘。 */
    static String triggerText(ConfigStore.Target t) {
        if (t.command != null && !t.command.isEmpty()) return t.command;
        return t.btnText.isEmpty() ? "" : "/start";
    }

    /** 向目标聊天发一条文本（命令，或按钮型目标换新键盘时的 /start）。 */
    static void sendCommandText(Object tdlib, long accId, ConfigStore.Target t,
                                        String textToSend) {
        if (textToSend == null || textToSend.trim().isEmpty()) {
            log(accTag(accId) + " " + t.bot + " 没有可用命令/按钮，本轮跳过（6 小时后重试）");
            setNextAtFor(accId, t.chatId, t.bot, System.currentTimeMillis() + 6 * 3_600_000L);
            return;
        }
        try {
            Object fn = buildSendMessage(t.chatId, textToSend);
            sendFn(tdlib, fn, result -> {
                try {
                    if (Reflect.ctor(result) == CTOR_ERROR) {
                        long fw = floodWaitSec(result);
                        long delay = fw > 0 ? (fw + 5) * 1000L
                                : backoffMs(Math.max(1, getFailCountFor(accId, t.chatId, t.bot)));
                        log(accTag(accId) + " 发送 " + textToSend + " 失败: " + Reflect.errorText(result)
                                + (fw > 0 ? "（FLOOD_WAIT " + fw + " 秒，顺延）" : ""));
                        setNextAtFor(accId, t.chatId, t.bot, System.currentTimeMillis() + delay);
                        return;
                    }
                    long msgId = Reflect.getLong(result, "id");
                    handler.post(() -> {
                        String key = "u" + accId;
                        List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                        int idx = indexOfTarget(targets, t.chatId, t.bot);
                        if (idx >= 0) {
                            targets.get(idx).pendingSince = System.currentTimeMillis();
                            targets.get(idx).pendingMsgId = msgId;
                            ConfigStore.save(appCtx, key, targets);
                            if (ConfigStore.lenient(appCtx)) {
                                scheduleLenientConfirm(accId, t.chatId, t.bot);
                            }
                        }
                    });
                    log(accTag(accId) + " 已发送 " + textToSend + " 给 " + t.bot + "（消息 id=" + msgId + "）");
                } catch (Throwable ex) {
                    logErr("sendCommand result failed", ex);
                }
            });
        } catch (Throwable ex) {
            logErr("sendCommand failed", ex);
        }
    }

    /** 宽松模式：发出后超时仍无结论即按成功计。 */
    static void scheduleLenientConfirm(long accId, long chatId, String bot) {
        handler.postDelayed(() -> {
            try {
                String key = "u" + accId;
                List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                int idx = indexOfTarget(targets, chatId, bot);
                if (idx < 0) return;
                ConfigStore.Target t = targets.get(idx);
                if (t.pendingSince <= 0) return;
                markDone(targets, idx, System.currentTimeMillis());
                ConfigStore.save(appCtx, key, targets);
                log(accTag(accId) + " " + t.bot + " 宽松模式：超时无回复，按成功计");
            } catch (Throwable t) {
                logErr("lenient confirm failed", t);
            }
        }, REPLY_TIMEOUT_MS + 5000L);
    }

    /** 通知目标解析缓存：accId#target -> chatId（发送失败自动清缓存回退收藏夹）。 */
    static final Map<String, Long> NOTIFY_CHAT =
            Collections.synchronizedMap(new java.util.HashMap<String, Long>());


    /** 发通知：未配置通知目标时发收藏夹；配置了 @频道/群/bot 或 chatId 则集中发送，失败回退收藏夹。 */
    /** 事件通知总入口：记入模块通知中心 + 可选推送系统通知栏 + 发往通知目标/收藏夹（可自动删除）。 */
    /** 事件通知总入口：记入模块通知中心 + 可选推送系统通知栏 + 可选发往对话（收藏夹/通知目标）。
     *  对话推送开关（v1.2.1 语义升级，原「结果抄送到收藏夹」）收在这里统一生效：
     *  关闭后通知只进模块通知中心与（若开的）系统通知栏，不再发到任何对话。 */
    static void notifyEvent(Object tdlib, long accId, String text) {
        ConfigStore.addNote(appCtx, accId, text);
        if (ConfigStore.notifyPush(appCtx)) {
            try {
                Notify.pushEvent(appCtx, accId, text);
            } catch (Throwable ignored) {
            }
        }
        if (ConfigStore.logSaved(appCtx)) {
            sendToSaved(tdlib, accId, text);
        }
    }

    static void sendToSaved(Object tdlib, long accId, String text) {
        try {
            String target = ConfigStore.notifyTarget(appCtx);
            if (target == null || target.trim().isEmpty()) {
                Long own = ownChatOf(accId);
                if (own == null || own <= 0) {
                    log(accTag(accId) + " 收藏夹 chatId 未就绪，丢弃日志消息");
                    return;
                }
                sendText(tdlib, accId, own, text);
                return;
            }
            String t = target.trim();
            String cacheKey = accId + "#" + t;
            Long cached = NOTIFY_CHAT.get(cacheKey);
            if (cached != null && cached != 0L) {
                sendNotify(tdlib, accId, cached, cacheKey, text, t);
                return;
            }
            // 纯数字（含负数的群/频道 chatId，也可给 bot 的私聊 chatId 正数）直接使用；
            // 其它一律当公开用户名解析
            if (Text.isNumeric(t.startsWith("-") ? t.substring(1) : t)) {
                long cid = Long.parseLong(t);
                if (cid != 0L) {
                    NOTIFY_CHAT.put(cacheKey, cid);
                    sendNotify(tdlib, accId, cid, cacheKey, text, t);
                    return;
                }
            }
            String username = t.startsWith("@") ? t.substring(1) : t;
            Object fn = loader.loadClass("org.drinkless.tdlib.TdApi$SearchPublicChat")
                    .getConstructor(String.class).newInstance(username);
            sendFn(tdlib, fn, result -> {
                try {
                    if (Reflect.ctor(result) == CTOR_ERROR) {
                        log("通知目标 " + t + " 解析失败: " + Reflect.errorText(result) + "，本次改发收藏夹");
                        sendSavedFallback(tdlib, accId, text);
                        return;
                    }
                    long cid = Reflect.getLong(result, "id");
                    NOTIFY_CHAT.put(cacheKey, cid);
                    sendNotify(tdlib, accId, cid, cacheKey, text, t);
                } catch (Throwable ex) {
                    logErr("notify resolve failed", ex);
                }
            });
        } catch (Throwable ex) {
            logErr("sendToSaved failed", ex);
        }
    }

    static void sendNotify(Object tdlib, long accId, long chatId, String cacheKey,
                                     String text, String label) {
        try {
            Object fn = buildSendMessage(chatId, text);
            sendFn(tdlib, fn, result -> {
                try {
                    if (Reflect.ctor(result) == CTOR_ERROR) {
                        log("通知发送到 " + label + " 失败: " + Reflect.errorText(result) + "，本次改发收藏夹");
                        NOTIFY_CHAT.remove(cacheKey);
                        sendSavedFallback(tdlib, accId, text);
                    } else {
                        scheduleAutoDelete(accId, tdlib, chatId, Reflect.getLong(result, "id"));
                    }
                } catch (Throwable ex) {
                    logErr("notify send failed", ex);
                }
            });
        } catch (Throwable ex) {
            logErr("notify send failed2", ex);
            NOTIFY_CHAT.remove(cacheKey);
            sendSavedFallback(tdlib, accId, text);
        }
    }

    /** 发送到收藏夹/目标后的自动删除：auto_delete_minutes > 0 时到期本地删除（revoke=false，不动远端）。
     *  v1.2.1：同时登记到持久化待删清单（prefs），进程被杀导致 postDelayed 丢失时，
     *  tick 每 15 分钟的 flushPendingDeletes 兑底补删——24 小时级别删除不再依赖进程存活。 */
    static void scheduleAutoDelete(long accId, Object tdlib, long chatId, long messageId) {
        try {
            int minutes = ConfigStore.autoDeleteMinutes(appCtx);
            if (minutes <= 0 || messageId == 0L) return;
            recordPendingDelete(accId, chatId, messageId,
                    System.currentTimeMillis() + minutes * 60_000L);
            handler.postDelayed(() -> {
                try {
                    boolean sent = sendDeleteMessages(tdlib, chatId, messageId);
                    if (sent) {
                        removePendingDelete(accId, chatId, messageId);
                        log("已自动删除过期通知（消息 id=" + messageId + "）");
                    }
                } catch (Throwable t) {
                    logErr("autoDelete failed", t);
                }
            }, minutes * 60_000L);
        } catch (Throwable t) {
            logErr("scheduleAutoDelete failed", t);
        }
    }

    // ---- 待删清单（持久化）：元素 [accId, chatId, msgId, deleteAt]，上限 300 条 ----

    static void recordPendingDelete(long accId, long chatId, long messageId, long at) {
        try {
            org.json.JSONArray arr = new org.json.JSONArray(
                    prefs().getString("pending_deletes", "[]"));
            org.json.JSONArray e = new org.json.JSONArray();
            e.put(accId);
            e.put(chatId);
            e.put(messageId);
            e.put(at);
            arr.put(e);
            while (arr.length() > 300) arr.remove(0);
            prefs().edit().putString("pending_deletes", arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    static void removePendingDelete(long accId, long chatId, long messageId) {
        try {
            org.json.JSONArray arr = new org.json.JSONArray(
                    prefs().getString("pending_deletes", "[]"));
            org.json.JSONArray out = new org.json.JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONArray e = arr.optJSONArray(i);
                if (e == null || e.length() < 4) continue;
                if (e.optLong(0) == accId && e.optLong(1) == chatId && e.optLong(2) == messageId) continue;
                out.put(e);
            }
            prefs().edit().putString("pending_deletes", out.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 补删到期的历史通知（进程被杀后 postDelayed 丢失的兑底）：tick 每 15 分钟跑一次。
     *  账号未就绪的保留重试；超过 7 天的放弃（已无删除价值，防清单无限增长）。 */
    static void flushPendingDeletes() {
        try {
            org.json.JSONArray arr = new org.json.JSONArray(
                    prefs().getString("pending_deletes", "[]"));
            if (arr.length() == 0) return;
            long now = System.currentTimeMillis();
            org.json.JSONArray out = new org.json.JSONArray();
            int flushed = 0;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONArray e = arr.optJSONArray(i);
                if (e == null || e.length() < 4) continue;
                final long accId = e.optLong(0), chatId = e.optLong(1), msgId = e.optLong(2), at = e.optLong(3);
                if (at > now) {
                    out.put(e);
                    continue;
                }
                if (now - at > 7L * 86_400_000L) continue;   // 超龄放弃
                Object tdlib = tdlibByUser.get(accId);
                boolean sent = tdlib != null && sendDeleteMessages(tdlib, chatId, msgId);
                if (sent) {
                    flushed++;
                } else {
                    out.put(e);   // 账号未就绪/发送失败：下次再试
                }
            }
            prefs().edit().putString("pending_deletes", out.toString()).apply();
            if (flushed > 0) log("补删了 " + flushed + " 条过期通知（进程重启后遗留）");
        } catch (Throwable t) {
            logErr("flushPendingDeletes failed", t);
        }
    }

    static boolean sendDeleteMessages(Object tdlib, long chatId, long messageId) {
        try {
            Object fn = loader.loadClass("org.drinkless.tdlib.TdApi$DeleteMessages")
                    .getConstructor(long.class, long[].class, boolean.class)
                    .newInstance(chatId, new long[]{messageId}, Boolean.FALSE);
            return sendFn(tdlib, fn, r -> { });
        } catch (Throwable t) {
            logErr("sendDeleteMessages failed", t);
            return false;
        }
    }

    static void sendSavedFallback(Object tdlib, long accId, String text) {
        try {
            Long own = ownChatOf(accId);
            if (own == null || own <= 0) {
                log(accTag(accId) + " 收藏夹 chatId 未就绪，丢弃通知");
                return;
            }
            sendText(tdlib, accId, own, text);
        } catch (Throwable ex) {
            logErr("sendSavedFallback failed", ex);
        }
    }

    static void sendText(Object tdlib, long accId, long chatId, String text) {
        try {
            Object fn = buildSendMessage(chatId, text);
            sendFn(tdlib, fn, r -> {
                try {
                    if (Reflect.ctor(r) != CTOR_ERROR) {
                        scheduleAutoDelete(accId, tdlib, chatId, Reflect.getLong(r, "id"));
                    }
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ex) {
            logErr("sendText failed", ex);
        }
    }
    // ==================== 发送通道（Tdlib -> Holder -> Client） ====================

    /** TDLib 实例 -> Client 实例（经 Holder 字段）。 */
    static final Map<Object, Object> clientByTdlib =
            Collections.synchronizedMap(new IdentityHashMap<Object, Object>());

    /** 纯扫描：从 Tdlib 实例的字段对象图里找当前 Client（不读不写缓存）。 */
    static Object scanClientOf(Object tdlib) throws Exception {
        Symbols s = resolveSymbols();
        Class<?> clientCls = loader.loadClass(CLIENT_CLS);
        for (Field f : s.tdlibCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            Object v;
            try { v = f.get(tdlib); } catch (Throwable ignored) { continue; }
            if (v == null) continue;
            for (Field f2 : v.getClass().getDeclaredFields()) {
                if (f2.getType() != clientCls) continue;
                f2.setAccessible(true);
                Object c = f2.get(v);
                if (c != null) return c;
            }
        }
        return null;
    }

    static Object findClient(Object tdlib) throws Exception {
        Object cached = clientByTdlib.get(tdlib);
        if (cached != null) return cached;
        Object c = scanClientOf(tdlib);
        if (c != null) {
            clientByTdlib.put(tdlib, c);
            tdlibByClient.put(c, tdlib);
            maybeHookConcreteSends(c);
        }
        return c;
    }

    /** 发送 Tdlib Function；返回 false 表示未发出（Client 缺失等，调用方可重试）。 */
    static boolean sendFn(Object tdlib, Object function, FnResult callback) {
        try {
            Object client = findClient(tdlib);
            if (client == null) {
                return false;
            }
            Method send = findClientSend();
            if (send == null) {
                logErr("sendFn: 未在 Client 上发现 send(Function, handler) 方法", null);
                return false;
            }
            Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{HANDLER_CLS}, (p, m, args) -> {
                try {
                    if (args != null && args.length == 1 && args[0] != null) {
                        callback.onResult(args[0]);
                    }
                } catch (Throwable t) {
                    logErr("FnResult 内部异常", t);
                }
                return null;
            });
            SELF_SEND.set(Boolean.TRUE);
            try {
                send.invoke(client, function, proxy);
            } finally {
                SELF_SEND.remove();
            }
            return true;
        } catch (Throwable t) {
            logErr("sendFn failed", t);
            return false;
        }
    }

    /** 缓存的 Client.send 方法与 handler 接口。TGX 版 Client$ResultHandler 被混淆为顶层接口（如 c），必须动态发现。 */
    static volatile Method SEND_METHOD;
    static volatile Class<?> HANDLER_CLS;

    static Method findClientSend() throws Exception {
        if (SEND_METHOD != null) return SEND_METHOD;
        synchronized (SignEngine.class) {
            if (SEND_METHOD != null) return SEND_METHOD;
            Class<?> clientCls = loader.loadClass(CLIENT_CLS);
            Class<?> funcCls = loader.loadClass("org.drinkless.tdlib.TdApi$Function");
            Class<?> objCls = loader.loadClass("org.drinkless.tdlib.TdApi$Object");
            // 优先试试原名（未混淆的宿主）
            try {
                Class<?> h = loader.loadClass("org.drinkless.tdlib.Client$ResultHandler");
                SEND_METHOD = clientCls.getMethod("send", funcCls, h);
                HANDLER_CLS = h;
                return SEND_METHOD;
            } catch (Throwable ignored) {
            }
            // 混淆宿主：在 Client 的方法里找 (TdApi$Function, 接口)->void，且接口含单参 TdApi$Object 方法
            for (Method m : clientCls.getMethods()) {
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length != 2 || ps[0] != funcCls || !ps[1].isInterface()
                        || m.getReturnType() != void.class) continue;
                boolean handlerOk = false;
                for (Method hm : ps[1].getMethods()) {
                    Class<?>[] hps = hm.getParameterTypes();
                    if (hps.length == 1 && hps[0] == objCls && hm.getReturnType() == void.class) {
                        handlerOk = true;
                        break;
                    }
                }
                if (handlerOk) {
                    SEND_METHOD = m;
                    HANDLER_CLS = ps[1];
                    log("已发现 Client 发送路径：" + m.getName() + "(" + ps[0].getSimpleName()
                            + ", " + ps[1].getName() + ")");
                    return SEND_METHOD;
                }
            }
            return null;
        }
    }

    /** 发送通道 Hook 安装器：Client.send 被发现后由后台线程回调（观察用户手动点击按钮）。 */
    public interface SendHookInstaller {
        void install(Method target);
    }

    static volatile SendHookInstaller sendHookInstaller;
    static final AtomicBoolean SEND_HOOKED = new AtomicBoolean(false);
    /** 自己发请求时置位，避免把自己按压按钮误判为用户点击。 */
    static final ThreadLocal<Boolean> SELF_SEND = new ThreadLocal<>();
    /** Client 实例 -> TDLib 实例（按钮点击回调里靠它找到账号）。 */
    static final Map<Object, Object> tdlibByClient =
            Collections.synchronizedMap(new IdentityHashMap<Object, Object>());
    /** TdApi$GetCallbackQueryAnswer（Hook 热路径缓存，避免每次请求 Class.forName）。 */
    static volatile Class<?> CB_ANSWER_REQ_CLS;

    public static void setSendHookInstaller(SendHookInstaller installer) {
        sendHookInstaller = installer;
    }

    /** 后台线程：按钮学习监听不再直接安装——Client 是抽象类，挂抽象 send 无效；
     *  改为在 findClient 拿到具体 Client 实例后，挂具体实现类的全部 send 重载。 */
    public static void setupSendHook() {
        handler.post(() -> {
            try {
                if (sendHookInstaller == null) {
                    log("按钮学习监听未就绪（安装器缺失）");
                    return;
                }
                log("按钮学习监听待命：首个 Client 实例发现后挂接具体 send 实现");
                ensureClientsRegistered();   // 若已有实例，立即触发挂接
            } catch (Throwable t) {
                logErr("setupSendHook failed", t);
            }
        });
    }

    /** 已挂接过的具体 Client 实现类（每类挂一次，避免重复挂）。 */
    static final java.util.Set<Class<?>> SEND_HOOKED_CLASSES =
            Collections.synchronizedSet(new java.util.HashSet<Class<?>>());

    /** 把具体 Client 实现类的全部 send 重载挂上 Hook。
     *  根因修复：之前挂的是抽象类 Client 的抽象 send——hook 抽象方法对真实调用无效
     *  （虚分派绕过），导致模块自己 invoke 能发（虚分派正常）、用户手动点按钮永远捕获不到。 */
    static void maybeHookConcreteSends(Object client) {
        try {
            if (client == null || sendHookInstaller == null) return;
            Class<?> cls = client.getClass();
            if (SEND_HOOKED_CLASSES.contains(cls)) return;
            Class<?> funcCls = loader.loadClass("org.drinkless.tdlib.TdApi$Function");
            int n = 0;
            StringBuilder names = new StringBuilder();
            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length == 0 || ps[0] != funcCls) continue;
                    if (Modifier.isAbstract(m.getModifiers())) continue;
                    if (Modifier.isNative(m.getModifiers())) continue;   // JNI 入口不挂（nativeClientExecute 等）
                    try {
                        m.setAccessible(true);
                        sendHookInstaller.install(m);
                        n++;
                        if (names.length() > 0) names.append(", ");
                        names.append(Modifier.isStatic(m.getModifiers()) ? "static " : "")
                                .append(c.getSimpleName()).append('.').append(m.getName())
                                .append('(').append(paramsOf(ps)).append(')');
                    } catch (Throwable t) {
                        logErr("挂接 send 重载失败：" + m.getName(), t);
                    }
                }
            }
            SEND_HOOKED_CLASSES.add(cls);
            log("已挂接具体 Client 类 " + cls.getName() + " 的 " + n + " 个 send 重载（按钮点击捕获）"
                    + (names.length() > 0 ? "：" + names : ""));
            if (n == 0) logErr("具体 Client 类上未发现任何 send 重载，按钮学习仍不可用", null);
        } catch (Throwable t) {
            logErr("maybeHookConcreteSends failed", t);
        }
    }

    /** 参数类型串（日志诊断用）。 */
    private static String paramsOf(Class<?>[] ps) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < ps.length; i++) {
            if (i > 0) b.append(", ");
            Class<?> p = ps[i];
            b.append(p.isPrimitive() ? p.getSimpleName() : p.getName());
        }
        return b.toString();
    }

    /**
     * 批量登记已识别账号的 Client 实例（tdlib→Client 懒发现）。
     * 用户手动点按钮走的是 TGX 自己的 Client.send，若该 Client 未登记，
     * onClientSend 无法定位账号实例，学习会静默失效；在账号识别/挂接/手动刷新后调用。 */
    static void ensureClientsRegistered() {
        try {
            Object[] tdl;
            synchronized (userByTdlib) {
                tdl = userByTdlib.keySet().toArray();
            }
            boolean foundNew = false;
            for (Object t : tdl) {
                try {
                    int before = clientByTdlib.size();
                    findClient(t);
                    if (clientByTdlib.size() > before) foundNew = true;
                } catch (Throwable ignored) {
                }
            }
            if (foundNew) {
                // 事件驱动：刚发现新 Client 就立即补发未识别实例的 GetMe，
                // 不再干等重试定时器（requestUserId 自带 identityPending 去重，重复调用安全）
                for (Object t : tdl) {
                    if (t != null && userByTdlib.get(t) == null) {
                        try {
                            requestUserId(t);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Hook 回调（任意线程）：拦截用户手动点击内联按钮发起的 GetCallbackQueryAnswer。 */
    public static void onClientSend(Object client, java.util.List<Object> args) {
        try {
            if (Boolean.TRUE.equals(SELF_SEND.get())) return;
            if (args == null || args.isEmpty()) return;
            Object fn = args.get(0);
            if (fn == null) return;
            Class<?> reqCls = CB_ANSWER_REQ_CLS;
            if (reqCls == null) {
                reqCls = tryLoad("org.drinkless.tdlib.TdApi$GetCallbackQueryAnswer");
                CB_ANSWER_REQ_CLS = reqCls;
            }
            if (reqCls == null || !reqCls.isInstance(fn)) return;
            long chatId = Reflect.getLong(fn, "chatId");
            long msgId = Reflect.getLong(fn, "messageId");
            if (chatId == 0L || msgId == 0L) return;
            byte[] data = null;
            try {
                Object payload = Reflect.getField(fn, "payload");
                if (payload != null && "CallbackQueryPayloadData".equals(payload.getClass().getSimpleName())) {
                    Object d = Reflect.getField(payload, "data");
                    if (d instanceof byte[]) data = (byte[]) d;
                }
            } catch (Throwable ignored) {
            }
            Object tdlib = client == null ? null : tdlibByClient.get(client);
            if (tdlib == null && client != null) {
                // 兕底 1：TGX 自己创建的 Client 不经我们发送不会登记，先反向扫已发现的映射
                synchronized (clientByTdlib) {
                    for (Map.Entry<Object, Object> e : clientByTdlib.entrySet()) {
                        if (e.getKey() == client) {
                            tdlib = e.getValue();
                            break;
                        }
                    }
                }
            }
            if (tdlib == null && client != null) {
                // 兕底 2：对已识别账号批量懒登记 Client，成功后重取
                ensureClientsRegistered();
                tdlib = tdlibByClient.get(client);
            }
            final byte[] fdata = data;
            log("观察到按钮点击：chatId=" + chatId + " msg=" + msgId
                    + "（群/频道=" + (chatId < 0) + "，data=" + (data == null ? 0 : data.length) + "B"
                    + (tdlib == null ? "，账号实例未关联" : "") + "）");
            final Object ftd = tdlib;
            if (ftd == null) return;
            handler.post(() -> Learning.learnButtonTarget(ftd, chatId, msgId, fdata));
        } catch (Throwable t) {
            logErr("onClientSend failed", t);
        }
    }

    // ==================== 按钮学习 ====================

    static final java.util.Set<String> FORCE_PRESS =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** 按上次学到的按钮票据直接按压（按钮型目标的主路径）。按 (chatId, bot) 定位，不依赖列表下标。 */
    static void pressStoredButton(Object tdlib, long accId, ConfigStore.Target t) {
        try {
            boolean force = FORCE_PRESS.remove(accId + "#" + t.bot);
            if (!force && t.nextAt != 0L && t.last >= todayStartMs()) {
                // 今日已有成功记录：只排到明天，不重复按压（否则群里消息多时容易被反复触发）
                log(accTag(accId) + " " + t.bot + " 今日已签，跳过按压");
                setNextAtFor(accId, t.chatId, t.bot, computeNext(System.currentTimeMillis()));
                return;
            }
            byte[] data = decodeB64(t.btnData);
            if (data == null) {
                log(accTag(accId) + " " + t.bot + " 按钮票据无效，清空后改发命令");
                String key = "u" + accId;
                List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                int idx = indexOfTarget(targets, t.chatId, t.bot);
                if (idx >= 0) {
                    targets.get(idx).btnData = "";
                    targets.get(idx).lastMsgId = 0L;
                    ConfigStore.save(appCtx, key, targets);
                }
                if (t.chatId > 0 || !t.command.isEmpty()) {
                    sendCommandText(tdlib, accId, t, t.command.isEmpty() ? "/start" : t.command);
                }
                return;
            }
            Object payload = loader.loadClass("org.drinkless.tdlib.TdApi$CallbackQueryPayloadData")
                    .getConstructor(byte[].class).newInstance((Object) data);
            Object fn = loader.loadClass("org.drinkless.tdlib.TdApi$GetCallbackQueryAnswer")
                    .getConstructor(long.class, long.class,
                            loader.loadClass("org.drinkless.tdlib.TdApi$CallbackQueryPayload"))
                    .newInstance(t.chatId, t.lastMsgId, payload);
            boolean sentPress = sendFn(tdlib, fn, result -> handler.post(() -> {
                try {
                    if (Reflect.ctor(result) == CTOR_CALLBACK_ANSWER) {
                        String answer = (String) Reflect.getField(result, "text");
                        markDoneFor(accId, t.chatId, t.bot, t.btnText, t.btnRow, t.btnCol);
                        notifyEvent(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " " + t.bot
                                + " 已按压按钮（" + t.btnText + "）"
                                + (Text.isBlank(answer) ? "" : "，弹窗：" + Text.firstLine(answer)));
                        return;
                    }
                    long fw = floodWaitSec(result);
                    log(accTag(accId) + " " + t.bot + " 旧按钮票据失效（" + Reflect.errorText(result)
                            + (t.chatId < 0 ? "），群签到不发消息、等新键盘" : "），改为重新发命令换键盘"));
                    String key = "u" + accId;
                    List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
                    boolean group = t.chatId < 0;
                    boolean hasCmd = !t.command.isEmpty();
                    int fails = 1;
                    int idx = indexOfTarget(targets, t.chatId, t.bot);
                    if (idx >= 0) {
                        ConfigStore.Target tt = targets.get(idx);
                        tt.failCount = tt.failCount + 1;
                        fails = tt.failCount;
                        if (!group || hasCmd) {
                            tt.lastMsgId = 0L;   // 私聊/有命令：清票据，下轮发命令换新键盘
                        } else if (fails <= 2) {
                            // 群签到且无命令：按钮文案/数据可能每天变化 → 清掉绑定，
                            // 等 bot 下一条签到消息自动重新绑定（每目标每天最多重绑两次）
                            tt.btnText = "";
                            tt.btnRow = -1;
                            tt.btnCol = -1;
                            tt.btnData = "";
                            tt.lastMsgId = 0L;
                            log(accTag(accId) + " " + t.bot + " 群按钮可能已更换，清空绑定等待重新识别");
                        }
                        ConfigStore.save(appCtx, key, targets);
                    }
                    if (fw > 0) {
                        setNextAtFor(accId, t.chatId, t.bot, System.currentTimeMillis() + (fw + 5) * 1000L);
                        return;
                    }
                    if (group && !hasCmd) {
                        // 群签到：绝不往群里发 /start 刷屏，退避后等 bot 下次发按钮消息
                        long delay = Math.max(backoffMs(fails), 3_600_000L);
                        setNextAtFor(accId, t.chatId, t.bot, System.currentTimeMillis() + delay);
                        log(accTag(accId) + " " + t.bot + " 群按钮不可按压，" + (delay / 60000) + " 分钟后重试");
                        return;
                    }
                    ConfigStore.Target latest = idx >= 0 ? targets.get(idx) : t;
                    sendCommandText(tdlib, accId, latest,
                            latest.command.isEmpty() ? "/start" : latest.command);
                } catch (Throwable ex) {
                    logErr("pressStoredButton result failed", ex);
                }
            }));
            if (!sentPress) {
                // 发送本身失败（Client 未就绪/发送路径不可用）：必须留痕并退避；
                // 原逻辑静默丢弃，日志里按压之后无任何结果可查
                log(accTag(accId) + " " + t.bot + " 按压发送失败（Client 未就绪/发送路径不可用），5 分钟后重试");
                setNextAtFor(accId, t.chatId, t.bot, System.currentTimeMillis() + 5 * 60_000L);
                return;
            }
            log(accTag(accId) + " 按压已学习的 " + t.bot + " 按钮[" + t.btnText + "]（消息 id=" + t.lastMsgId + "）");
        } catch (Throwable ex) {
            logErr("pressStoredButton failed", ex);
        }
    }

    static byte[] decodeB64(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            return android.util.Base64.decode(s, android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }

    static final java.util.Map<String, Long> LAST_REFRESH =
            java.util.Collections.synchronizedMap(new java.util.HashMap<String, Long>());

    /** 票据刷新限流：同一账号+聊天 5 分钟内只刷一次（群里人多时消息很多，避免频繁写配置）。 */
    static boolean allowRefresh(long accId, long chatId) {
        long now = System.currentTimeMillis();
        String k = accId + "#" + chatId;
        Long last = LAST_REFRESH.get(k);
        if (last != null && now - last < 5 * 60_000L) return false;
        LAST_REFRESH.put(k, now);
        return true;
    }

    static BtnHit findButtonByData(Object keyboard, byte[] data) {
        if (keyboard == null || data == null) return null;
        try {
            Object rowsObj = Reflect.getField(keyboard, "rows");
            int rows = Array.getLength(rowsObj);
            for (int r = 0; r < rows; r++) {
                Object row = Array.get(rowsObj, r);
                int cols = Array.getLength(row);
                for (int c = 0; c < cols; c++) {
                    Object btn = Array.get(row, c);
                    byte[] d = callbackDataOf(btn);
                    if (d != null && java.util.Arrays.equals(d, data)) {
                        return new BtnHit(d, String.valueOf(Reflect.getField(btn, "text")), r, c);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static Object buildSendMessage(long chatId, String text) throws Exception {
        Class<?> textEntityCls = loader.loadClass("org.drinkless.tdlib.TdApi$TextEntity");
        Object emptyEntities = Array.newInstance(textEntityCls, 0);
        Class<?> formattedTextCls = loader.loadClass("org.drinkless.tdlib.TdApi$FormattedText");
        Object ft = formattedTextCls.getConstructor(String.class, emptyEntities.getClass())
                .newInstance(text, emptyEntities);
        // TGX 的 TDLib 版本：InputMessageText(FormattedText, LinkPreviewOptions|null, boolean)
        Class<?> linkPreviewCls = loader.loadClass("org.drinkless.tdlib.TdApi$LinkPreviewOptions");
        Object content = loader.loadClass("org.drinkless.tdlib.TdApi$InputMessageText")
                .getConstructor(formattedTextCls, linkPreviewCls, boolean.class)
                .newInstance(ft, null, false);
        // SendMessage(long chatId, MessageTopic|null, InputMessageReplyTo, MessageSendOptions, ReplyMarkup, content)
        Class<?> topicCls = loader.loadClass("org.drinkless.tdlib.TdApi$MessageTopic");
        Class<?> replyToCls = loader.loadClass("org.drinkless.tdlib.TdApi$InputMessageReplyTo");
        Class<?> optionsCls = loader.loadClass("org.drinkless.tdlib.TdApi$MessageSendOptions");
        Class<?> markupCls = loader.loadClass("org.drinkless.tdlib.TdApi$ReplyMarkup");
        Class<?> contentCls = loader.loadClass("org.drinkless.tdlib.TdApi$InputMessageContent");
        return loader.loadClass("org.drinkless.tdlib.TdApi$SendMessage")
                .getConstructor(long.class, topicCls, replyToCls, optionsCls, markupCls, contentCls)
                .newInstance(chatId, null, null, null, null, content);
    }

    // ==================== 通用反射工具 ====================

    interface FnResult {
        void onResult(Object tdApiObject);
    }

    static void ensureCtors() throws Exception {
        if (CTOR_UPDATE_NEW_MESSAGE >= 0) return;
        CTOR_UPDATE_NEW_MESSAGE = Reflect.ctorOf("org.drinkless.tdlib.TdApi$UpdateNewMessage");
        CTOR_MESSAGE_TEXT = Reflect.ctorOf("org.drinkless.tdlib.TdApi$MessageText");
        CTOR_ERROR = Reflect.ctorOf("org.drinkless.tdlib.TdApi$Error");
        CTOR_INLINE_BTN_CALLBACK = Reflect.ctorOf("org.drinkless.tdlib.TdApi$InlineKeyboardButtonTypeCallback");
        CTOR_CALLBACK_ANSWER = Reflect.ctorOf("org.drinkless.tdlib.TdApi$CallbackQueryAnswer");
        CTOR_REPLY_TO_MESSAGE = Reflect.ctorOf("org.drinkless.tdlib.TdApi$MessageReplyToMessage");
        CTOR_CHAT_TYPE_PRIVATE = Reflect.ctorOf("org.drinkless.tdlib.TdApi$ChatTypePrivate");
        CTOR_USER_TYPE_BOT = Reflect.ctorOf("org.drinkless.tdlib.TdApi$UserTypeBot");
        CTOR_CHAT_TYPE_BASIC_GROUP = Reflect.ctorOf("org.drinkless.tdlib.TdApi$ChatTypeBasicGroup");
        CTOR_CHAT_TYPE_SUPERGROUP = Reflect.ctorOf("org.drinkless.tdlib.TdApi$ChatTypeSupergroup");
        CTOR_UPDATE_MESSAGE_CONTENT = Reflect.ctorOf("org.drinkless.tdlib.TdApi$UpdateMessageContent");
        CTOR_UPDATE_AUTH_STATE = Reflect.ctorOf("org.drinkless.tdlib.TdApi$UpdateAuthorizationState");
        CTOR_AUTH_STATE_READY = Reflect.ctorOf("org.drinkless.tdlib.TdApi$AuthorizationStateReady");
    }


    static String messageText(Object msg) {
        try {
            Object content = Reflect.getField(msg, "content");
            if (content == null || Reflect.ctor(content) != CTOR_MESSAGE_TEXT) return null;
            Object ft = Reflect.getField(content, "text");
            return ft == null ? null : (String) Reflect.getField(ft, "text");
        } catch (Throwable t) {
            return null;
        }
    }

    static Object inlineKeyboard(Object msg) {
        try {
            Object rm = Reflect.getField(msg, "replyMarkup");
            if (rm == null) return null;
            Class<?> kbCls = INLINE_KB_CLS;
            if (kbCls == null) {
                kbCls = loader.loadClass("org.drinkless.tdlib.TdApi$ReplyMarkupInlineKeyboard");
                INLINE_KB_CLS = kbCls;
            }
            return kbCls.isInstance(rm) ? rm : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static List<String> describeKeyboard(Object keyboard) {
        List<String> lines = new ArrayList<>();
        try {
            Object rowsObj = Reflect.getField(keyboard, "rows");
            int rows = Array.getLength(rowsObj);
            for (int r = 0; r < rows; r++) {
                Object row = Array.get(rowsObj, r);
                int cols = Array.getLength(row);
                StringBuilder sb = new StringBuilder("  行" + r + ": ");
                for (int c = 0; c < cols; c++) {
                    Object btn = Array.get(row, c);
                    sb.append(c).append("=[").append(Reflect.getField(btn, "text")).append("] ");
                }
                lines.add(sb.toString());
            }
        } catch (Throwable t) {
            lines.add("  (解析按钮失败)");
        }
        return lines;
    }


    static BtnHit findButton(Object keyboard, int row, int col, String expectedText) {
        if (expectedText != null && !expectedText.isEmpty()) {
            BtnHit byText = findButtonByText(keyboard, expectedText);
            if (byText != null) return byText;
        }
        return buttonAt(keyboard, row, col);
    }

    static BtnHit findButtonByText(Object keyboard, String text) {
        try {
            Object rowsObj = Reflect.getField(keyboard, "rows");
            int rows = Array.getLength(rowsObj);
            for (int r = 0; r < rows; r++) {
                Object row = Array.get(rowsObj, r);
                int cols = Array.getLength(row);
                for (int c = 0; c < cols; c++) {
                    Object btn = Array.get(row, c);
                    String btnText = String.valueOf(Reflect.getField(btn, "text"));
                    if (!text.equals(btnText)) continue;
                    byte[] data = callbackDataOf(btn);
                    if (data != null) return new BtnHit(data, btnText, r, c);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static BtnHit buttonAt(Object keyboard, int row, int col) {
        try {
            Object rowsObj = Reflect.getField(keyboard, "rows");
            int rows = Array.getLength(rowsObj);
            if (row < 0 || row >= rows) return null;
            Object r = Array.get(rowsObj, row);
            int cols = Array.getLength(r);
            if (col < 0 || col >= cols) return null;
            Object btn = Array.get(r, col);
            byte[] data = callbackDataOf(btn);
            if (data == null) return null;
            return new BtnHit(data, String.valueOf(Reflect.getField(btn, "text")), row, col);
        } catch (Throwable t) {
            return null;
        }
    }

    static byte[] callbackDataOf(Object btn) {
        try {
            Object type = Reflect.getField(btn, "type");
            if (type == null || Reflect.ctor(type) != CTOR_INLINE_BTN_CALLBACK) return null;
            return (byte[]) Reflect.getField(type, "data");
        } catch (Throwable t) {
            return null;
        }
    }

    static long replyToMessageId(Object msg) {
        try {
            Object replyTo = Reflect.getField(msg, "replyTo");
            if (replyTo == null || Reflect.ctor(replyTo) != CTOR_REPLY_TO_MESSAGE) return 0L;
            return Reflect.getLong(replyTo, "messageId");
        } catch (Throwable t) {
            return 0L;
        }
    }

    // ---- Target 状态辅助 ----

    static void markDone(List<ConfigStore.Target> targets, int idx, long now) {
        ConfigStore.Target t = targets.get(idx);
        t.last = now;
        t.successCount++;
        t.pendingSince = 0L;
        t.pendingMsgId = 0L;
        setFailCount(targets, idx, 0);
        t.nextAt = computeNext(now);
    }

    static void markDoneFor(long accId, long chatId, String bot, String btnText, int btnRow, int btnCol) {
        if (android.os.Looper.myLooper() != handler.getLooper()) {
            handler.post(() -> markDoneFor(accId, chatId, bot, btnText, btnRow, btnCol));
            return;
        }
        String key = "u" + accId;
        List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
        // 同一账号可能同时有该 bot 的私聊目标与群目标（同名）；同群还可能有多个 bot。
        // indexOfTarget 先按 (chatId, bot) 精确匹配，避免误改同群另一个 bot 的目标
        int idx = indexOfTarget(targets, chatId, bot);
        if (idx >= 0) {
            ConfigStore.Target t = targets.get(idx);
            markDone(targets, idx, System.currentTimeMillis());
            if (btnText != null && !btnText.isEmpty()) {
                t.btnText = btnText;
                t.btnRow = btnRow;
                t.btnCol = btnCol;
            }
            ConfigStore.save(appCtx, key, targets);
            // 成功必须有日志：否则面板/日志看不到结果，无法区分成功与静默失败
            log("签到成功：账号" + accId + " " + t.bot
                    + "（累计 " + t.successCount + " 次，下次 " + Text.formatTime(t.nextAt) + "）");
        } else {
            log("签到成功但目标已被删除（账号" + accId + " chatId=" + chatId + "）");
        }
    }

    static void setNextAt(List<ConfigStore.Target> targets, int idx, long when) {
        targets.get(idx).nextAt = when;
    }

    /** 异步/跨线程安全：按 (chatId, bot) 定位后写 nextAt（目标被删则忽略）。 */
    static void setNextAtFor(long accId, long chatId, String bot, long when) {
        if (android.os.Looper.myLooper() != handler.getLooper()) {
            handler.post(() -> setNextAtFor(accId, chatId, bot, when));
            return;
        }
        String key = "u" + accId;
        List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
        int idx = indexOfTarget(targets, chatId, bot);
        if (idx >= 0) {
            targets.get(idx).nextAt = when;
            ConfigStore.save(appCtx, key, targets);
        }
    }

    static int getFailCount(List<ConfigStore.Target> targets, int idx) {
        return targets.get(idx).failCount;
    }

    static void setFailCount(List<ConfigStore.Target> targets, int idx, int v) {
        targets.get(idx).failCount = v;
    }


    static long computeNext(long now) {
        int anchor = ConfigStore.timeAnchorMinutes(appCtx);
        int window = ConfigStore.windowMinutes(appCtx);
        long jitter = window > 0 ? (long) (Math.random() * window * 60_000L) : 0L;
        if (anchor < 0) {
            return now + cycleMs() + jitter;
        }
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(now);
        cal.set(java.util.Calendar.HOUR_OF_DAY, anchor / 60);
        cal.set(java.util.Calendar.MINUTE, anchor % 60);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        long next = cal.getTimeInMillis() + jitter;
        if (next <= now) next += 86_400_000L;
        return next;
    }

    // ---- 其它工具 ----


    static Class<?> tryLoad(String name) {
        try {
            return loader.loadClass(name);
        } catch (Throwable t) {
            return null;
        }
    }

    static long hostVersionCode() {
        try {
            android.content.pm.PackageInfo pi = appCtx.getPackageManager()
                    .getPackageInfo(appCtx.getPackageName(), 0);
            // getLongVersionCode() 需 API 28+；低版本用 32 位 versionCode（对 TGX 够用）
            if (android.os.Build.VERSION.SDK_INT >= 28) return pi.getLongVersionCode();
            @SuppressWarnings("deprecation")
            int legacy = pi.versionCode;
            return legacy & 0xFFFFFFFFL;
        } catch (Throwable t) {
            return 0L;
        }
    }

    static SharedPreferences prefs() {
        return appCtx.getSharedPreferences("tgx_autosign", Context.MODE_PRIVATE);
    }

    /** 账号显示名（GetMe 时记录的 firstName+lastName）；无则返回空串。 */
    public static String accountName(long userId) {
        try {
            String n = prefs().getString("accname_u" + userId, "");
            return n != null ? n.trim() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /** 面向用户的账号标签：「账号ID（显示名）」，无显示名时只给 ID。
     *  通知中心 / 统计 / 通知栏 / 对话消息 / 命令回执 / 运行日志统一用它，
     *  避免多账号时一串数字分不清谁是谁。 */
    public static String accTag(long id) {
        if (id <= 0) return "账号…";
        String nm = accountName(id);
        return nm.isEmpty() ? "账号" + id : "账号" + id + "（" + nm + "）";
    }

    static void log(String msg) {
        try {
            synchronized (LOG_RING) {
                LOG_RING.addLast("[" + Text.formatTime(System.currentTimeMillis()) + "] " + msg);
                while (LOG_RING.size() > LOG_RING_MAX) LOG_RING.pollFirst();
            }
            if (sink != null) sink.info(TAG, msg);
            else Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    static void logErr(String msg, Throwable t) {
        try {
            synchronized (LOG_RING) {
                LOG_RING.addLast("[" + Text.formatTime(System.currentTimeMillis()) + "][E] " + msg
                        + (t != null ? " : " + t : ""));
                while (LOG_RING.size() > LOG_RING_MAX) LOG_RING.pollFirst();
            }
            if (sink != null) sink.error(TAG, msg, t);
            else Log.e(TAG, msg, t != null ? t : new RuntimeException(msg));
        } catch (Throwable ignored) {
        }
    }
}
