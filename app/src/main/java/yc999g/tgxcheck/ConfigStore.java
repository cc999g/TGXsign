package yc999g.tgxcheck;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 签到目标配置存储。
 *
 * 账号键为 userId（通过 TDLib GetMe 获得，跨重启/重排稳定），
 * 形如 "u123456789"。数据全部保存在 Telegram X 自身的
 * SharedPreferences（MODE_PRIVATE），不落外置存储、不上传。
 *
 * 目标 JSON 字段：
 *   bot / chatId / command / keywords / btnRow / btnCol / btnText /
 *   btnData / lastMsgId / learn / last / nextAt / failCount /
 *   pendingSince / pendingMsgId / enabled
 *   （含义见 Target 注释）
 */
public final class ConfigStore {

    public static final class Target {
        public String bot = "";
        public long chatId = 0L;
        public String command = "";
        public List<String> keywords = new ArrayList<>();
        public int btnRow = -1;
        public int btnCol = -1;
        public String btnText = "";
        /** 按钮回调数据（Base64）：用户手动点过一次后自动记录，用于直接按压该消息的按钮。 */
        public String btnData = "";
        /** 最近一次带有该按钮的消息 id（0 = 无票据，需要重新发命令换键盘）。 */
        public long lastMsgId = 0L;
        public boolean learn = false;
        public long last = 0L;
        public long nextAt = 0L;
        public int failCount = 0;
        public long pendingSince = 0L;
        public long pendingMsgId = 0L;
        public boolean enabled = true;
        /** 暂停截止时间戳（0 = 未暂停）。 */
        public long pauseUntil = 0L;
        /** 累计成功次数。 */
        public int successCount = 0;

        JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("bot", bot);
                o.put("chatId", chatId);
                o.put("command", command);
                JSONArray kw = new JSONArray();
                for (String k : keywords) kw.put(k);
                o.put("keywords", kw);
                o.put("btnRow", btnRow);
                o.put("btnCol", btnCol);
                o.put("btnText", btnText);
                o.put("btnData", btnData);
                o.put("lastMsgId", lastMsgId);
                o.put("learn", learn);
                o.put("last", last);
                o.put("nextAt", nextAt);
                o.put("failCount", failCount);
                o.put("pendingSince", pendingSince);
                o.put("pendingMsgId", pendingMsgId);
                o.put("enabled", enabled);
                o.put("pauseUntil", pauseUntil);
                o.put("successCount", successCount);
                return o;
            } catch (Throwable t) {
                return new JSONObject();
            }
        }

        static Target fromJson(JSONObject o) {
            Target t = new Target();
            try {
                t.bot = o.optString("bot", "");
                t.chatId = o.optLong("chatId", 0L);
                t.command = o.optString("command", "");
                JSONArray kw = o.optJSONArray("keywords");
                if (kw != null) {
                    for (int i = 0; i < kw.length(); i++) t.keywords.add(kw.optString(i, ""));
                }
                t.btnRow = o.optInt("btnRow", -1);
                t.btnCol = o.optInt("btnCol", -1);
                t.btnText = o.optString("btnText", "");
                t.btnData = o.optString("btnData", "");
                t.lastMsgId = o.optLong("lastMsgId", 0L);
                t.learn = o.optBoolean("learn", false);
                t.last = o.optLong("last", 0L);
                t.nextAt = o.optLong("nextAt", 0L);
                t.failCount = o.optInt("failCount", 0);
                t.pendingSince = o.optLong("pendingSince", 0L);
                t.pendingMsgId = o.optLong("pendingMsgId", 0L);
                t.enabled = o.optBoolean("enabled", true);
                t.pauseUntil = o.optLong("pauseUntil", 0L);
                t.successCount = o.optInt("successCount", 0);
            } catch (Throwable ignored) {
            }
            return t;
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("tgx_autosign", Context.MODE_PRIVATE);
    }

    // ============ 全局设置 ============

    public static int intervalHours(Context ctx) {
        return prefs(ctx).getInt("interval_hours", 24);
    }

    public static void setIntervalHours(Context ctx, int h) {
        prefs(ctx).edit().putInt("interval_hours", Math.max(1, h)).apply();
    }

    public static int windowMinutes(Context ctx) {
        return prefs(ctx).getInt("window_minutes", 60);
    }

    public static void setWindowMinutes(Context ctx, int m) {
        prefs(ctx).edit().putInt("window_minutes", Math.max(0, m)).apply();
    }

    public static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean("enabled", true);
    }

    public static void setEnabled(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("enabled", v).apply();
    }

    /** 每日定时签到时间（当天分钟数 0..1439，如 01:00 = 60）。
     *  -1 = 间隔模式（每 intervalHours 小时一次）。
     *  默认 60（每天 01:00）：默认按时间而非按间隔。 */
    public static int timeAnchorMinutes(Context ctx) {
        return prefs(ctx).getInt("time_anchor", 60);
    }

    public static void setTimeAnchorMinutes(Context ctx, int minutes) {
        prefs(ctx).edit().putInt("time_anchor", minutes).apply();
    }

    /** 是否把通知发到对话（收藏夹或设置的通知目标）。
     *  v1.2.1 语义升级（原「结果抄送到收藏夹」）：统一门禁所有通知事件，
     *  关闭后通知只进模块通知中心与（若开的）系统通知栏，不发任何对话；/sign log 切换。 */
    public static boolean logSaved(Context ctx) {
        return prefs(ctx).getBoolean("log_saved", true);
    }

    public static void setLogSaved(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("log_saved", v).apply();
    }

    /** 宽松模式：指令发出后超时无回复也按成功计。 */
    public static boolean lenient(Context ctx) {
        return prefs(ctx).getBoolean("lenient", false);
    }

    public static void setLenient(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("lenient", v).apply();
    }

    /** 补签截止（小时）：错过这么久后本轮跳过。 */
    public static int makeupHours(Context ctx) {
        return prefs(ctx).getInt("makeup_hours", 24);
    }

    public static void setMakeupHours(Context ctx, int h) {
        prefs(ctx).edit().putInt("makeup_hours", Math.max(1, h)).apply();
    }

    /** 每日摘要开关。 */
    public static boolean summaryEnabled(Context ctx) {
        return prefs(ctx).getBoolean("summary", true);
    }

    public static void setSummaryEnabled(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("summary", v).apply();
    }

    /** 零点击自动学习：私聊 bot 发来带「签到」按钮的消息时自动加入并立即按压。 */
    public static boolean autoLearn(Context ctx) {
        return prefs(ctx).getBoolean("auto_learn", true);
    }

    public static void setAutoLearn(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("auto_learn", v).apply();
    }

    /** 学习到的私聊按钮目标自动同步给已发现的其他账号（每账号自己发命令换键盘，无需逐号点击）。 */
    public static boolean learnAll(Context ctx) {
        return prefs(ctx).getBoolean("learn_all", true);
    }

    public static void setLearnAll(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("learn_all", v).apply();
    }

    /** 每日首次打开 TGX 时自动补签一次（只跑今日未签的目标；默认开）。 */
    public static boolean openRun(Context ctx) {
        return prefs(ctx).getBoolean("open_run", true);
    }

    public static void setOpenRun(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("open_run", v).apply();
    }

    /** 该账号是否「接收自动同步」：学习到新目标（按钮/私聊命令）时只同步到勾选了的账号。
     *  默认关——升级后不再无差别同步全部账号，由用户在面板·账号一览里逐个打开。 */
    public static boolean accSyncEnabled(Context ctx, long userId) {
        return prefs(ctx).getBoolean("sync_acc_u" + userId, false);
    }

    public static void setAccSyncEnabled(Context ctx, long userId, boolean v) {
        prefs(ctx).edit().putBoolean("sync_acc_u" + userId, v).apply();
    }

    /** 通知目标：空 = 收藏夹；@公开用户名 / 数字 chatId（频道、群或 bot，bot 需先 /start）。 */
    public static String notifyTarget(Context ctx) {
        return prefs(ctx).getString("notify_target", "");
    }

    public static void setNotifyTarget(Context ctx, String v) {
        prefs(ctx).edit().putString("notify_target", v == null ? "" : v.trim()).apply();
    }

    /** 事件是否推送到 Android 通知栏（与 Telegram 通知权限共用，未授权时静默跳过）。 */
    public static boolean notifyPush(Context ctx) {
        return prefs(ctx).getBoolean("notify_push", true);
    }

    public static void setNotifyPush(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("notify_push", v).apply();
    }

    /** 常驻通知栏入口（v1.2.0）：关闭后通知栏不再显示入口通知，面板改从抽屉或 /sign 打开。 */
    public static boolean entryNotification(Context ctx) {
        return prefs(ctx).getBoolean("entry_notification", true);
    }

    public static void setEntryNotification(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("entry_notification", v).apply();
    }

    /** 发到收藏夹/频道/群/通知目标的消息自动删除分钟数（0 = 不删）。
     *  v1.2.1 默认 1440（24 小时）；且删除持久化到待删清单，进程重启不漏删。 */
    public static int autoDeleteMinutes(Context ctx) {
        return prefs(ctx).getInt("auto_delete_minutes", 1440);
    }

    public static void setAutoDeleteMinutes(Context ctx, int v) {
        prefs(ctx).edit().putInt("auto_delete_minutes", Math.max(0, v)).apply();
    }

    // ============ 通知中心（模块内查看，上限 100 条） ============

    /** 通知条目：时间戳 + 账号 + 内容。 */
    public static final class Note {
        public long t;
        public long acc;
        public String text;

        public Note(long t, long acc, String text) {
            this.t = t;
            this.acc = acc;
            this.text = text;
        }
    }

    private static final int NOTE_MAX = 100;

    public static List<Note> loadNotes(Context ctx) {
        List<Note> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs(ctx).getString("notes", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                out.add(new Note(o.optLong("t", 0L), o.optLong("acc", 0L), o.optString("text", "")));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static void addNote(Context ctx, long acc, String text) {
        if (text == null || text.trim().isEmpty()) return;
        try {
            List<Note> notes = loadNotes(ctx);
            notes.add(new Note(System.currentTimeMillis(), acc, text));
            while (notes.size() > NOTE_MAX) notes.remove(0);
            saveNotes(ctx, notes);
        } catch (Throwable ignored) {
        }
    }

    public static void saveNotes(Context ctx, List<Note> notes) {
        try {
            JSONArray arr = new JSONArray();
            for (Note n : notes) {
                JSONObject o = new JSONObject();
                o.put("t", n.t);
                o.put("acc", n.acc);
                o.put("text", n.text);
                arr.put(o);
            }
            prefs(ctx).edit().putString("notes", arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void clearNotes(Context ctx) {
        prefs(ctx).edit().putString("notes", "[]").apply();
    }

    // ============ 排除名单（整只 bot 不自动学习、不推送） ============

    public static List<String> blockedBots(Context ctx) {
        List<String> out = new ArrayList<>();
        String csv = prefs(ctx).getString("blocked_bots", "");
        if (csv != null && !csv.isEmpty()) {
            for (String s : csv.split(",")) {
                if (!s.trim().isEmpty()) out.add(s.trim());
            }
        }
        return out;
    }

    public static boolean isBlocked(Context ctx, String bot) {
        if (bot == null || bot.isEmpty()) return false;
        for (String b : blockedBots(ctx)) {
            if (b.equalsIgnoreCase(bot)) return true;
        }
        return false;
    }

    public static void blockBot(Context ctx, String bot) {
        if (bot == null || bot.trim().isEmpty() || isBlocked(ctx, bot)) return;
        List<String> list = blockedBots(ctx);
        list.add(bot.trim());
        prefs(ctx).edit().putString("blocked_bots", joinCsv(list)).apply();
    }

    public static void unblockBot(Context ctx, String bot) {
        List<String> list = blockedBots(ctx);
        List<String> out = new ArrayList<>();
        for (String b : list) {
            if (!b.equalsIgnoreCase(bot)) out.add(b);
        }
        prefs(ctx).edit().putString("blocked_bots", joinCsv(out)).apply();
    }

    private static String joinCsv(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(l.get(i));
        }
        return sb.toString();
    }

    // ============ 目标增删改查（按账号 userId 键） ============

    /** 目标读写锁：引擎线程是唯一写者（面板经 postEditTarget/xxxFor 转发），
     *  load/save 各自整体加锁保证单调用原子与内存可见，防止未来有人在 UI 线程直写造成交错。
     *  注意：跨 load→修改→save 的原子性仍依赖「只在引擎线程改目标」的约定（见 SignEngine.postEditTarget）。 */
    static final Object TARGET_LOCK = new Object();

    public static List<Target> load(Context ctx, String accountKey) {
        List<Target> list = new ArrayList<>();
        try {
            JSONArray arr;
            synchronized (TARGET_LOCK) {
                arr = new JSONArray(prefs(ctx).getString("targets_" + accountKey, "[]"));
            }
            for (int i = 0; i < arr.length(); i++) {
                list.add(Target.fromJson(arr.getJSONObject(i)));
            }
        } catch (Throwable ignored) {
        }
        return list;
    }

    public static void save(Context ctx, String accountKey, List<Target> targets) {
        try {
            JSONArray arr = new JSONArray();
            for (Target t : targets) arr.put(t.toJson());
            String json = arr.toString();
            String key = "targets_" + accountKey;
            synchronized (TARGET_LOCK) {
                // 防误清空：旧配置存在但解析失败（损坏）时，拒绝用空列表覆写，避免一次坏 JSON 抹掉全部目标
                if (targets.isEmpty()) {
                    String old;
                    old = prefs(ctx).getString(key, null);
                    if (old != null && !old.equals("[]")) {
                        try {
                            new JSONArray(old);
                        } catch (Throwable corrupt) {
                            android.util.Log.e("TGX自动签到",
                                    "检测到损坏配置，拒绝空列表覆写: " + accountKey);
                            return;
                        }
                    }
                }
                prefs(ctx).edit().putString(key, json).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 列出已有配置的全部账号键（供 #sign list 展示）。 */
    public static List<String> knownAccountKeys(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            java.util.Map<String, ?> all = prefs(ctx).getAll();
            for (String k : all.keySet()) {
                if (k.startsWith("targets_")) out.add(k.substring("targets_".length()));
            }
        } catch (Throwable ignored) {
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** 按 bot（@username，忽略大小写）查找下标；找不到返回 -1。 */
    public static int indexOf(List<Target> targets, String bot) {
        for (int i = 0; i < targets.size(); i++) {
            if (targets.get(i).bot.equalsIgnoreCase(bot)) return i;
        }
        return -1;
    }

    /** 按 chatId 查找下标（按钮学习用，避免同名 bot 重复登记）；找不到返回 -1。 */
    public static int indexOfChat(List<Target> targets, long chatId) {
        for (int i = 0; i < targets.size(); i++) {
            if (targets.get(i).chatId == chatId && chatId != 0L) return i;
        }
        return -1;
    }

    /** 合并定位（导入/推送/学习共用）：① (chatId, bot) 精确 → ② 同 chatId 且未记录 bot 名的旧条目
     *  → ③ 同名 bot 的未解析（chatId=0）条目；找不到返回 -1。
     *  不能退到「第一个同名条目」：同名 bot 的私聊/群目标可能已解析，退错会覆盖有效条目；
     *  也不能只按 chatId 退：同一个群里可能同时有多个 bot 目标。 */
    public static int mergeSlotOf(List<Target> targets, long chatId, String bot) {
        if (chatId != 0L && bot != null && !bot.isEmpty()) {
            for (int i = 0; i < targets.size(); i++) {
                Target t = targets.get(i);
                if (t.chatId == chatId && t.bot.equalsIgnoreCase(bot)) return i;
            }
        }
        if (chatId != 0L) {
            for (int i = 0; i < targets.size(); i++) {
                Target t = targets.get(i);
                if (t.chatId == chatId && t.bot.isEmpty()) return i;
            }
        }
        if (bot != null) {
            for (int i = 0; i < targets.size(); i++) {
                Target t = targets.get(i);
                if (t.chatId == 0L && t.bot.equalsIgnoreCase(bot)) return i;
            }
        }
        return -1;
    }
}
