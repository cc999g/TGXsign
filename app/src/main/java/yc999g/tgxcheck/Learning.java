package yc999g.tgxcheck;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static yc999g.tgxcheck.SignEngine.*;

/**
 * Learning —— 从 SignEngine 拆出的职责模块（v1.17.0 结构重构）。
 *
 * 与原引擎同包，使用包内可见的静态状态；方法均为静态无状态调用。
 */
final class Learning {

    static void maybeAutoLearn(Object tdlib, long accId, Object msg, long chatId,
                                       List<ConfigStore.Target> targets) {
        try {
            if (accId <= 0) return;
            if (!ConfigStore.autoLearn(appCtx)) return;
            long date = Reflect.getLong(msg, "date") * 1000L;
            // 只处理刚收到的消息：TGX 启动时会回放历史消息，不能把旧按钮当今天的签到
            if (date <= 0L || System.currentTimeMillis() - date > 20 * 60_000L) return;
            if (Reflect.getField(msg, "forwardInfo") != null) return;  // 转发来的按钮不学
            Object[] sender = senderOf(msg);
            if (sender == null || ((Number) sender[0]).intValue() != 1) return;
            long senderId = ((Number) sender[1]).longValue();
            if (chatId > 0 && senderId != chatId) return;  // 私聊只认对方 bot 发来的
            Object kb = inlineKeyboard(msg);
            if (kb == null) return;
            BtnHit hit = signLikeButton(kb);
            if (hit == null) return;
            // 已有目标的去重：私聊一个会话只有一个对象，按 chatId 判即可；
            // 群里可能同时有多个 bot —— 若是「本 bot」已有目标则交给自动绑定刷新票据，
            // 是同群「另一个 bot」则继续学习（learnFromMessage 按 (chatId,bot) 落成独立目标）
            if (ConfigStore.indexOfChat(targets, chatId) >= 0) {
                if (chatId > 0) return;
                String un = cachedUsername(tdlib, senderId);
                if (un == null) return;   // 发送者用户名未缓存（已排队查询）：本条先跳过，下条再判
                for (ConfigStore.Target t : targets) {
                    if (t.chatId == chatId && t.bot.equalsIgnoreCase("@" + un)) return;
                }
            }
            log(accTag(accId) + " 自动识别" + (chatId > 0 ? "私聊" : "群") + "签到按钮「" + hit.text
                    + "」（chatId=" + chatId + "），自动学习并立即按压");
            learnFromMessage(tdlib, accId, msg, chatId, hit);
        } catch (Throwable t) {
            logErr("maybeAutoLearn failed", t);
        }
    }

