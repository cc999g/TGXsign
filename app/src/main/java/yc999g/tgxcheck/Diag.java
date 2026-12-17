package yc999g.tgxcheck;

import java.util.ArrayList;
import java.util.List;

import static yc999g.tgxcheck.Drawer.drawerHookInstalled;
import static yc999g.tgxcheck.SignEngine.*;

/**
 * Diag —— 面板诊断、统计与日志/未识别池（v1.1.0 从 SignEngine 拆出）。
 * 与原引擎同包，直接使用包内静态状态（LOG_RING / sym / knownAccounts 等）。
 */
final class Diag {

    private Diag() {
    }

    static java.util.ArrayDeque<String> logSnapshot() {
        synchronized (LOG_RING) {
            return new java.util.ArrayDeque<>(LOG_RING);
        }
    }

    static void clearLogs() {
        synchronized (LOG_RING) {
            LOG_RING.clear();
        }
        log("日志已清空（面板）");
    }

    /** 面板：统计快照（每账号每目标的一行摘要）。 */
    static List<String> statsSnapshot() {
        List<String> out = new ArrayList<>();
        long t0 = todayStartMs();
        long now = System.currentTimeMillis();
        for (long uid : knownAccounts()) {
            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, "u" + uid);
            int signed = 0, totalOk = 0;
            for (ConfigStore.Target t : targets) {
                if (!t.enabled || t.pauseUntil > now) continue;
                totalOk++;
                if (t.last >= t0) signed++;
            }
            String nm = SignEngine.accountName(uid);
            out.add("账号 " + uid + (nm.isEmpty() ? "" : "（" + nm + "）")
                    + "：今日 " + signed + "/" + totalOk + "，共 " + targets.size() + " 目标");
            for (ConfigStore.Target t : targets) {
                StringBuilder b = new StringBuilder("  · ").append(t.bot)
                        .append(" 成功").append(t.successCount).append(" 次");
                if (t.failCount > 0) b.append("，连败 ").append(t.failCount);
                if (t.last > 0) b.append("，上次 ").append(Text.formatTime(t.last));
                if (t.last >= t0) b.append("（今日已签）");
                if (t.pauseUntil > now) b.append("，暂停中");
                else if (!t.enabled) b.append("，冻结");
                out.add(b.toString());
            }
        }
        if (out.isEmpty()) out.add("（还没有识别到账号）");
        return out;
    }

    static List<String> diagLines() {
        List<String> out = new ArrayList<>();
        Symbols s = sym;
        out.add("模块版本：" + MODULE_VERSION + " (" + MODULE_VERSION_CODE + ")");
        out.add("Client 发送路径：" + (SEND_METHOD != null
                ? SEND_METHOD.getName() + "(" + HANDLER_CLS.getName() + ")" : "未发现"));
        out.add("宿主：" + appCtx.getPackageName() + " v"
                + hostVersionName() + " (" + hostVersionCode() + ")");
        out.add("TDLib 符号：" + (s != null && s.tdlibCls != null ? s.tdlibCls.getName() : "未发现（等待后台扫描）"));
        out.add("Manager：" + (s != null && s.managerCls != null ? s.managerCls.getName() : "未发现（回退活跃实例模式）"));
        out.add("Manager.getTdlib 枚举：" + (s != null && s.mGetTdlib != null ? "可用" : "不可用")
                + " · readAccountNum：" + (s != null && s.mAccountNum != null ? "可用" : "不可用"));
        out.add("Tdlib 构造器 Hook：" + (tdlibCtorHooked > 0 ? tdlibCtorHooked + " 个（新实例自动登记）" : "未挂接"));
        out.add("消息流挂接：" + (updateHookInstalled ? "已挂接" : "未挂接"));
        out.add("按钮学习监听：" + (SEND_HOOKED.get() ? "已挂接" : "未挂接")
                + " · 零点击自动学习：" + (ConfigStore.autoLearn(appCtx) ? "开" : "关")
                + " · 学一次同步全部账号：" + (ConfigStore.learnAll(appCtx) ? "开" : "关"));
        out.add("Activity 跟踪：" + (panelActivity != null ? "正常" : "未捕获（面板可能打不开）"));
        out.add("抽屉入口：" + (drawerHookInstalled ? "已挂接（侧边菜单「设置」下方）" : "未挂接"));
        List<Long> accs = knownAccounts();
        out.add("已识别账号：" + accs.size() + " 个");
        int syncOn = 0;
        for (long id : accs) {
            if (ConfigStore.accSyncEnabled(appCtx, id)) syncOn++;
        }
        out.add("接收自动同步：" + syncOn + "/" + accs.size()
                + " 个账号开（学习的新目标只同步到这些账号）");
        for (long id : accs) {
            int n = ConfigStore.load(appCtx, "u" + id).size();
            Long own = ownChatByUser.get(id);
            String nm = SignEngine.accountName(id);
            out.add("  账号" + id + (nm.isEmpty() ? "" : "（" + nm + "）")
                    + (tdlibByUser.get(id) != null ? " [在线]" : " [不在线]")
                    + "：目标 " + n + " 个，收藏夹"
                    + (own != null && own > 0 ? "已就绪" : "未就绪（等待 GetMe）"));
        }
        return out;
    }

    // ---- 未识别回复池 ----
    static final java.util.ArrayDeque<String> UNK_POOL = new java.util.ArrayDeque<>();

    static void addToUnk(long accId, String bot, String text) {
        try {
            if (text == null || text.isEmpty()) return;
            synchronized (UNK_POOL) {
                String line = bot + "\u0001" + Text.firstLine(text) + "\u0001acc" + accId;
                if (UNK_POOL.contains(line)) return;
                UNK_POOL.addLast(line);
                while (UNK_POOL.size() > 30) UNK_POOL.pollFirst();
            }
        } catch (Throwable ignored) {
        }
    }

    static String unkSnapshot() {
        synchronized (UNK_POOL) {
            StringBuilder sb = new StringBuilder();
            int i = 1;
            for (String s : UNK_POOL) {
                String[] parts = s.split("\u0001", -1);
                sb.append(i++).append(". ").append(parts.length > 2 ? parts[2] : "")
                        .append(' ').append(parts.length > 0 ? parts[0] : "")
                        .append("：").append(parts.length > 1 ? parts[1] : "").append('\n');
            }
            return sb.length() == 0 ? "（池子是空的：最近没有未识别的回复）" : sb.toString();
        }
    }

    static void clearUnk() {
        synchronized (UNK_POOL) {
            UNK_POOL.clear();
        }
        log("未识别回复池已清空");
    }

}
