package yc999g.tgxcheck;

import static yc999g.tgxcheck.SignEngine.appCtx;
import static yc999g.tgxcheck.SignEngine.handler;
import static yc999g.tgxcheck.SignEngine.log;
import static yc999g.tgxcheck.SignEngine.logErr;
import static yc999g.tgxcheck.SignEngine.uiHandler;

/**
 * Backup —— 配置导出 / 导入 / 剪贴板搬运（v1.1.0 从 SignEngine 拆出）。
 * 导入只合并不清空；全部文件 IO 走引擎线程（xxxAsync 系列），面板回调在 UI 线程。
 * 与原引擎同包，直接使用包内静态状态（appCtx / handler / uiHandler）。
 */
final class Backup {

    private Backup() {
    }

    // ---- 配置导入导出 ----
    static java.io.File backupDir() throws Exception {
        java.io.File d = appCtx.getExternalFilesDir("tgxautosign");
        if (d == null) d = new java.io.File(appCtx.getFilesDir(), "tgxautosign");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static String backupDirPath() {
        try {
            return backupDir().getAbsolutePath();
        } catch (Throwable t) {
            return "不可用";
        }
    }

    /** 组装导出 JSON（文件导出与剪贴板导出共用）。失败返回 null。 */
    static String buildExportJson() {
        try {
            org.json.JSONObject root = new org.json.JSONObject();
            org.json.JSONObject accounts = new org.json.JSONObject();
            for (String k : ConfigStore.knownAccountKeys(appCtx)) {
                org.json.JSONArray arr = new org.json.JSONArray();
                for (ConfigStore.Target t : ConfigStore.load(appCtx, k)) arr.put(t.toJson());
                accounts.put(k, arr);
            }
            root.put("accounts", accounts);
            org.json.JSONObject st = new org.json.JSONObject();
            st.put("enabled", ConfigStore.enabled(appCtx));
            st.put("interval_hours", ConfigStore.intervalHours(appCtx));
            st.put("window_minutes", ConfigStore.windowMinutes(appCtx));
            st.put("time_anchor", ConfigStore.timeAnchorMinutes(appCtx));
            st.put("log_saved", ConfigStore.logSaved(appCtx));
            st.put("lenient", ConfigStore.lenient(appCtx));
            st.put("makeup_hours", ConfigStore.makeupHours(appCtx));
            st.put("summary", ConfigStore.summaryEnabled(appCtx));
            st.put("auto_learn", ConfigStore.autoLearn(appCtx));
            st.put("learn_all", ConfigStore.learnAll(appCtx));
            st.put("open_run", ConfigStore.openRun(appCtx));
            st.put("notify_target", ConfigStore.notifyTarget(appCtx));
            st.put("notify_push", ConfigStore.notifyPush(appCtx));
            st.put("entry_notification", ConfigStore.entryNotification(appCtx));
            st.put("auto_delete_minutes", ConfigStore.autoDeleteMinutes(appCtx));
            org.json.JSONArray blk = new org.json.JSONArray();
            for (String b : ConfigStore.blockedBots(appCtx)) blk.put(b);
            st.put("blocked_bots", blk);
            // 各账号「接收自动同步」选择（换机/重装后保留勾选）
            org.json.JSONObject accSync = new org.json.JSONObject();
            for (String k : ConfigStore.knownAccountKeys(appCtx)) {
                try {
                    accSync.put(k, ConfigStore.accSyncEnabled(appCtx,
                            Long.parseLong(k.startsWith("u") ? k.substring(1) : k)));
                } catch (Throwable ignored) {
                }
            }
            st.put("acc_sync", accSync);
            root.put("settings", st);
            return root.toString();
        } catch (Throwable t) {
            logErr("buildExportJson failed", t);
            return null;
        }
    }

    static String exportConfig() {
        try {
            String json = buildExportJson();
            if (json == null) return null;
            java.io.File f = new java.io.File(backupDir(), "tgxautosign-export-"
                    + System.currentTimeMillis() + ".json");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            fos.write(json.getBytes("UTF-8"));
            fos.close();
            log("配置已导出：" + f.getAbsolutePath());
            return f.getAbsolutePath();
        } catch (Throwable t) {
            logErr("exportConfig failed", t);
            return null;
        }
    }

    /** 把一份导出 JSON 合并进当前配置（不清空）：accounts 逐条并槽，settings 字段存在才应用。
     *  st = {文件数(调用方计数), 目标数, 设置份数}。 */
    static void mergeImportRoot(org.json.JSONObject root, int[] st) throws org.json.JSONException {
        org.json.JSONObject accounts = root.optJSONObject("accounts");
        if (accounts != null) {
            java.util.Iterator<String> it = accounts.keys();
            while (it.hasNext()) {
                String k = it.next();
                org.json.JSONArray arr = accounts.optJSONArray(k);
                if (arr == null) continue;
                java.util.List<ConfigStore.Target> cur = ConfigStore.load(appCtx, k);
                for (int i = 0; i < arr.length(); i++) {
                    ConfigStore.Target t = ConfigStore.Target.fromJson(arr.getJSONObject(i));
                    t.pendingSince = 0L;
                    t.pendingMsgId = 0L;
                    int idx = ConfigStore.mergeSlotOf(cur, t.chatId, t.bot);
                    if (idx >= 0) cur.set(idx, t);
                    else cur.add(t);
                    st[1]++;
                }
                ConfigStore.save(appCtx, k, cur);
            }
        }
        // 设置段：字段存在才应用（兼容旧版无 settings / 缺字段的备份）
        if (applyImportedSettings(root.optJSONObject("settings"))) st[2]++;
    }

    static String importSummary(int[] st) {
        return st[0] + " 个文件 / " + st[1] + " 个目标 / 设置已同步";
    }

    /** 导入目录下全部 *.json（只合并不清空），返回 "文件数/目标数"；settings 段同步应用（字段缺失则跳过）。 */
    static String importConfig() {
        try {
            java.io.File[] files = backupDir().listFiles();
            int[] st = new int[3];   // [文件数, 目标数, 设置份数]
            if (files != null) {
                for (java.io.File f : files) {
                    if (!f.getName().endsWith(".json")) continue;
                    try {
                        // 一次 read 可能读不全大文件（尤其外部存储），循环读满
                        java.io.FileInputStream fis = new java.io.FileInputStream(f);
                        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int r;
                        while ((r = fis.read(buf)) > 0) bos.write(buf, 0, r);
                        fis.close();
                        mergeImportRoot(new org.json.JSONObject(
                                new String(bos.toByteArray(), "UTF-8")), st);
                        st[0]++;
                    } catch (Throwable per) {
                        logErr("import file failed: " + f.getName(), per);
                    }
                }
            }
            log("配置导入完成：合并 " + st[0] + " 个文件，" + st[1] + " 个目标，"
                    + st[2] + " 份设置已应用");
            return importSummary(st);
        } catch (Throwable t) {
            logErr("importConfig failed", t);
            return null;
        }
    }

    /** 剪贴板导入（免 root 换机搬运）：解析 JSON 文本并合并；配置写在引擎线程，UI 线程回调结果。 */
    static void importFromJsonAsync(final String json, final java.util.function.Consumer<String> onResult) {
        handler.post(() -> {
            String r;
            try {
                int[] st = new int[3];
                mergeImportRoot(new org.json.JSONObject(json), st);
                st[0] = 1;
                log("剪贴板导入完成：目标 " + st[1] + " 个，设置 " + st[2] + " 份");
                r = importSummary(st);
            } catch (Throwable t) {
                logErr("importFromJson failed", t);
                r = null;
            }
            final String res = r;
            uiHandler.post(() -> {
                try {
                    onResult.accept(res);
                } catch (Throwable ignored) {
                }
            });
        });
    }

    /** 导出文件（引擎线程执行，结果回 UI 线程）：避免面板在主线程做文件 IO。 */
    static void exportConfigAsync(final java.util.function.Consumer<String> onResult) {
        handler.post(() -> {
            String p;
            try {
                p = exportConfig();
            } catch (Throwable t) {
                logErr("exportConfigAsync failed", t);
                p = null;
            }
            final String res = p;
            uiHandler.post(() -> {
                try {
                    onResult.accept(res);
                } catch (Throwable ignored) {
                }
            });
        });
    }

    /** 导入目录下全部 JSON（引擎线程执行，结果回 UI 线程）。 */
    static void importConfigAsync(final java.util.function.Consumer<String> onResult) {
        handler.post(() -> {
            String r;
            try {
                r = importConfig();
            } catch (Throwable t) {
                logErr("importConfigAsync failed", t);
                r = null;
            }
            final String res = r;
            uiHandler.post(() -> {
                try {
                    onResult.accept(res);
                } catch (Throwable ignored) {
                }
            });
        });
    }

    /** 组装导出 JSON（引擎线程执行，结果回 UI 线程）：剪贴板搬运用，避免主线程遍历配置。 */
    static void buildExportJsonAsync(final java.util.function.Consumer<String> onResult) {
        handler.post(() -> {
            String json;
            try {
                json = buildExportJson();
            } catch (Throwable t) {
                logErr("buildExportJsonAsync failed", t);
                json = null;
            }
            final String res = json;
            uiHandler.post(() -> {
                try {
                    onResult.accept(res);
                } catch (Throwable ignored) {
                }
            });
        });
    }

    /** 应用导入的 settings 段（逐字段判断存在性，缺省不覆盖当前值）；返回是否有设置段。 */
    static boolean applyImportedSettings(org.json.JSONObject st) {
        if (st == null || st.length() == 0) return false;
        try {
            if (st.has("enabled")) ConfigStore.setEnabled(appCtx, st.optBoolean("enabled", true));
            if (st.has("interval_hours")) ConfigStore.setIntervalHours(appCtx, st.optInt("interval_hours", 24));
            if (st.has("window_minutes")) ConfigStore.setWindowMinutes(appCtx, st.optInt("window_minutes", 60));
            if (st.has("time_anchor")) ConfigStore.setTimeAnchorMinutes(appCtx, st.optInt("time_anchor", -1));
            if (st.has("log_saved")) ConfigStore.setLogSaved(appCtx, st.optBoolean("log_saved", true));
            if (st.has("lenient")) ConfigStore.setLenient(appCtx, st.optBoolean("lenient", false));
            if (st.has("makeup_hours")) ConfigStore.setMakeupHours(appCtx, st.optInt("makeup_hours", 24));
            if (st.has("summary")) ConfigStore.setSummaryEnabled(appCtx, st.optBoolean("summary", true));
            if (st.has("auto_learn")) ConfigStore.setAutoLearn(appCtx, st.optBoolean("auto_learn", true));
            if (st.has("learn_all")) ConfigStore.setLearnAll(appCtx, st.optBoolean("learn_all", true));
            if (st.has("open_run")) ConfigStore.setOpenRun(appCtx, st.optBoolean("open_run", true));
            if (st.has("notify_target")) ConfigStore.setNotifyTarget(appCtx, st.optString("notify_target", ""));
            if (st.has("notify_push")) ConfigStore.setNotifyPush(appCtx, st.optBoolean("notify_push", true));
            if (st.has("entry_notification")) ConfigStore.setEntryNotification(appCtx, st.optBoolean("entry_notification", true));
            if (st.has("auto_delete_minutes")) ConfigStore.setAutoDeleteMinutes(appCtx, st.optInt("auto_delete_minutes", 0));
            // 排除名单：合并去重，不清空已有
            org.json.JSONArray blk = st.optJSONArray("blocked_bots");
            if (blk != null) {
                for (int i = 0; i < blk.length(); i++) {
                    String b = blk.optString(i, "").trim();
                    if (!b.isEmpty()) ConfigStore.blockBot(appCtx, b);
                }
            }
            // 各账号「接收自动同步」选择（旧备份没有该字段则保持现状）
            org.json.JSONObject accSync = st.optJSONObject("acc_sync");
            if (accSync != null) {
                java.util.Iterator<String> sk = accSync.keys();
                while (sk.hasNext()) {
                    String k = sk.next();
                    try {
                        ConfigStore.setAccSyncEnabled(appCtx,
                                Long.parseLong(k.startsWith("u") ? k.substring(1) : k),
                                accSync.optBoolean(k, false));
                    } catch (Throwable ignored) {
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            logErr("applyImportedSettings failed", t);
            return false;
        }
    }

}