    static BtnHit signLikeButton(Object keyboard) {
        try {
            Object rowsObj = Reflect.getField(keyboard, "rows");
            int rows = Array.getLength(rowsObj);
            for (int r = 0; r < rows; r++) {
                Object row = Array.get(rowsObj, r);
                int cols = Array.getLength(row);
                for (int c = 0; c < cols; c++) {
                    Object btn = Array.get(row, c);
                    byte[] d = callbackDataOf(btn);
                    if (d == null) continue;
                    String txt = String.valueOf(Reflect.getField(btn, "text"));
                    if (Text.isSignButtonText(txt)) return new BtnHit(d, txt, r, c);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static void learnFromMessage(Object tdlib, long accId, Object msg, long chatId, BtnHit hit) {
        try {
            final long messageId = Reflect.getLong(msg, "id");
            Object getChat = loader.loadClass("org.drinkless.tdlib.TdApi$GetChat")
                    .getConstructor(long.class).newInstance(chatId);
            sendFn(tdlib, getChat, chatRes -> {
                try {
                    Object type = Reflect.getField(chatRes, "type");
                    if (type == null) {
                        log("自动学习：聊天类型未知，跳过");
                        return;
                    }
                    int tc = Reflect.ctor(type);
                    final long botUserId;
                    if (tc == CTOR_CHAT_TYPE_PRIVATE) {
                        botUserId = Reflect.getLong(type, "userId");
                    } else if (tc == CTOR_CHAT_TYPE_BASIC_GROUP
                            || (tc == CTOR_CHAT_TYPE_SUPERGROUP && !Reflect.getBool(type, "isChannel"))) {
                        Object[] sender = senderOf(msg);
                        if (sender == null || ((Number) sender[0]).intValue() != 1) {
                            log("自动学习：群消息发送者不是用户/bot，跳过");
                            return;
                        }
                        botUserId = ((Number) sender[1]).longValue();
                    } else {
                        log("自动学习：频道等不支持的聊天类型，跳过");
                        return;
                    }
                    Object getUser = loader.loadClass("org.drinkless.tdlib.TdApi$GetUser")
                            .getConstructor(long.class).newInstance(botUserId);
                    sendFn(tdlib, getUser, userRes -> {
                        try {
                            Object ut = Reflect.getField(userRes, "type");
                            if (ut == null || Reflect.ctor(ut) != CTOR_USER_TYPE_BOT) {
                                log("自动学习：发送者不是 bot，跳过（chatId=" + chatId + "）");
                                return;
                            }
                            String un = unameOf(userRes);
                            String name = un.isEmpty() ? chatDisplayName(chatRes, chatId) : "@" + un;
                            final String bot = name;
                            // 统一切到引擎线程做配置写入，避免与调度/判定并发丢写
                            handler.post(() -> {
                                registerButtonTarget(tdlib, accId, chatId, messageId, bot, hit);
                                int idx = ConfigStore.indexOfChat(ConfigStore.load(appCtx, "u" + accId), chatId);
                                if (idx >= 0) pressButton(tdlib, accId, bot, hit, chatId, messageId);
                            });
                        } catch (Throwable t) {
                            logErr("自动学习按压失败", t);
                        }
                    });
                } catch (Throwable t) {
                    logErr("自动学习 GetChat 回调失败", t);
                }
            });
        } catch (Throwable t) {
            logErr("learnFromMessage failed", t);
        }
    }

    static void learnButtonTarget(Object tdlib, long chatId, long messageId, byte[] data) {
        try {
            ensureCtors();
            log("点击学习：开始解析 chatId=" + chatId + " msg=" + messageId);
            final long accId = accountKey(tdlib);
            if (accId <= 0) {
                registerTdlib(tdlib);
                log("按钮学习：账号身份未就绪（GetMe 在途），本次点击忽略，可再点一次");
                return;
            }
            Object getMsg = loader.loadClass("org.drinkless.tdlib.TdApi$GetMessage")
                    .getConstructor(long.class, long.class).newInstance(chatId, messageId);
            sendFn(tdlib, getMsg, result -> {
                try {
                    Class<?> msgCls = loader.loadClass("org.drinkless.tdlib.TdApi$Message");
                    if (result == null || !msgCls.isInstance(result)) {
                        log("按钮学习：读取消息失败（消息可能已被 bot 删除），本次忽略");
                        return;
                    }
                    Object kb = inlineKeyboard(result);
                    if (kb == null) {
                        log("按钮学习：该消息没有内联键盘，忽略");
                        return;
                    }
                    BtnHit hit = findButtonByData(kb, data);
                    if (hit == null) {
                        log("按钮学习：消息里的按钮与点击数据对不上（bot 可能已更新键盘），请再点一次");
                        return;
                    }
                    final BtnHit fhit = hit;
                    Object getChat = loader.loadClass("org.drinkless.tdlib.TdApi$GetChat")
                            .getConstructor(long.class).newInstance(chatId);
                    sendFn(tdlib, getChat, chatRes -> {
                        try {
                            Class<?> chatCls = loader.loadClass("org.drinkless.tdlib.TdApi$Chat");
                            if (chatRes == null || !chatCls.isInstance(chatRes)) {
                                log("按钮学习：GetChat 失败，忽略");
                                return;
                            }
                            Object type = Reflect.getField(chatRes, "type");
                            if (type == null) {
                                log("按钮学习：聊天类型未知，忽略");
                                return;
                            }
                            int tc = Reflect.ctor(type);
                            if (tc == CTOR_CHAT_TYPE_PRIVATE) {
                                long botUserId = Reflect.getLong(type, "userId");
                                Object getUser = loader.loadClass("org.drinkless.tdlib.TdApi$GetUser")
                                        .getConstructor(long.class).newInstance(botUserId);
                                sendFn(tdlib, getUser, userRes -> {
                                    try {
                                        Class<?> userCls = loader.loadClass("org.drinkless.tdlib.TdApi$User");
                                        if (userRes == null || !userCls.isInstance(userRes)) {
                                            log("按钮学习：GetUser 失败，忽略");
                                            return;
                                        }
                                        Object utype = Reflect.getField(userRes, "type");
                                        String username = unameOf(userRes);
                                        boolean isBot = utype != null && Reflect.ctor(utype) == CTOR_USER_TYPE_BOT;
                                        if (!isBot) {
                                            log("按钮学习：私聊对象不是 bot，忽略");
                                            return;
                                        }
                                        if (username.isEmpty()) {
                                            log("按钮学习：bot 没有公开用户名，无法登记目标");
                                            return;
                                        }
                                        handler.post(() -> registerButtonTarget(
                                                tdlib, accId, chatId, messageId, "@" + username, fhit));
                                    } catch (Throwable t) {
                                        logErr("按钮学习 GetUser 回调失败", t);
                                    }
                                });
                            } else if (tc == CTOR_CHAT_TYPE_BASIC_GROUP
                                    || tc == CTOR_CHAT_TYPE_SUPERGROUP) {
                                // 群与频道（supergroup isChannel）都支持：登记后靠 chatId+按钮票据直接按压，无需解析用户名
                                learnGroupButtonTarget(tdlib, accId, chatId, messageId, result, chatRes, fhit);
                            } else {
                                log("按钮学习：该聊天类型暂不支持（仅支持私聊 bot、群、频道）");
                            }
                        } catch (Throwable t) {
                            logErr("按钮学习 GetChat 回调失败", t);
                        }
                    });
                } catch (Throwable t) {
                    logErr("按钮学习 GetMessage 回调失败", t);
                }
            });
        } catch (Throwable t) {
            logErr("learnButtonTarget failed", t);
        }
    }

    static void learnGroupButtonTarget(Object tdlib, long accId, long chatId, long messageId,
                                               Object msg, Object chat, BtnHit hit) {
        final String groupName = chatDisplayName(chat, chatId);
        Object[] sender = senderOf(msg);
        if (sender != null && ((Number) sender[0]).intValue() == 1) {
            final long senderId = ((Number) sender[1]).longValue();
            try {
                Object getUser = loader.loadClass("org.drinkless.tdlib.TdApi$GetUser")
                        .getConstructor(long.class).newInstance(senderId);
                sendFn(tdlib, getUser, userRes -> {
                    String name = groupName;
                    try {
                        Object ut = Reflect.getField(userRes, "type");
                        String un = unameOf(userRes);
                        if (ut != null && Reflect.ctor(ut) == CTOR_USER_TYPE_BOT && !un.isEmpty()) {
                            name = "@" + un;
                        }
                    } catch (Throwable ignored) {
                    }
                    final String finalName = name;
                    handler.post(() -> registerButtonTarget(
                            tdlib, accId, chatId, messageId, finalName, hit));
                });
                return;
            } catch (Throwable t) {
                logErr("按钮学习：群发送者 GetUser 失败（回退群名）", t);
            }
        }
        handler.post(() -> registerButtonTarget(tdlib, accId, chatId, messageId, groupName, hit));
    }

    // ==================== 命令式签到学习（群内 /命令@bot） ====================

    /** 群命令学习黑名单：这些是通用功能命令，出现在群里通常与签到无关。 */
    static final String[] NON_SIGN_COMMANDS = {
            "start", "help", "settings", "setting", "about", "rules", "menu", "info",
            "stats", "report", "privacy", "terms", "language", "lang", "id", "cancel",
            "stop", "reset", "version", "support", "feedback"
    };

    /** 用户在群里发 /命令@bot → 学成该群该 bot 的命令签到目标。
     *  条件：零点击学习开着、消息是刚发的（防历史回放）、@bot 格式合法、
     *  该 (chatId, bot) 没有目标。已有目标但没命令时补命令（按钮学习的兜底路径）。 */
    static void maybeLearnGroupCommand(Object tdlib, long accId, long chatId, String cmdText, Object msg) {
        try {
            if (accId <= 0 || chatId >= 0) return;
            if (!ConfigStore.autoLearn(appCtx)) return;
            long date = Reflect.getLong(msg, "date") * 1000L;
            if (date <= 0L || System.currentTimeMillis() - date > 20 * 60_000L) return;
            int at = cmdText.indexOf('@');
            if (!cmdText.startsWith("/") || at < 2) {
                // 回复键盘按下 / 无 @ 的纯文本：群内 bot 多、无法当场确定发给谁，
                // 先记下这条文本，等该群有 bot 回复后再学（回复关联学习）
                recordGroupTextIfSignLike(accId, chatId, cmdText, msg);
                return;
            }
            String bot = "@" + cmdText.substring(at + 1).trim();
            if (!bot.matches("@[A-Za-z0-9_]{4,}")) return;
            // 通用功能命令不算签到方式：避免在群里用一次 /help@bot 就被当成每日签到命令
            String cmdWord = cmdText.substring(1, at).trim().toLowerCase(java.util.Locale.ROOT);
            for (String w : NON_SIGN_COMMANDS) {
                if (cmdWord.equals(w)) {
                    log("命令学习：/" + cmdWord + "@… 是通用功能命令，不学习");
                    return;
                }
            }
            if (ConfigStore.isBlocked(appCtx, bot)) {
                log("命令学习：" + bot + " 在排除名单里，跳过");
                return;
            }
            String key = "u" + accId;
            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
            int idx = indexOfTarget(targets, chatId, bot);
            if (idx >= 0) {
                ConfigStore.Target t = targets.get(idx);
                if (t.command.isEmpty()) {
                    t.command = cmdText;   // 按钮学来的群目标没有命令：补上作为票据失效时的兜底
                    ConfigStore.save(appCtx, key, targets);
                    log("命令学习：账号" + accId + " 已为 " + bot + " 补上命令「" + cmdText + "」");
                } else {
                    log("命令学习：账号" + accId + " 的 " + bot + " 已有目标，跳过");
                }
                return;
            }
            // 取群标题给面板/Toast 显示（bot 本身存 @username，签到时直接把完整命令发到群）
            Object getChat = loader.loadClass("org.drinkless.tdlib.TdApi$GetChat")
                    .getConstructor(long.class).newInstance(chatId);
            sendFn(tdlib, getChat, chatRes -> handler.post(() -> {
                try {
                    String title = chatDisplayName(chatRes != null && Reflect.ctor(chatRes) != CTOR_ERROR
                            ? chatRes : null, chatId);
                    registerCommandTarget(accId, chatId, bot, cmdText, title);
                } catch (Throwable t) {
                    logErr("命令学习 GetChat 回调失败", t);
                }
            }));
        } catch (Throwable t) {
            logErr("maybeLearnGroupCommand failed", t);
        }
    }

    /** 登记命令式群签到目标（与按钮学习同一套 Toast/排程语义）。 */
    static void registerCommandTarget(long accId, long chatId, String bot, String command, String groupTitle) {
        try {
            String key = "u" + accId;
            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
            if (indexOfTarget(targets, chatId, bot) >= 0) return;   // 并发兜底
            ConfigStore.Target t = new ConfigStore.Target();
            t.bot = bot;
            t.chatId = chatId;
            t.command = command;
            t.enabled = true;
            t.nextAt = computeNext(System.currentTimeMillis());
            targets.add(t);
            ConfigStore.save(appCtx, key, targets);
            log("命令学习：账号" + accId + " 已登记 " + bot + " 命令签到「" + command
                    + "」" + (groupTitle.isEmpty() ? "" : " @" + groupTitle) + "（chatId=" + chatId + "）");
            String accName = accountName(accId);
            long hours = Math.max(1L, Math.round((t.nextAt - System.currentTimeMillis()) / 3_600_000.0));
            showInjectToast("TGX自动签到"
                    + (accName.isEmpty() ? "" : "\n账号 " + accName)
                    + "\n" + (groupTitle.isEmpty() ? bot : groupTitle + " · " + bot)
                    + "\n加入自动签到成功！\n约 " + hours + " 小时后再次签到");
            ConfigStore.addNote(appCtx, accId, "已学习命令签到 " + bot + "：" + command);
        } catch (Throwable t) {
            logErr("registerCommandTarget failed", t);
        }
    }

    // ==================== 群回复键盘/纯文本学习（bot 回复关联，v1.0.7） ====================

    /** 群内待确认的签到文本：key = "accId:chatId" → {text, ts, msgId}。
     *  群里 bot 多，词一发出无法确定谁处理；只有 bot 实际回复了才学，避免挂错 bot。 */
    static final Map<String, Object[]> PENDING_GROUP_TEXT = new java.util.HashMap<>();

    /** 记录群内发出的签到类文本（普通文本或回复键盘按下产生的文本，≤32 字、单行）。 */
    static void recordGroupTextIfSignLike(long accId, long chatId, String cmdText, Object msg) {
        try {
            String text = cmdText == null ? "" : cmdText.trim();
            if (text.isEmpty() || text.length() > 32 || text.indexOf('\n') >= 0) return;
            if (!Text.isSignButtonText(text)) return;   // 只跟踪像签到指令的文本，闲聊不记
            long now = System.currentTimeMillis();
            final String key = accId + ":" + chatId;
            synchronized (PENDING_GROUP_TEXT) {
                PENDING_GROUP_TEXT.values().removeIf(v -> now - ((Number) v[1]).longValue() > 5 * 60_000L);
                PENDING_GROUP_TEXT.put(key, new Object[]{text, now, Reflect.getLong(msg, "id")});
            }
            log("命令学习：账号" + accId + " 在群 " + chatId + " 发出「" + text + "」，等 bot 回复后学习");
        } catch (Throwable t) {
            logErr("recordGroupTextIfSignLike failed", t);
        }
    }

    /** 群内收到新消息时调用：若 90 秒内本账号在该群发过签到文本，且这条消息来自 bot
     *  （回复指向那条文本，或带内联键盘/含签到词），则把「群 + 该 bot + 该文本」学成命令签到目标。
     *  已有的该群该 bot 目标只补命令（按钮目标票失效时的兜底）。 */
    static void maybeLearnGroupTextReply(Object tdlib, long accId, Object msg, long chatId) {
        try {
            if (accId <= 0 || chatId >= 0) return;
            if (!ConfigStore.autoLearn(appCtx)) return;
            final String key = accId + ":" + chatId;
            final Object[] rec;
            synchronized (PENDING_GROUP_TEXT) {
                rec = PENDING_GROUP_TEXT.get(key);
            }
            if (rec == null) return;
            long now = System.currentTimeMillis();
            if (now - ((Number) rec[1]).longValue() > 90_000L) {
                synchronized (PENDING_GROUP_TEXT) {
                    PENDING_GROUP_TEXT.remove(key);
                }
                return;
            }
            long date = Reflect.getLong(msg, "date") * 1000L;
            if (date <= 0L || now - date > 2 * 60_000L) return;   // 只认刚到的消息（防历史回放）
            long sentMsgId = ((Number) rec[2]).longValue();
            long replyTo = replyToMessageId(msg);
            boolean strong = sentMsgId > 0 && replyTo == sentMsgId;
            String text = messageText(msg);
            Object kb = inlineKeyboard(msg);
            boolean plausible = strong || kb != null
                    || (text != null && Text.isSignButtonText(text));
            if (!plausible) return;
            Object[] sender = senderOf(msg);
            if (sender == null || ((Number) sender[0]).intValue() != 1) return;
            final long senderId = ((Number) sender[1]).longValue();
            final String sentText = (String) rec[0];
            Object getUser = loader.loadClass("org.drinkless.tdlib.TdApi$GetUser")
                    .getConstructor(long.class).newInstance(senderId);
            sendFn(tdlib, getUser, userRes -> handler.post(() -> {
                try {
                    if (userRes == null || Reflect.ctor(userRes) == CTOR_ERROR) return;
                    Object ut = Reflect.getField(userRes, "type");
                    if (ut == null || Reflect.ctor(ut) != CTOR_USER_TYPE_BOT) return;
                    String un = unameOf(userRes);
                    if (un.isEmpty()) return;
                    String bot = "@" + un;
                    if (ConfigStore.isBlocked(appCtx, bot)) return;
                    synchronized (PENDING_GROUP_TEXT) {
                        PENDING_GROUP_TEXT.remove(key);
                    }
                    String k2 = "u" + accId;
                    List<ConfigStore.Target> targets = ConfigStore.load(appCtx, k2);
                    int idx = indexOfTarget(targets, chatId, bot);
                    if (idx >= 0) {
                        ConfigStore.Target t = targets.get(idx);
                        if (t.command.isEmpty()) {
                            t.command = sentText;
                            ConfigStore.save(appCtx, k2, targets);
                            log("命令学习：账号" + accId + " 群 " + chatId + " 的 " + bot
                                    + " 补上命令「" + sentText + "」（bot 已回复确认）");
                            showInjectToast("TGX自动签到\n" + bot + "\n已记住群签到指令：「" + sentText + "」");
                        }
                        return;
                    }
                    Object getChat = loader.loadClass("org.drinkless.tdlib.TdApi$GetChat")
                            .getConstructor(long.class).newInstance(chatId);
                    sendFn(tdlib, getChat, chatRes -> {
                        String title = "";
                        try {
                            title = chatDisplayName(chatRes != null && Reflect.ctor(chatRes) != CTOR_ERROR
                                    ? chatRes : null, chatId);
                        } catch (Throwable ignored) {
                        }
                        final String ft = title;
                        handler.post(() -> registerCommandTarget(accId, chatId, bot, sentText, ft));
                    });
                } catch (Throwable t) {
                    logErr("群文本回复学习失败", t);
                }
            }));
        } catch (Throwable t) {
            logErr("maybeLearnGroupTextReply failed", t);
        }
    }

    // ==================== 多步确认按钮（v1.0.7） ====================

    /** 确认类按钮文案（bot 要求确认签到时的按钮，如「确认签到」「点击确认」「✅」）。 */
    static final String[] CONFIRM_WORDS = {
            "确认", "確認", "确定", "確定", "继续", "繼續",
            "confirm", "verify", "yes", "ok", "✅", "✔️", "☑️"
    };

    static boolean isConfirmButtonText(String text) {
        if (text == null) return false;
        String low = text.trim().toLowerCase(java.util.Locale.ROOT);
        if (low.isEmpty() || low.length() > 10) return false;
        for (String ex : Text.SIGN_BTN_EXCLUDE) {
            if (Text.containsWord(low, ex)) return false;
        }
        for (String w : CONFIRM_WORDS) {
            if (Text.containsWord(low, w)) return true;
        }
        return false;
    }

    /** 在键盘里找确认按钮（只认确认词，不碰普通「签到」按钮——后者走既有自动绑定）。 */
    static BtnHit confirmLikeButton(Object keyboard) {
        try {
            Object rowsObj = Reflect.getField(keyboard, "rows");
            int rows = Array.getLength(rowsObj);
            for (int r = 0; r < rows; r++) {
                Object row = Array.get(rowsObj, r);
                int cols = Array.getLength(row);
                for (int c = 0; c < cols; c++) {
                    Object btn = Array.get(row, c);
                    byte[] d = callbackDataOf(btn);
                    if (d == null) continue;
                    String txt = String.valueOf(Reflect.getField(btn, "text"));
                    if (isConfirmButtonText(txt)) return new BtnHit(d, txt, r, c);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 消息正文是否在「要求确认」（如「请确认签到」「请回复确认」）。
     *  带成功字样的回复（「签到成功，已确认」）不算——否则会把真正的成功回复当成中间步扣住不判定。 */
    static boolean isConfirmRequestText(String text) {
        if (text == null || text.isEmpty() || text.length() > 200) return false;
        String low = text.toLowerCase(java.util.Locale.ROOT);
        for (String w : new String[]{"成功", "已签", "签过", "already", "success"}) {
            if (low.contains(w)) return false;
        }
        for (String w : new String[]{"确认", "確認", "确定", "確定", "verify", "confirm"}) {
            if (low.contains(w)) return true;
        }
        return false;
    }

    // ==================== 命令式签到学习（私聊纯文本指令，如「签到」） ====================

    /** 用户在私聊里给 bot 手动发过签到类文本（「签到」「/checkin」「/start checkin」等）→ 学成该 bot 的每日命令签到。
     *  条件：零点击学习开着、消息是刚发的（防历史回放）、单行文本（普通文本 ≤12 字防整句闲聊误学；
     *  带参数的命令放宽到 32 字）、内容像签到指令（复用按钮文案的签到词表，闲聊与 /start 这类启动命令不学）；
     *  GetChat 确认是私聊、GetUser 确认对方是 bot 且有公开用户名。
     *  该私聊已有目标但没命令时只补命令（按钮目标票失效时的兜底），不重复登记。 */
    static void maybeLearnPrivateCommand(Object tdlib, long accId, long chatId, String cmdText, Object msg) {
        try {
            if (accId <= 0 || chatId <= 0) return;
            if (!ConfigStore.autoLearn(appCtx)) return;
            long date = Reflect.getLong(msg, "date") * 1000L;
            if (date <= 0L || System.currentTimeMillis() - date > 20 * 60_000L) return;
            String text = cmdText == null ? "" : cmdText.trim();
            int maxLen = text.startsWith("/") ? 32 : 12;
            if (text.isEmpty() || text.length() > maxLen || text.indexOf('\n') >= 0) return;
            if (!Text.isSignButtonText(text)) return;   // 普通闲聊/无关命令不学
            String key = "u" + accId;
            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
            int idx = ConfigStore.indexOfChat(targets, chatId);
            if (idx >= 0) {
                ConfigStore.Target t = targets.get(idx);
                if (t.command.isEmpty()) {
                    t.command = text;   // 已学按钮但没命令：补命令作为票据失效时的兜底
                    ConfigStore.save(appCtx, key, targets);
                    log("命令学习：账号" + accId + " 已为 " + t.bot + " 补上命令「" + text + "」");
                }
                return;
            }
            Object getChat = loader.loadClass("org.drinkless.tdlib.TdApi$GetChat")
                    .getConstructor(long.class).newInstance(chatId);
            sendFn(tdlib, getChat, chatRes -> {
                try {
                    if (chatRes == null || Reflect.ctor(chatRes) == CTOR_ERROR) {
                        log("命令学习：GetChat 失败，忽略");
                        return;
                    }
                    Object type = Reflect.getField(chatRes, "type");
                    if (type == null || Reflect.ctor(type) != CTOR_CHAT_TYPE_PRIVATE) return;  // 群/频道走群命令学习
                    long botUserId = Reflect.getLong(type, "userId");
                    if (botUserId == 0L || botUserId == accId) return;   // 自己的收藏夹
                    Object getUser = loader.loadClass("org.drinkless.tdlib.TdApi$GetUser")
                            .getConstructor(long.class).newInstance(botUserId);
                    sendFn(tdlib, getUser, userRes -> handler.post(() -> {
                        try {
                            if (userRes == null || Reflect.ctor(userRes) == CTOR_ERROR) return;
                            Object ut = Reflect.getField(userRes, "type");
                            if (ut == null || Reflect.ctor(ut) != CTOR_USER_TYPE_BOT) {
                                log("命令学习：私聊对象不是 bot，跳过（chatId=" + chatId + "）");
                                return;
                            }
                            String un = unameOf(userRes);
                            if (un.isEmpty()) {
                                log("命令学习：bot 没有公开用户名，无法登记目标");
                                return;
                            }
                            String bot = "@" + un;
                            if (ConfigStore.isBlocked(appCtx, bot)) {
                                log("命令学习：" + bot + " 在排除名单里，跳过");
                                return;
                            }
                            registerCommandTarget(accId, chatId, bot, text, botDisplayName(userRes));
                            if (ConfigStore.learnAll(appCtx)) {
                                int synced = syncPrivateCommandTargetToOtherAccounts(accId, bot, text);
                                if (synced > 0) {
                                    log("命令学习：已同步 " + bot + " 命令「" + text + "」到 " + synced + " 个账号");
                                }
                            }
                        } catch (Throwable t) {
                            logErr("命令学习 GetUser 回调失败", t);
                        }
                    }));
                } catch (Throwable t) {
                    logErr("命令学习 GetChat 回调失败", t);
                }
            });
        } catch (Throwable t) {
            logErr("maybeLearnPrivateCommand failed", t);
        }
    }

    /** bot 显示名（firstName + lastName），空则返回空串。 */
    static String botDisplayName(Object user) {
        try {
            Object fn = Reflect.getField(user, "firstName");
            Object ln = Reflect.getField(user, "lastName");
            String a = fn instanceof String ? (String) fn : "";
            String b = ln instanceof String ? (String) ln : "";
            return (a + " " + b).trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 私聊命令目标同步到其他账号（learnAll 开着时）：登记为未解析目标（chatId=0），
     *  各账号执行时自行 SearchPublicChat 解析后发同一命令；已有同名 bot 目标的账号不覆盖。
     *  v1.0.10 起只同步到勾选了「接收同步」的账号（面板·账号一览里逐个设置）。 */
    static int syncPrivateCommandTargetToOtherAccounts(long srcAcc, String bot, String command) {
        int synced = 0;
        for (long uid : snapshotAccounts()) {
            if (uid == srcAcc) continue;
            if (!ConfigStore.accSyncEnabled(appCtx, uid)) continue;   // 只同步到勾选「接收同步」的账号
            try {
                String key = "u" + uid;
                List<ConfigStore.Target> ts = ConfigStore.load(appCtx, key);
                boolean exists = false;
                for (ConfigStore.Target x : ts) {
                    if (x.bot.equalsIgnoreCase(bot)) { exists = true; break; }
                }
                if (exists) continue;   // 该账号已有同名 bot 目标（无论解析与否），不动
                ConfigStore.Target c = new ConfigStore.Target();
                c.bot = bot;
                c.chatId = 0L;
                c.command = command;
                c.enabled = true;
                c.nextAt = computeNext(System.currentTimeMillis());
                ts.add(c);
                ConfigStore.save(appCtx, key, ts);
                synced++;
            } catch (Throwable t) {
                logErr("同步命令目标到账号" + uid + "失败", t);
            }
        }
        return synced;
    }

    static void registerButtonTarget(Object tdlib, long accId, long chatId, long messageId,
                                             String bot, BtnHit hit) {
        try {
            String key = "u" + accId;
            List<ConfigStore.Target> targets = ConfigStore.load(appCtx, key);
            // 同名 bot 已有「尚未解析」的目标（chatId=0）时才合并；
            // 不能合并到不同聊天（如同名 bot 的群目标），否则会把它的 chatId 改成别的会话
            int idx = ConfigStore.mergeSlotOf(targets, chatId, bot);
            if (idx < 0 && ConfigStore.isBlocked(appCtx, bot)) {
                log("按钮学习：" + bot + " 在排除名单里，跳过登记");
                return;
            }
            boolean isNew = idx < 0;
            ConfigStore.Target t;
            if (isNew) {
                t = new ConfigStore.Target();
                targets.add(t);
            } else {
                t = targets.get(idx);
            }
            t.bot = bot;
            t.chatId = chatId;
            t.btnData = hit.data != null
                    ? android.util.Base64.encodeToString(hit.data, android.util.Base64.NO_WRAP) : "";
            t.lastMsgId = messageId;
            t.btnRow = hit.row;
            t.btnCol = hit.col;
            t.btnText = hit.text;
            t.enabled = true;
            t.pendingSince = 0L;
            t.pendingMsgId = 0L;
            t.failCount = 0;
            if (isNew) {
                if (t.command == null) t.command = "";
                t.nextAt = computeNext(System.currentTimeMillis());
            }
            ConfigStore.save(appCtx, key, targets);
            int synced = 0;
            // 私聊目标学一次即可全账号生效；群目标不自动克隆（避免每个号往群里发消息）
            if (chatId > 0 && ConfigStore.learnAll(appCtx)) synced = syncTargetToOtherAccounts(accId, t);
            log("按钮学习：账号" + accId + " 已登记 " + bot + " 按钮[" + t.btnText + "] "
                    + t.btnRow + ":" + t.btnCol + "，票据消息 id=" + messageId
                    + (synced > 0 ? "，同步 " + synced + " 个账号" : ""));
            if (isNew) {
                // 首次学习成功：弹 Toast 告知账号、目标与下次执行时间
                String accName = accountName(accId);
                long hours = Math.max(1L, Math.round((t.nextAt - System.currentTimeMillis()) / 3_600_000.0));
                showInjectToast("TGX自动签到"
                        + (accName.isEmpty() ? "" : "\n账号 " + accName)
                        + "\n" + bot + "\n加入自动签到成功！\n约 " + hours + " 小时后再次签到"
                        + (synced > 0 ? "（已同步到 " + synced + " 个账号）" : ""));
            } else {
                // 已学习过的目标再次点击/识别：也弹 Toast 确认，让用户放心
                showInjectToast("TGX自动签到\n" + bot + "\n你已经添加过这个群聊/bot自动签到了！");
            }
            notifyEvent(tdlib, accId, "[TGX自动签到] 已学习目标 " + bot + "（按钮「" + t.btnText + "」）。"
                    + (isNew ? "已加入签到目标，首次自动执行：" + Text.formatTime(t.nextAt)
                             : "按钮信息已更新")
                    + (chatId < 0 ? "\n群签到：不会往群里发言，只在按钮消息上按压" : "")
                    + (synced > 0 ? "\n已同步到另外 " + synced
                            + " 个账号（各自首次自动发命令 /start 取键盘后按压，无需逐个手点）" : "")
                    + "\n用 " + CMD_PREFIX + " test " + bot + " 可立即验证");
        } catch (Throwable t) {
            logErr("registerButtonTarget failed", t);
        }
    }

    static String unameOf(Object user) {
        try {
            Object u = Reflect.getField(user, "username");
            return u instanceof String ? (String) u : "";
        } catch (Throwable t) {
            return "";
        }
    }

    static String chatDisplayName(Object chat, long chatId) {
        try {
            Object u = Reflect.getField(chat, "username");
            if (u instanceof String && !((String) u).isEmpty()) return "@" + u;
            Object title = Reflect.getField(chat, "title");
            String t = title instanceof String ? (String) title : "";
            boolean channel = false;
            try {
                Object type = Reflect.getField(chat, "type");
                channel = type != null && Reflect.getBool(type, "isChannel");
            } catch (Throwable ignored) {
            }
            return (channel ? "频道:" : "群:") + (t.isEmpty() ? String.valueOf(chatId) : t);
        } catch (Throwable t2) {
            return "群:" + chatId;
        }
    }

    static Object[] senderOf(Object msg) {
        try {
            Object s = Reflect.getField(msg, "senderId");
            if (s == null) return null;
            String n = s.getClass().getSimpleName();
            if ("MessageSenderUser".equals(n)) return new Object[]{1, Reflect.getLong(s, "userId")};
            if ("MessageSenderChat".equals(n)) return new Object[]{2, Reflect.getLong(s, "chatId")};
        } catch (Throwable ignored) {
        }
        return null;
    }

    static int syncTargetToOtherAccounts(long srcAcc, ConfigStore.Target src) {
        int synced = 0;
        for (long uid : snapshotAccounts()) {
            if (uid == srcAcc) continue;
            if (!ConfigStore.accSyncEnabled(appCtx, uid)) continue;   // 只同步到勾选「接收同步」的账号
            try {
                String key = "u" + uid;
                List<ConfigStore.Target> ts = ConfigStore.load(appCtx, key);
                int idx = ConfigStore.mergeSlotOf(ts, src.chatId, src.bot);
                ConfigStore.Target c = idx >= 0 ? ts.get(idx) : null;
                if (c != null && c.chatId != 0L) continue;
                if (c == null) {
                    c = new ConfigStore.Target();
                    ts.add(c);
                }
                c.bot = src.bot;
                c.btnText = src.btnText;
                c.btnRow = -1;
                c.btnCol = -1;
                c.btnData = "";
                c.lastMsgId = 0L;
                if (c.command == null) c.command = "";
                c.keywords = new ArrayList<>(src.keywords);
                c.enabled = true;
                c.pendingSince = 0L;
                c.pendingMsgId = 0L;
                c.nextAt = computeNext(System.currentTimeMillis());
                ConfigStore.save(appCtx, key, ts);
                synced++;
            } catch (Throwable t) {
                logErr("同步目标到账号" + uid + "失败", t);
            }
        }
        return synced;
    }
}
