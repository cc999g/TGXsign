package yc999g.tgxcheck;

import java.util.ArrayList;
import java.util.List;
import static yc999g.tgxcheck.SignEngine.*;

/**
 * Commands —— 从 SignEngine 拆出的职责模块（v1.17.0 结构重构）。
 *
 * 与原引擎同包，使用包内可见的静态状态；方法均为静态无状态调用。
 */
final class Commands {

    static void doCommand(Object tdlib, long accId, String text) {
        try {
            String body = text.substring(CMD_PREFIX.length()).trim();
            String[] tk = body.isEmpty() ? new String[0] : body.split("\\s+");
            if (tk.length == 0 || tk[0].equalsIgnoreCase("help")) {
                sendToSaved(tdlib, accId, helpText());
                return;
            }
            String cmd = tk[0].toLowerCase(java.util.Locale.ROOT);
            boolean all = Text.hasFlag(tk, "--all");
            String key = "u" + accId;

            switch (cmd) {
                case "add":
                    cmdAdd(tdlib, accId, tk, all, key);
                    return;
                case "del":
                    cmdDel(tdlib, accId, tk, all, key);
                    return;
                case "push":
                    cmdPush(tdlib, accId, tk, all, key);
                    return;
                case "block":
                    cmdBlock(tdlib, accId, tk, all, key);
                    return;
                case "unblock":
                    cmdUnblock(tdlib, accId, tk, all, key);
                    return;
                case "list":
                    cmdList(tdlib, accId, tk, all, key);
                    return;
                case "interval":
                    cmdInterval(tdlib, accId, tk, all, key);
                    return;
                case "window":
                    cmdWindow(tdlib, accId, tk, all, key);
                    return;
                case "on":
                    cmdOn(tdlib, accId, tk, all, key);
                    return;
                case "off":
                    cmdOff(tdlib, accId, tk, all, key);
                    return;
                case "learn":
                    cmdLearn(tdlib, accId, tk, all, key);
                    return;
                case "btn":
                    cmdBtn(tdlib, accId, tk, all, key);
                    return;
                case "test":
                    cmdTest(tdlib, accId, tk, all, key);
                    return;
                case "time":
                    cmdTime(tdlib, accId, tk, all, key);
                    return;
                case "notify":
                    cmdNotify(tdlib, accId, tk, all, key);
                    return;
                case "notes":
                    cmdNotes(tdlib, accId, tk, all, key);
                    return;
                case "log":
                    cmdLog(tdlib, accId, tk, all, key);
                    return;
                case "auto":
                    cmdAuto(tdlib, accId, tk, all, key);
                    return;
                case "learnall":
                    cmdLearnall(tdlib, accId, tk, all, key);
                    return;
                case "syncacc":
                    cmdSyncacc(tdlib, accId, tk, all, key);
                    return;
                case "openrun":
                    cmdOpenrun(tdlib, accId, tk, all, key);
                    return;
                case "entry":
                    cmdEntry(tdlib, accId, tk, all, key);
                    return;
                case "rescan":
                    cmdRescan(tdlib, accId, tk, all, key);
                    return;
                case "lenient":
                    cmdLenient(tdlib, accId, tk, all, key);
                    return;
                case "kw":
                    cmdKw(tdlib, accId, tk, all, key);
                    return;
                case "pause":
                    cmdPause(tdlib, accId, tk, all, key);
                    return;
                case "resume":
                    cmdResume(tdlib, accId, tk, all, key);
                    return;
                case "unk":
                    cmdUnk(tdlib, accId, tk, all, key);
                    return;
                case "stats":
                    cmdStats(tdlib, accId, tk, all, key);
                    return;
                case "export":
                    cmdExport(tdlib, accId, tk, all, key);
                    return;
                case "import":
                    cmdImport(tdlib, accId, tk, all, key);
                    return;
                default:
                    cmdUnknown(tdlib, accId, tk, all, key);
                    return;
            }
        } catch (Throwable t) {
            logErr("doCommand failed", t);
            try {
                sendToSaved(tdlib, accId, "[TGX自动签到] 命令执行出错：" + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /** /sign add */
    static void cmdAdd(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 3) { sendToSaved(tdlib, accId, "用法: /sign add @bot /命令 [关键词1,关键词2] [--all]"); return; }
        String bot = Text.normalizeBot(tk[1]);
        String command = tk[2];
        String keywords = (tk.length > 3 && !tk[3].startsWith("--")) ? tk[3] : "";
        if (all) {
            int applied = 0;
            for (long uid : snapshotAccounts()) {
                if (uid == accId) continue;   // 末尾单独加当前账号，避免重复计数
                addTarget("u" + uid, bot, command, keywords);
                applied++;
            }
            addTarget(key, bot, command, keywords);
            sendToSaved(tdlib, accId, "[TGX自动签到] 已为 " + (applied + 1) + " 个已发现账号添加 "
                    + bot + " " + command + "（账号随发现自动生效）");
        } else {
            addTarget(key, bot, command, keywords);
            sendToSaved(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " 已添加 " + bot
                    + " " + command + "。第一轮会自动解析机器人并发送命令；有内联按钮时用 /sign learn " + bot + " 学习");
        }
        return;
    }

    /** /sign del */
    static void cmdDel(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) { sendToSaved(tdlib, accId, "用法: /sign del @bot [--all]"); return; }
        String bot = Text.normalizeBot(tk[1]);
        if (all) {
            for (String k : ConfigStore.knownAccountKeys(appCtx)) removeTarget(k, bot);
            sendToSaved(tdlib, accId, "[TGX自动签到] 已从全部账号删除 " + bot);
        } else {
            removeTarget(key, bot);
            sendToSaved(tdlib, accId, "[TGX自动签到] " + accTag(accId) + " 已删除 " + bot);
        }
        return;
    }

    /** /sign push */
    static void cmdPush(Object tdlib, long accId, String[] tk, boolean all, String key) {
        int[] r = pushTargetsToAllAccounts(accId);
        sendToSaved(tdlib, accId, "[TGX自动签到] 已把当前账号 " + r[0]
                + " 个目标同步到其他已发现账号"
                + (r[1] > 0 ? "（" + r[1] + " 个群/频道目标已跳过：群 chatId 因账号而异，需在该账号所在群内学习）" : ""));
        return;
    }

    /** /sign block */
    static void cmdBlock(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) { sendToSaved(tdlib, accId, "用法: /sign block @bot"); return; }
        String bot = Text.normalizeBot(tk[1]);
        ConfigStore.blockBot(appCtx, bot);
        sendToSaved(tdlib, accId, "[TGX自动签到] 已排除 " + bot
                + "：不再自动学习/推送。用 /sign unblock " + bot + " 取消");
        return;
    }

    /** /sign unblock */
    static void cmdUnblock(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) { sendToSaved(tdlib, accId, "用法: /sign unblock @bot"); return; }
        String bot = Text.normalizeBot(tk[1]);
        ConfigStore.unblockBot(appCtx, bot);
        sendToSaved(tdlib, accId, "[TGX自动签到] 已取消排除 " + bot);
        return;
    }

    /** /sign list */
    static void cmdList(Object tdlib, long accId, String[] tk, boolean all, String key) {
        StringBuilder sb = new StringBuilder("[TGX自动签到] 配置：\n");
        sb.append("总开关: ").append(ConfigStore.enabled(appCtx) ? "开" : "关").append('\n');
        sb.append("间隔: ").append(ConfigStore.intervalHours(appCtx)).append(" 小时，窗口 ")
                .append(ConfigStore.windowMinutes(appCtx)).append(" 分钟\n");
        sb.append("当前账号: ").append(accTag(accId)).append('\n');
        List<String> keys = new ArrayList<>(ConfigStore.knownAccountKeys(appCtx));
        if (!keys.contains(key)) keys.add(key);
        for (String k : keys) {
            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, k);
            long kid = 0L;
            try {
                kid = Long.parseLong(k.startsWith("u") ? k.substring(1) : k);
            } catch (Throwable ignored) {
            }
            sb.append(accTag(kid)).append(": ");
            if (targets.isEmpty()) {
                sb.append("(无目标)");
            } else {
        for (ConfigStore.Target t : targets) {
                    sb.append('\n').append("  ").append(t.bot).append(' ').append(t.command)
                            .append(t.chatId == 0 ? " (未解析)" : " (chatId=" + t.chatId + ")")
                            .append(!t.btnData.isEmpty() ? " 按钮型「" + t.btnText + "」" : "")
                            .append(t.enabled ? "" : " [停用]")
                            .append(t.pauseUntil > System.currentTimeMillis() ? " [暂停中]" : "")
                            .append(t.btnRow >= 0 ? " 按钮" + t.btnRow + ":" + t.btnCol : "")
                            .append("\n    上次成功: ").append(t.last == 0 ? "无" : Text.formatTime(t.last))
                            .append(" / 下次计划: ").append(t.nextAt == 0 ? "立即" : Text.formatTime(t.nextAt));
                }
            }
            sb.append('\n');
        }
        List<String> blocked = ConfigStore.blockedBots(appCtx);
        if (!blocked.isEmpty()) {
            sb.append("排除名单: ");
            for (int i = 0; i < blocked.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(blocked.get(i));
            }
            sb.append('\n');
        }
        sendToSaved(tdlib, accId, sb.toString());
        return;
    }

    /** /sign interval */
    static void cmdInterval(Object tdlib, long accId, String[] tk, boolean all, String key) {
        ConfigStore.setIntervalHours(appCtx, Text.parseInt(tk, 1, 24));
        if (ConfigStore.timeAnchorMinutes(appCtx) >= 0) {
            sendToSaved(tdlib, accId, "[TGX自动签到] 间隔已存为 " + ConfigStore.intervalHours(appCtx)
                    + " 小时（当前为每日定时模式，/sign time - 切换后生效）");
        } else {
            SignEngine.rescheduleAll("间隔改为 " + ConfigStore.intervalHours(appCtx) + " 小时");
            sendToSaved(tdlib, accId, "[TGX自动签到] 签到间隔已设为 " + ConfigStore.intervalHours(appCtx) + " 小时");
        }
        return;
    }

    /** /sign window */
    static void cmdWindow(Object tdlib, long accId, String[] tk, boolean all, String key) {
        ConfigStore.setWindowMinutes(appCtx, Text.parseInt(tk, 1, 60));
        SignEngine.rescheduleAll("窗口改为 " + ConfigStore.windowMinutes(appCtx) + " 分钟");
        sendToSaved(tdlib, accId, "[TGX自动签到] 随机窗口已设为 " + ConfigStore.windowMinutes(appCtx) + " 分钟");
        return;
    }

    /** /sign on */
    static void cmdOn(Object tdlib, long accId, String[] tk, boolean all, String key) {
    ConfigStore.setEnabled(appCtx, true);
                        sendToSaved(tdlib, accId, "[TGX自动签到] 已开启"); return;
    }

    /** /sign off */
    static void cmdOff(Object tdlib, long accId, String[] tk, boolean all, String key) {
    ConfigStore.setEnabled(appCtx, false);
                        sendToSaved(tdlib, accId, "[TGX自动签到] 已关闭"); return;
    }

    /** /sign learn */
    static void cmdLearn(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) { sendToSaved(tdlib, accId, "用法: /sign learn @bot"); return; }
        String bot = Text.normalizeBot(tk[1]);
        boolean ok = editTarget(key, bot, (ts, i) -> ts.get(i).learn = true);
        sendToSaved(tdlib, accId, ok ? "[TGX自动签到] 已进入学习模式。下一条来自 " + bot
                + " 的回复里的按钮会被列出，然后用 /sign btn " + bot + " 行:列 学习。可先 /sign test " + bot + " 触发"
                : accTag(accId) + " 没有目标 " + bot);
        return;
    }

    /** /sign btn */
    static void cmdBtn(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 3) { sendToSaved(tdlib, accId, "用法: /sign btn @bot 行:列"); return; }
        String bot = Text.normalizeBot(tk[1]);
        String[] rc = tk[2].split(":");
        if (rc.length != 2) { sendToSaved(tdlib, accId, "行:列 格式应为 0:1"); return; }
        int br = Text.parseIntSafe(rc[0], -1);
        int bc = Text.parseIntSafe(rc[1], -1);
        if (br < 0 || bc < 0) { sendToSaved(tdlib, accId, "行:列 格式应为 0:1（非负整数）"); return; }
        boolean ok = editTarget(key, bot, (ts, i) -> {
            ts.get(i).btnRow = br;
            ts.get(i).btnCol = bc;
        });
        sendToSaved(tdlib, accId, ok ? "[TGX自动签到] " + bot + " 已学习按钮 " + br + ":" + bc
                + "（下次签到自动按压）" : accTag(accId) + " 没有目标 " + bot);
        return;
    }

    /** /sign test */
    static void cmdTest(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) { sendToSaved(tdlib, accId, "用法: /sign test @bot"); return; }
        String bot = Text.normalizeBot(tk[1]);
        boolean ok = editTarget(key, bot, (ts, i) -> ts.get(i).nextAt = 0L);
        if (!ok) { sendToSaved(tdlib, accId, accTag(accId) + " 没有目标 " + bot); return; }
        FORCE_PRESS.add(accId + "#" + bot);
        handler.postDelayed(() -> startCycle(System.currentTimeMillis()), 3000L);
        sendToSaved(tdlib, accId, "[TGX自动签到] 3 秒后立即执行 " + bot);
        return;
    }

    /** /sign time */
    static void cmdTime(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) {
            int a = ConfigStore.timeAnchorMinutes(appCtx);
            sendToSaved(tdlib, accId, a >= 0
                    ? "[TGX自动签到] 当前模式：每天 " + String.format("%02d:%02d", a / 60, a % 60)
                    + "（± " + ConfigStore.windowMinutes(appCtx) + " 分钟随机）\n用法: /sign time HH:mm 改时间 / /sign time - 改回间隔"
                    : "[TGX自动签到] 当前模式：每隔 " + ConfigStore.intervalHours(appCtx)
                    + " 小时\n用法: /sign time HH:mm 改为每天定时");
            return;
        }
        if ("-".equals(tk[1])) {
            ConfigStore.setTimeAnchorMinutes(appCtx, -1);
            SignEngine.rescheduleAll("切换为间隔模式");
            sendToSaved(tdlib, accId, "[TGX自动签到] 已切换为间隔模式：每隔 " + ConfigStore.intervalHours(appCtx) + " 小时");
        } else {
            String[] hm = tk[1].split(":");
            if (hm.length != 2) { sendToSaved(tdlib, accId, "时间格式应为 HH:mm"); return; }
            int hh = Text.parseIntSafe(hm[0], -1);
            int mm = Text.parseIntSafe(hm[1], -1);
            if (hh < 0 || mm < 0 || mm > 59) { sendToSaved(tdlib, accId, "时间格式应为 HH:mm（0-23 时，0-59 分）"); return; }
            int minutes = hh * 60 + mm;
            if (minutes < 0 || minutes >= 1440) { sendToSaved(tdlib, accId, "时间超出范围"); return; }
            ConfigStore.setTimeAnchorMinutes(appCtx, minutes);
            SignEngine.rescheduleAll("切换为每天 " + tk[1]);
            sendToSaved(tdlib, accId, "[TGX自动签到] 已设为每天 " + tk[1]
                    + " 签到（± " + ConfigStore.windowMinutes(appCtx) + " 分钟随机）");
        }
        return;
    }

    /** /sign notify */
    static void cmdNotify(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) {
            String cur = ConfigStore.notifyTarget(appCtx);
            sendToSaved(tdlib, accId, "[TGX自动签到] 通知目标：" + (cur.isEmpty() ? "收藏夹" : cur)
                    + "，自动删除：" + (ConfigStore.autoDeleteMinutes(appCtx) > 0
                    ? ConfigStore.autoDeleteMinutes(appCtx) + " 分钟后" : "关")
                    + "\n用法: /sign notify @频道|@群|@bot|-100chatId|- [自动删除分钟]"
                    + "\nbot 需先 /start；频道/群需本账号有发信权限"
                    + "\n示例：/sign notify @日志频道 30 —— 发到频道，30 分钟后自动删");
            return;
        }
        String v = tk[1].trim();
        if (tk.length > 2) {
            int m = Text.parseIntSafe(tk[2], 0);
            ConfigStore.setAutoDeleteMinutes(appCtx, Math.max(0, m));
        }
        if (v.equals("-")) {
            ConfigStore.setNotifyTarget(appCtx, "");
            sendToSaved(tdlib, accId, "[TGX自动签到] 通知目标已恢复为收藏夹（自动删除："
                    + (ConfigStore.autoDeleteMinutes(appCtx) > 0
                    ? ConfigStore.autoDeleteMinutes(appCtx) + " 分钟" : "关") + "）");
        } else {
            if (!v.startsWith("@") && !v.startsWith("-")) v = "@" + v;
            ConfigStore.setNotifyTarget(appCtx, v);
            sendToSaved(tdlib, accId, "[TGX自动签到] 通知目标已设为 " + v
                    + "，自动删除：" + (ConfigStore.autoDeleteMinutes(appCtx) > 0
                    ? ConfigStore.autoDeleteMinutes(appCtx) + " 分钟后" : "关")
                    + "（本条即发往新目标，收到说明配置成功）");
        }
        return;
    }

    /** /sign notes */
    static void cmdNotes(Object tdlib, long accId, String[] tk, boolean all, String key) {
        StringBuilder sb = new StringBuilder("[TGX自动签到] 通知中心（最近 20 条）：\n");
        List<ConfigStore.Note> notes = ConfigStore.loadNotes(appCtx);
        int from = Math.max(0, notes.size() - 20);
        for (int j = from; j < notes.size(); j++) {
            ConfigStore.Note n = notes.get(j);
            sb.append(Text.formatTime(n.t)).append(" 账号").append(n.acc)
                    .append(' ').append(Text.firstLine(n.text)).append('\n');
        }
        if (notes.isEmpty()) sb.append("（空）还没有事件");
        sendToSaved(tdlib, accId, sb.toString());
        return;
    }

    /** /sign log：对话推送开关（结果/学习/摘要是否发到收藏夹或通知目标）。 */
    static void cmdLog(Object tdlib, long accId, String[] tk, boolean all, String key) {
        boolean v = !ConfigStore.logSaved(appCtx);
        ConfigStore.setLogSaved(appCtx, v);
        sendToSaved(tdlib, accId, "[TGX自动签到] 对话推送（收藏夹/通知目标）: "
                + (v ? "开（本条即从对话发出，24 小时后自动删除）"
                     : "关（后续通知只进模块通知中心，面板·通知中心或 /sign notes 查看）"));
        return;
    }

    /** /sign auto */
    static void cmdAuto(Object tdlib, long accId, String[] tk, boolean all, String key) {
        boolean v = !ConfigStore.autoLearn(appCtx);
        ConfigStore.setAutoLearn(appCtx, v);
        sendToSaved(tdlib, accId, "[TGX自动签到] 零点击自动学习: "
                + (v ? "开（bot 发带签到按钮的消息即自动加入并签到）" : "关"));
        return;
    }

    /** /sign learnall */
    static void cmdLearnall(Object tdlib, long accId, String[] tk, boolean all, String key) {
        boolean v = !ConfigStore.learnAll(appCtx);
        ConfigStore.setLearnAll(appCtx, v);
        sendToSaved(tdlib, accId, "[TGX自动签到] 学习后同步其他账号: " + (v
                ? "开（只同步到勾选「接收同步」的账号，/sign syncacc 查看）" : "关"));
        return;
    }

    /** /sign syncacc：查看/设置各账号「接收自动同步」。
     *  用法：/sign syncacc（列表） / /sign syncacc <账号ID> on|off */
    static void cmdSyncacc(Object tdlib, long accId, String[] tk, boolean all, String key) {
        List<Long> accs = snapshotAccounts();
        if (accs.isEmpty()) {
            sendToSaved(tdlib, accId, "[TGX自动签到] 还没有识别到账号（打开 TGX 稍等或面板点「识别账号」）");
            return;
        }
        if (tk.length >= 3) {
            final long uid;
            try {
                uid = Long.parseLong(tk[1].trim());
            } catch (Throwable t) {
                sendToSaved(tdlib, accId, "账号 ID 应为数字。用法: /sign syncacc <账号ID> on|off");
                return;
            }
            String mode = tk[2].trim().toLowerCase(java.util.Locale.ROOT);
            boolean on = mode.equals("on") || mode.equals("开");
            boolean off = mode.equals("off") || mode.equals("关");
            if (!on && !off) {
                sendToSaved(tdlib, accId, "只能是 on 或 off。用法: /sign syncacc <账号ID> on|off");
                return;
            }
            if (!accs.contains(uid)) {
                sendToSaved(tdlib, accId, "没有识别到账号 " + uid + "（/sign list 可查看全部账号）");
                return;
            }
            ConfigStore.setAccSyncEnabled(appCtx, uid, on);
            sendToSaved(tdlib, accId, "[TGX自动签到] " + accTag(uid) + " 接收自动同步: " + (on ? "开" : "关"));
            return;
        }
        StringBuilder sb = new StringBuilder("[TGX自动签到] 各账号「接收自动同步」状态：\n");
        for (long uid : accs) {
            String nm = SignEngine.accountName(uid);
            sb.append("  账号").append(uid).append(nm.isEmpty() ? "" : "（" + nm + "）")
                    .append("：").append(ConfigStore.accSyncEnabled(appCtx, uid) ? "开" : "关").append('\n');
        }
        sb.append("用法: /sign syncacc <账号ID> on|off（学习到的新目标只同步到开了的账号）");
        sendToSaved(tdlib, accId, sb.toString());
        return;
    }

    /** /sign openrun */
    static void cmdOpenrun(Object tdlib, long accId, String[] tk, boolean all, String key) {
        boolean v = !ConfigStore.openRun(appCtx);
        ConfigStore.setOpenRun(appCtx, v);
        sendToSaved(tdlib, accId, "[TGX自动签到] 每日首次打开自动签到: "
                + (v ? "开（每天第一次打开 TGX 时补签今日未完成目标，已签的不重复）" : "关"));
        return;
    }

    /** /sign entry：通知栏常驻入口开关。 */
    static void cmdEntry(Object tdlib, long accId, String[] tk, boolean all, String key) {
        boolean v = !ConfigStore.entryNotification(appCtx);
        ConfigStore.setEntryNotification(appCtx, v);
        Notify.postEntryNotification(appCtx);
        sendToSaved(tdlib, accId, "[TGX自动签到] 通知栏常驻入口: "
                + (v ? "开" : "关（面板可从侧边抽屉或任意聊天发 /sign 打开）"));
        return;
    }

    /** /sign rescan */
    static void cmdRescan(Object tdlib, long accId, String[] tk, boolean all, String key) {
        sym = null;
        userByTdlib.clear();
        tdlibByUser.clear();
        accountOrder.clear();
        handler.postDelayed(() -> {
            refreshAccounts();
            startCycle(System.currentTimeMillis());
        }, 1000L);
        sendToSaved(tdlib, accId, "[TGX自动签到] 已清除符号/账号缓存并重新发现（TGX 更新后用）");
        return;
    }

    /** /sign lenient */
    static void cmdLenient(Object tdlib, long accId, String[] tk, boolean all, String key) {
        boolean v = !ConfigStore.lenient(appCtx);
        ConfigStore.setLenient(appCtx, v);
        sendToSaved(tdlib, accId, "[TGX自动签到] 宽松模式: " + (v ? "开（发出即算成功）" : "关"));
        return;
    }

    /** /sign kw */
    static void cmdKw(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 3) { sendToSaved(tdlib, accId, "用法: /sign kw @bot 词1,词2"); return; }
        String bot = Text.normalizeBot(tk[1]);
        boolean ok = editTarget(key, bot, (ts, i) -> ts.get(i).keywords = Text.parseKeywords(tk[2]));
        sendToSaved(tdlib, accId, ok ? "[TGX自动签到] " + bot + " 判定词已更新为: " + tk[2]
                : accTag(accId) + " 没有目标 " + bot);
        return;
    }

    /** /sign pause */
    static void cmdPause(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) { sendToSaved(tdlib, accId, "用法: /sign pause @bot [天数=7]"); return; }
        String bot = Text.normalizeBot(tk[1]);
        int days = (tk.length > 2) ? Text.parseIntSafe(tk[2], 7) : 7;
        boolean ok = editTarget(key, bot, (ts, i) -> {
            ConfigStore.Target t = ts.get(i);
            t.pauseUntil = System.currentTimeMillis() + days * 86_400_000L;
            t.pendingSince = 0L;
        });
        sendToSaved(tdlib, accId, ok ? "[TGX自动签到] " + bot + " 已暂停 " + days + " 天（/sign resume @bot 恢复）"
                : accTag(accId) + " 没有目标 " + bot);
        return;
    }

    /** /sign resume */
    static void cmdResume(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length < 2) { sendToSaved(tdlib, accId, "用法: /sign resume @bot"); return; }
        String bot = Text.normalizeBot(tk[1]);
        boolean ok = editTarget(key, bot, (ts, i) -> {
            ts.get(i).pauseUntil = 0L;
            ts.get(i).nextAt = 0L;
        });
        sendToSaved(tdlib, accId, ok ? "[TGX自动签到] " + bot + " 已恢复"
                : accTag(accId) + " 没有目标 " + bot);
        return;
    }

    /** /sign unk */
    static void cmdUnk(Object tdlib, long accId, String[] tk, boolean all, String key) {
        if (tk.length > 1 && tk[1].equalsIgnoreCase("clear")) {
            Diag.clearUnk();
            sendToSaved(tdlib, accId, "[TGX自动签到] 未识别回复池已清空");
        } else {
            sendToSaved(tdlib, accId, "[TGX自动签到] 未识别回复池：\n" + Diag.unkSnapshot()
                    + "\n用 /sign kw @bot 词1,词2 补判定词");
        }
        return;
    }

    /** /sign stats */
    static void cmdStats(Object tdlib, long accId, String[] tk, boolean all, String key) {
        StringBuilder sb = new StringBuilder("[TGX自动签到] 统计 · " + accTag(accId) + "：\n");
        long t0 = todayStartMs();
        for (ConfigStore.Target t : ConfigStore.load(appCtx, key)) {
            sb.append("· ").append(t.bot)
                    .append(" 成功").append(t.successCount).append(" 次")
                    .append("，失败").append(t.failCount)
                    .append(t.last > 0 ? "，上次 " + Text.formatTime(t.last) : "")
                    .append(t.last >= t0 ? " 今日已签" : "")
                    .append(t.pauseUntil > System.currentTimeMillis() ? " 暂停中" : "")
                    .append('\n');
        }
        sendToSaved(tdlib, accId, sb.toString());
        return;
    }

    /** /sign export */
    static void cmdExport(Object tdlib, long accId, String[] tk, boolean all, String key) {
        String p = Backup.exportConfig();
        sendToSaved(tdlib, accId, p != null ? "[TGX自动签到] 已导出：" + p
                : "[TGX自动签到] 导出失败，看运行日志");
        return;
    }

    /** /sign import */
    static void cmdImport(Object tdlib, long accId, String[] tk, boolean all, String key) {
        String r = Backup.importConfig();
        sendToSaved(tdlib, accId, r != null ? "[TGX自动签到] 已导入：合并 " + r
                : "[TGX自动签到] 导入失败，看运行日志");
        return;
    }

    /** 未知子命令 */
    static void cmdUnknown(Object tdlib, long accId, String[] tk, boolean all, String key) {
        String cmd = tk.length == 0 ? "" : tk[0].toLowerCase(java.util.Locale.ROOT);
        sendToSaved(tdlib, accId, "未知命令: " + cmd + "\n" + helpText());
    }


    static String helpText() {
        return "[TGX自动签到] 用法（本条消息发给哪个账号就配置哪个账号；加 --all 配置全部已发现账号）：\n"
                + "/sign  打开操控面板（任意聊天发送）\n"
                + "/sign add @bot /checkin 成功,已签到 [--all]  添加目标（bot 可换成 @群用户名，即群签到）\n"
                + "/sign kw @bot 词1,词2  更新判定词\n"
                + "/sign pause @bot [天]  暂停目标（默认 7 天）/ resume 恢复\n"
                + "/sign unk  未识别回复池（unk clear 清空）\n"
                + "/sign stats  统计\n"
                + "/sign export / import  配置导出/导入（JSON）\n"
                + "/sign lenient  宽松模式（发出即算成功）\n"
                + "/sign del @bot [--all]  删除目标\n"
                + "/sign list  查看全部账号配置\n"
                + "/sign interval 24  按间隔模式时的间隔小时数（默认模式为每日定时）\n"
                + "/sign window 60  随机窗口（分钟，0 关闭）\n"
                + "/sign time 01:00  每天定时签到（默认 01:00；time - 改回按间隔）\n"
                + "/sign log  对话推送开关（默认开；关闭后通知不发到收藏夹/频道，只进模块通知中心）\n"
                + "/sign notify @频道|@群|@bot|- [自动删除分钟]  通知目标与自动删除（- 恢复收藏夹）\n"
                + "/sign notes  通知中心（最近事件，在模块内查看）\n"
                + "/sign rescan  TGX 更新后重新发现宿主符号\n"
                + "/sign learn @bot  学习按钮（下一条机器人回复的按钮会被列出）\n"
                + "/sign btn @bot 0:1  学习第 0 行第 1 列按钮\n"
                + "直接在 bot 里手动点一次签到按钮，模块也会自动学会该目标\n"
                + "群/频道签到：bot 在群或频道发带「签到」按钮的消息会自动加入并签到（不发言）；也可手动点一次学习\n"
                + "群命令签到：自己在群里发过 /命令@bot 的会自动学成该群的签到目标（也可 /sign add 手动加）\n"
                + "群回复键盘：在群里发过「签到」等文本（含回复键盘按钮按下）且 bot 有回复的，会自动学成该群该 bot 的命令签到\n"
                + "多步确认：bot 回「请确认签到」+ [确认] 按钮时自动按压确认（中间消息不再误判为已签）\n"
                + "私聊命令签到：给 bot 私聊里手动发过「签到」等签到指令（或 /checkin 类命令）的，会自动学成该 bot 的每日命令签到\n"
                + "/sign auto  零点击自动学习开关（默认开）：带签到按钮的消息自动加入并签到，手动点按钮/私聊发签到指令也会学习\n"
                + "/sign openrun  每日首次打开 TGX 自动补签开关（默认开，只补今日未签的目标）\n"
                + "/sign entry  通知栏常驻入口开关（默认开；关闭后从抽屉或 /sign 打开面板）\n"
                + "通知默认发到收藏夹，24 小时后自动删除；/sign notify @频道|@群|@bot 可改发到指定对话\n"
                + "/sign learnall  学习同步总开关（默认开）；实际只同步到勾选「接收同步」的账号\n"
                + "/sign syncacc  查看/设置各账号「接收自动同步」（/sign syncacc <账号ID> on|off）\n"
                + "/sign push  把当前账号全部目标复制到其他全部账号（显式操作，不受「接收同步」影响）\n"
                + "/sign block @bot  排除整只 bot（不再自动学习/推送）；/sign unblock @bot 取消\n"
                + "/sign test @bot  立即执行一次\n"
                + "/sign on / off  总开关\n"
                + "/sign help  本帮助";
    }

    static void addTarget(String key, String bot, String command, String keywords) {
        bot = Text.normalizeBot(bot);
        List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
        ConfigStore.Target t;
        int idx = ConfigStore.indexOf(targets, bot);
        if (idx >= 0) {
            t = targets.get(idx);
            t.command = command;
            t.keywords = Text.parseKeywords(keywords);
            t.enabled = true;
            t.nextAt = 0L;
            t.pendingSince = 0L;
            t.pendingMsgId = 0L;
        } else {
            t = new ConfigStore.Target();
            t.bot = bot;
            t.command = command;
            t.keywords = Text.parseKeywords(keywords);
            t.nextAt = 0L;
            targets.add(t);
        }
        ConfigStore.save(appCtx, key, targets);
    }

    static void removeTarget(String key, String bot) {
        List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
        int idx = ConfigStore.indexOf(targets, bot);
        if (idx >= 0) {
            targets.remove(idx);
            ConfigStore.save(appCtx, key, targets);
        }
    }

    /** 推送目标到其他账号；返回 {推送数, 跳过的群/频道数}。
     *  群/频道 chatId 是「本账号视角」的编号，跨账号复制会串号，因此一律跳过。 */
    static int[] pushTargetsToAllAccounts(long srcAcc) {
        int n = 0, skipped = 0;
        try {
            List<ConfigStore.Target> src = ConfigStore.load(appCtx, "u" + srcAcc);
            for (long uid : snapshotAccounts()) {
                if (uid == srcAcc) continue;
                String key = "u" + uid;
                List<ConfigStore.Target> dst = ConfigStore.load(appCtx, key);
                boolean changed = false;
                for (ConfigStore.Target s : src) {
                    if (s.chatId < 0) { skipped++; continue; }   // 群/频道：跨账号 chatId 无效
                    if (ConfigStore.isBlocked(appCtx, s.bot)) continue;
                    int idx = ConfigStore.mergeSlotOf(dst, s.chatId, s.bot);
                    ConfigStore.Target d;
                    if (idx >= 0) {
                        d = dst.get(idx);
                        // 已有可用配置（有命令或有票据）则不覆盖
                        if (!d.command.isEmpty() || !d.btnData.isEmpty()) continue;
                    } else {
                        d = new ConfigStore.Target();
                        dst.add(d);
                    }
                    d.bot = s.bot;
                    d.chatId = s.chatId;
                    d.command = s.command;
                    d.keywords = new ArrayList<>(s.keywords);
                    d.btnText = s.btnText;
                    d.btnRow = s.btnRow;
                    d.btnCol = s.btnCol;
                    d.btnData = "";        // 票据是本账号消息，不能跨账号复用
                    d.lastMsgId = 0L;
                    d.pendingSince = 0L;
                    d.pendingMsgId = 0L;
                    d.enabled = true;
                    d.pauseUntil = 0L;
                    d.nextAt = computeNext(System.currentTimeMillis());
                    changed = true;
                    n++;
                }
                if (changed) ConfigStore.save(appCtx, key, dst);
            }
            log("已把账号" + srcAcc + " 的 " + n + " 个目标推送到其他账号"
                    + (skipped > 0 ? "，跳过群/频道 " + skipped + " 个" : ""));
        } catch (Throwable t) {
            logErr("pushTargetsToAllAccounts failed", t);
        }
        return new int[]{n, skipped};
    }
}
