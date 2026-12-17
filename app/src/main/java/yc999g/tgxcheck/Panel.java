package yc999g.tgxcheck;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * /sign 操控面板：在 Telegram X 进程内用 AlertDialog 自绘页面。
 * 视觉：渐变头部 + 状态胶囊 + 细进度条 + 涟漪点击反馈，跟随系统深/浅色。
 * 信息架构：
 *   主面板（常用：目标/通知中心/统计 · 设置与数据：设置/导入导出/切换账号 · 高级：诊断与运维）
 *   ├ 目标列表（添加 · 立即 · 暂停 · ⋯更多[判定词/冻结/删除]）
 *   ├ 设置 → 调度 / 学习与判定 / 通知 / 名单与数据（点击卡片弹编辑框，无常驻输入）
 *   └ 诊断与运维（自诊断 / 未识别回复 / 运行日志 / 识别账号 / 重扫符号）
 * 打开方式：任意聊天发送 /sign（或 /sign panel）。
 */
public final class Panel {

    private static AlertDialog current;
    private static long accId = 0L;

    /** 面板上次浏览的账号（面板各入口打开时优先展示它，而不是"最后识别的账号"）。 */
    public static long currentAccount() {
        return accId;
    }

    private Panel() {
    }

    // ==================== 配色 ====================

    private static final class P {
        final int card, cardAlt, textMain, textSub, accent, accentEnd,
                ok, warn, danger, chipBg, track, headText, headSub;

        P(int card, int cardAlt, int textMain, int textSub, int accent, int accentEnd,
          int ok, int warn, int danger, int chipBg, int track, int headText, int headSub) {
            this.card = card;
            this.cardAlt = cardAlt;
            this.textMain = textMain;
            this.textSub = textSub;
            this.accent = accent;
            this.accentEnd = accentEnd;
            this.ok = ok;
            this.warn = warn;
            this.danger = danger;
            this.chipBg = chipBg;
            this.track = track;
            this.headText = headText;
            this.headSub = headSub;
        }
    }

    private static P pal(Activity act) {
        boolean dark = (act.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            return new P(0xFF1B2431, 0xFF232E40, 0xFFEAF0F8, 0xFF8E9AAF,
                    0xFF22D3EE, 0xFF3B82F6, 0xFF34D399, 0xFFFBBF24, 0xFFF87171,
                    0xFF2A3547, 0xFF232E40, 0xFFF2F8FF, 0xCCF2F8FF);
        }
        return new P(0xFFFFFFFF, 0xFFF3F6FB, 0xFF16202E, 0xFF5E6878,
                0xFF0891B2, 0xFF2563EB, 0xFF059669, 0xFFB45309, 0xFFDC2626,
                0xFFEDF1F7, 0xFFEDF1F7, 0xFFF6FBFF, 0xCCF6FBFF);
    }

    // ==================== 基础绘制 ====================

    private static GradientDrawable rounded(int color, int radiusDp, Activity act) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(act, radiusDp));
        return d;
    }

    private static GradientDrawable gradient(int start, int end, int radiusDp, Activity act) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{start, end});
        d.setCornerRadius(dp(act, radiusDp));
        return d;
    }

    /** 涟漪背景：内容 drawable + 半透明白涟漪，点击有反馈。 */
    private static void rippleBg(View v, GradientDrawable content, Activity act) {
        try {
            RippleDrawable rd = new RippleDrawable(
                    ColorStateList.valueOf(0x26FFFFFF), content, null);
            v.setBackground(rd);
        } catch (Throwable ignored) {
            v.setBackground(content);
        }
    }

    // ==================== 生命周期 ====================

    public static void open(Activity act, long account) {
        try {
            if (act == null || act.isFinishing() || act.isDestroyed()) {
                toast(act, "请先进入 Telegram X 界面再发 /sign");
                return;
            }
            accId = account;
            showMain(act);
        } catch (Throwable t) {
            toast(act, "面板打开失败：" + t);
        }
    }

    private static void show(Activity act, String title, View content) {
        try {
            close();
            ScrollView sv = new ScrollView(act);
            sv.addView(content, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            AlertDialog.Builder b = new AlertDialog.Builder(act)
                    .setTitle(title)
                    .setView(sv)
                    .setNegativeButton("关闭", (d, w) -> current = null);
            current = b.show();
            Window w = current.getWindow();
            if (w != null) {
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
            }
        } catch (Throwable t) {
            toast(act, "页面渲染失败：" + t);
        }
    }

    private static void close() {
        try {
            if (current != null) current.dismiss();
        } catch (Throwable ignored) {
        }
        current = null;
    }

    // ==================== 控件 ====================

    private static LinearLayout column(Activity act) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(act, 6);
        box.setPadding(p, p, p, dp(act, 10));
        return box;
    }

    private static TextView text(Activity act, String s, float sizeSp, boolean bold, int color) {
        TextView tv = new TextView(act);
        tv.setText(s);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        tv.getPaint().setFakeBoldText(bold);
        return tv;
    }

    private static LinearLayout card(Activity act, P c, View... children) {
        return card(act, c, c.card, children);
    }

    private static LinearLayout card(Activity act, P c, int bg, View... children) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(bg, 14, act));
        int p = dp(act, 12);
        box.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(act, 5), 0, dp(act, 5));
        box.setLayoutParams(lp);
        for (View v : children) box.addView(v);
        return box;
    }

    /** 分区标题（小号大写弱化）。 */
    private static TextView section(Activity act, P c, String s) {
        TextView tv = text(act, s.toUpperCase(Locale.getDefault()), 10.5f, true, c.textSub);
        tv.setLetterSpacing(0.14f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(act, 6), dp(act, 12), 0, dp(act, 2));
        tv.setLayoutParams(lp);
        return tv;
    }

    /** 全宽菜单项：主文字 + 说明 + 右侧 ›（badge 非空时显示胶囊），带涟漪。 */
    private static LinearLayout menuItem(Activity act, P c, String label, String sub, Runnable onClick) {
        return menuItem(act, c, label, sub, null, 0, onClick);
    }

    private static LinearLayout menuItem(Activity act, P c, String label, String sub,
                                         String badge, int badgeColor, Runnable onClick) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        rippleBg(row, rounded(c.card, 14, act), act);
        int p = dp(act, 13);
        row.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(act, 3), 0, dp(act, 3));
        row.setLayoutParams(lp);

        LinearLayout texts = new LinearLayout(act);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(act, label, 15f, true, c.textMain));
        if (sub != null && !sub.isEmpty()) {
            texts.addView(text(act, sub, 11.5f, false, c.textSub));
        }
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(texts);
        if (badge != null && !badge.isEmpty()) {
            row.addView(chip(act, badge, alphaBg(badgeColor), badgeColor));
        } else {
            row.addView(text(act, "›", 18f, true, c.textSub));
        }

        row.setOnClickListener(v -> {
            try {
                onClick.run();
            } catch (Throwable t) {
                toast(act, "操作失败：" + t);
            }
        });
        return row;
    }

    /** 胶囊标签：圆角小底色 + 前景文字。 */
    private static TextView chip(Activity act, String label, int bg, int fg) {
        TextView tv = text(act, label, 11f, true, fg);
        tv.setBackground(rounded(bg, 20, act));
        tv.setPadding(dp(act, 10), dp(act, 4), dp(act, 10), dp(act, 4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(act, 2), dp(act, 6), dp(act, 2));
        tv.setLayoutParams(lp);
        return tv;
    }

    /** 按颜色取「20% 透明度」背景。 */
    private static int alphaBg(int color) {
        return (color & 0x00FFFFFF) | 0x22000000;
    }

    /** 圆角动作按钮（半透明色底 + 同色文字）。 */
    private static Button btn(Activity act, P c, String label, int color, View.OnClickListener l) {
        Button b = new Button(act);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setTextColor(color);
        rippleBg(b, rounded(alphaBg(color), 26, act), act);
        b.setPadding(dp(act, 12), dp(act, 7), dp(act, 12), dp(act, 7));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(v -> {
            try {
                l.onClick(v);
            } catch (Throwable t) {
                toast(act, "操作失败：" + t);
            }
        });
        return b;
    }

    private static LinearLayout row(Activity act, Button... buttons) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (Button b : buttons) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(act, 2), dp(act, 2), dp(act, 2), dp(act, 2));
            r.addView(b, lp);
        }
        return r;
    }

    /** 细进度条（轨道 + 按比例填充）。 */
    private static View progressBar(Activity act, int done, int total, int fillColor, int trackColor) {
        int h = dp(act, 7);
        LinearLayout track = new LinearLayout(act);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(rounded(trackColor, 4, act));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h);
        track.setLayoutParams(tp);
        float frac = total > 0 ? Math.min(1f, done * 1f / total) : 0f;
        if (frac > 0f) {
            View fill = new View(act);
            fill.setBackground(rounded(fillColor, 4, act));
            track.addView(fill, new LinearLayout.LayoutParams(0, h, frac));
        }
        View rest = new View(act);
        track.addView(rest, new LinearLayout.LayoutParams(0, h, Math.max(0f, 1f - frac)));
        return track;
    }

    /** 只读设置卡：显示 当前值，点击弹出编辑对话框（页面无常驻输入框）。 */
    private static LinearLayout valueCard(Activity act, P c, String label, String valueText,
                                          String desc, boolean number, String hint,
                                          java.util.function.Consumer<String> onSave) {
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        rippleBg(card, rounded(c.card, 14, act), act);
        int p = dp(act, 13);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(act, 3), 0, dp(act, 3));
        card.setLayoutParams(lp);
        card.addView(text(act, label + "：" + valueText, 14f, true, c.textMain));
        if (desc != null && !desc.isEmpty()) {
            card.addView(text(act, desc, 11f, false, c.textSub));
        }
        card.setOnClickListener(v -> editDialog(act, c, label, hint, valueText, number, onSave));
        return card;
    }

    /** 通用编辑对话框（替代常驻输入框）。 */
    private static void editDialog(Activity act, P c, String title, String hint, String value,
                                   boolean number, java.util.function.Consumer<String> onSave) {
        try {
            LinearLayout box = column(act);
            box.addView(text(act, hint, 12f, false, c.textSub));
            final EditText ed = new EditText(act);
            ed.setHint(hint);
            ed.setText(value);
            if (number) {
                ed.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            }
            box.addView(ed);
            new AlertDialog.Builder(act)
                    .setTitle(title)
                    .setView(box)
                    .setPositiveButton("保存", (d, w) -> {
                        try {
                            onSave.accept(ed.getText().toString().trim());
                        } catch (Throwable t) {
                            toast(act, "保存失败：" + t);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    /** 简单选项菜单（用于目标卡「⋯更多」）。 */
    private static void optionMenu(Activity act, String title, String[] items,
                                   java.util.function.IntConsumer onPick) {
        try {
            new AlertDialog.Builder(act)
                    .setTitle(title)
                    .setItems(items, (d, w) -> {
                        try {
                            onPick.accept(w);
                        } catch (Throwable t) {
                            toast(act, "操作失败：" + t);
                        }
                    })
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private static int dp(Activity act, int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    private static void toast(Activity act, String s) {
        try {
            Toast.makeText(act, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private static String fmtTime(long ms) {
        if (ms <= 0) return "-";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(ms));
    }

    private static String fmtTimeFull(long ms) {
        if (ms <= 0) return "-";
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(ms));
    }

    private static long todayStart() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(l.get(i));
        }
        return sb.toString();
    }

    private static void confirm(Activity act, String msg, Runnable ok) {
        try {
            new AlertDialog.Builder(act)
                    .setMessage(msg)
                    .setPositiveButton("确定", (d, w) -> ok.run())
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    /** 统计某账号今日完成数：[已签, 参与统计的目标数]。 */
    private static int[] countToday(Activity act, long id) {
        int signed = 0, enabledN = 0;
        long t0 = todayStart();
        for (ConfigStore.Target t : ConfigStore.load(act, "u" + id)) {
            if (!t.enabled || t.pauseUntil > System.currentTimeMillis()) continue;
            enabledN++;
            if (t.last >= t0) signed++;
        }
        return new int[]{signed, enabledN};
    }

    /** 去前缀并截断长文本作摘要。 */
    private static String brief(String s, int max) {
        if (s == null) return "";
        String b = s.startsWith("[TGX自动签到]") && s.length() > 13
                ? s.substring(13).trim() : s;
        b = b.replace('\n', ' ');
        return b.length() <= max ? b : b.substring(0, Math.max(1, max - 1)) + "…";
    }

    // ==================== 页面：主面板 ====================

    private static void showMain(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);

        // 渐变头部
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setBackground(gradient(c.accent, c.accentEnd, 18, act));
        int hp = dp(act, 16);
        head.setPadding(hp, hp, hp, hp);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, dp(act, 4), 0, dp(act, 10));
        head.setLayoutParams(hlp);

        head.addView(text(act, "TGX AUTOSIGN", 10.5f, true, c.headSub));
        String big;
        int signed = 0, enabledN = 0;
        if (accId > 0) {
            int[] t = countToday(act, accId);
            signed = t[0];
            enabledN = t[1];
            big = "今日已签  " + signed + " / " + enabledN;
        } else {
            big = "尚未识别账号";
        }
        TextView bigv = text(act, big, 21f, true, c.headText);
        bigv.setPadding(0, dp(act, 6), 0, dp(act, 8));
        head.addView(bigv);
        head.addView(progressBar(act, signed, enabledN, 0xFFF6FBFF, 0x33000000));
        View gap = new View(act);
        gap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 10)));
        head.addView(gap);

        // 状态胶囊行（均可点击：账号→切换 / 总开关→切换 / 自动学习→学习设置）
        LinearLayout chips = new LinearLayout(act);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);

        TextView accChip = chip(act, "账号 "
                + (accId > 0 ? accLabel(SignEngine.accountName(accId), accId) : "…") + " ›", 0x26FFFFFF, c.headText);
        accChip.setOnClickListener(v -> showAccounts(act));
        chips.addView(accChip);

        TextView swChip = chip(act, ConfigStore.enabled(act) ? "总开关 开" : "总开关 关",
                0x26FFFFFF, ConfigStore.enabled(act) ? c.headText : 0xFFFFB4B4);
        swChip.setOnClickListener(v -> {
            ConfigStore.setEnabled(act, !ConfigStore.enabled(act));
            showMain(act);
        });
        chips.addView(swChip);

        TextView alChip = chip(act, ConfigStore.autoLearn(act) ? "自动学习 开" : "自动学习 关",
                0x26FFFFFF, c.headText);
        alChip.setOnClickListener(v -> showSettingsLearn(act));
        chips.addView(alChip);
        head.addView(chips);

        int anchorM = ConfigStore.timeAnchorMinutes(act);
        String schedule = (anchorM >= 0
                ? "每天 " + String.format(Locale.getDefault(), "%02d:%02d", anchorM / 60, anchorM % 60)
                : "每隔 " + ConfigStore.intervalHours(act) + " 小时")
                + " · 窗口 ±" + ConfigStore.windowMinutes(act) + " 分钟";
        head.addView(text(act, schedule, 11.5f, false, c.headSub));
        box.addView(head);

        // ---- 签到 ----
        List<ConfigStore.Target> targets = accId > 0 ? ConfigStore.load(act, "u" + accId) : null;
        box.addView(section(act, c, "签到"));
        box.addView(menuItem(act, c, "目标列表",
                accId > 0 ? targets.size() + " 个目标 · 今日 " + signed + "/" + enabledN
                        : "尚未识别账号",
                () -> showTargets(act)));
        int accN = SignEngine.knownAccounts().size();
        String curName = accId > 0 ? SignEngine.accountName(accId) : "";
        box.addView(menuItem(act, c, "账号一览", accId > 0
                        ? (curName.isEmpty() ? String.valueOf(accId) : curName)
                        + " · 共 " + accN + " 个账号"
                        : "尚未识别账号",
                () -> showAccounts(act)));

        // ---- 管理 ----
        box.addView(section(act, c, "管理"));
        List<ConfigStore.Note> notes = ConfigStore.loadNotes(act);
        String noteSub = notes.isEmpty()
                ? "暂无事件，签到/学习后会记录在这里"
                : fmtTime(notes.get(notes.size() - 1).t) + " "
                + brief(notes.get(notes.size() - 1).text, 26);
        box.addView(menuItem(act, c, "通知中心", noteSub,
                notes.isEmpty() ? null : String.valueOf(notes.size()), c.accent,
                () -> showNotes(act)));
        box.addView(menuItem(act, c, "统计", "全账号今日完成与累计成功", () -> showStats(act)));
        box.addView(menuItem(act, c, "设置", "调度 · 学习判定 · 通知 · 名单与数据", () -> showSettings(act)));
        box.addView(menuItem(act, c, "备份与迁移", "JSON 导入/导出，剪贴板或文件", () -> showBackup(act)));

        // ---- 高级 ----
        box.addView(section(act, c, "高级"));
        box.addView(menuItem(act, c, "诊断与运维",
                "自诊断 · 运行日志 · 识别账号 · 重扫符号", () -> showAdvanced(act)));

        show(act, "TGX自动签到", box);
    }

    // ==================== 页面：诊断与运维 ====================

    private static void showAdvanced(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);

        box.addView(section(act, c, "诊断"));
        box.addView(menuItem(act, c, "自诊断", "符号 · 发送路径 · Hook 状态 · 账号槽位", () -> showDiag(act)));
        box.addView(menuItem(act, c, "未识别回复", "判定词没覆盖到的回复线索池", () -> showUnk(act)));
        box.addView(menuItem(act, c, "运行日志", "最近 400 条，语义着色，可复制", () -> showLogs(act)));

        box.addView(section(act, c, "运维操作"));
        box.addView(card(act, c,
                text(act, "符号发现失败 / 账号识别异常时使用：", 11.5f, false, c.textSub),
                row(act,
                        btn(act, c, "识别账号", c.accent, v -> {
                            SignEngine.refreshAccountsNow();
                            toast(act, "已触发识别，几秒后重新进入本页查看");
                        }),
                        btn(act, c, "重扫符号", c.accent, v -> {
                            SignEngine.rescanNow();
                            toast(act, "已触发重新发现");
                        }))));

        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "诊断与运维", box);
    }

    // ==================== 页面：账号切换 ====================

    /** 若有显示名用显示名，否则回退账号号。 */
    private static String accLabel(String name, long id) {
        return name == null || name.isEmpty() ? String.valueOf(id) : name;
    }

    /** 目标页的返回去向：true = 从账号一览进入，返回一览；false = 返回主面板。 */
    private static boolean targetsFromAccounts = false;

    // ==================== 页面：账号一览（对齐 TGAutoSign：每账号一张独立卡片，点击进入该账号专属页） ====================

    private static void showAccounts(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);
        List<Long> accs = SignEngine.knownAccounts();
        if (accs.isEmpty()) {
            box.addView(card(act, c, text(act,
                    "还没有识别到任何账号。\n请确认 TGX 已登录，到「诊断与运维」点「识别账号」重试。",
                    13f, false, c.textSub)));
        } else {
            int sumDone = 0, sumTotal = 0;
            for (long id : accs) {
                int[] st = countToday(act, id);
                sumDone += st[0];
                sumTotal += st[1];
            }
            box.addView(section(act, c, "共 " + accs.size() + " 个登录账号 · 今日总进度 "
                    + sumDone + "/" + sumTotal));

            long now = System.currentTimeMillis();
            for (long id : accs) {
                List<ConfigStore.Target> ts = ConfigStore.load(act, "u" + id);
                int[] st = countToday(act, id);
                int fails = 0, pending = 0, paused = 0, frozen = 0, successSum = 0;
                for (ConfigStore.Target t : ts) {
                    successSum += t.successCount;
                    if (!t.enabled) {
                        frozen++;
                    } else if (t.pauseUntil > now) {
                        paused++;
                    } else {
                        if (t.pendingSince > 0) pending++;
                        if (t.failCount > 0) fails++;
                    }
                }
                final boolean cur = id == accId;
                final long fid = id;

                LinearLayout card = card(act, c, cur ? c.cardAlt : c.card);
                card.setOnClickListener(v -> {
                    accId = fid;
                    targetsFromAccounts = true;
                    showTargets(act);
                });
                card.setClickable(true);

                // 行1：账号号与显示名（+当前标记）……今日 x/y
                LinearLayout line1 = new LinearLayout(act);
                line1.setOrientation(LinearLayout.HORIZONTAL);
                line1.setGravity(Gravity.CENTER_VERTICAL);
                String accName = SignEngine.accountName(id);
                line1.addView(text(act, "账号 " + id
                        + (accName.isEmpty() ? "" : " · " + accName)
                        + (SignEngine.tdlibByUser.get(id) == null ? " · 未在线" : ""),
                        14.5f, true, c.textMain));
                if (cur) {
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    clp.leftMargin = dp(act, 6);
                    TextView curChip = chip(act, "当前", alphaBg(c.accent), c.accent);
                    curChip.setLayoutParams(clp);
                    line1.addView(curChip);
                }
                TextView sp = new TextView(act);
                sp.setText("");
                line1.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
                line1.addView(text(act, "今日 " + st[0] + "/" + st[1], 13f, true,
                        st[0] >= st[1] && st[1] > 0 ? c.ok : c.textMain));
                card.addView(line1);

                // 行2：该账号独立进度条
                card.addView(progressBar(act, st[0], Math.max(st[1], 1), c.accent, alphaBg(c.textSub)));

                // 行3：摘要（问题项只在非零时显示， TGAutoSign「需处理」风格）
                StringBuilder sb = new StringBuilder();
                sb.append(ts.size()).append(" 个目标 · 累计成功 ").append(successSum).append(" 次");
                if (fails > 0) sb.append(" · 失败 ").append(fails);
                if (pending > 0) sb.append(" · 在途 ").append(pending);
                if (paused > 0) sb.append(" · 暂停 ").append(paused);
                if (frozen > 0) sb.append(" · 冻结 ").append(frozen);
                TextView sub = text(act, sb.toString(), 11.5f, false,
                        fails > 0 ? c.warn : c.textSub);
                sub.setPadding(0, dp(act, 4), 0, 0);
                card.addView(sub);

                // 行4：接收自动同步开关（v1.0.10：学习到的新目标只同步到勾选了的账号）
                LinearLayout syncLine = new LinearLayout(act);
                syncLine.setOrientation(LinearLayout.HORIZONTAL);
                syncLine.setGravity(Gravity.CENTER_VERTICAL);
                syncLine.setPadding(0, dp(act, 6), 0, 0);
                TextView syncLbl = text(act, "接收自动同步", 11.5f, false, c.textSub);
                syncLine.addView(syncLbl);
                TextView syncSp = new TextView(act);
                syncLine.addView(syncSp, new LinearLayout.LayoutParams(0, 1, 1f));
                final boolean sOn = ConfigStore.accSyncEnabled(act, id);
                TextView syncChip = chip(act, sOn ? "开" : "关",
                        sOn ? alphaBg(c.ok) : alphaBg(c.textSub), sOn ? c.ok : c.textSub);
                syncChip.setOnClickListener(v -> {
                    ConfigStore.setAccSyncEnabled(act, fid, !ConfigStore.accSyncEnabled(act, fid));
                    showAccounts(act);
                });
                syncLine.addView(syncChip);
                card.addView(syncLine);
                box.addView(card);
            }
        }
        box.addView(row(act,
                btn(act, c, "识别账号", c.accent, v -> {
                    SignEngine.refreshAccountsNow();
                    toast(act, "已触发识别");
                }),
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "账号一览", box);
    }

    // ==================== 页面：目标列表 ====================

    private static void showTargets(Activity act) {
        if (accId <= 0) {
            toast(act, "尚未识别账号");
            return;
        }
        P c = pal(act);
        LinearLayout box = column(act);
        List<ConfigStore.Target> targets = ConfigStore.load(act, "u" + accId);

        if (targets.isEmpty()) {
            box.addView(card(act, c, text(act,
                    "该账号还没有签到目标。\n· 私聊/群/频道里 bot 发带「签到」按钮的消息会自动加入\n· 也可点下方「添加目标」手动创建", 12.5f, false, c.textSub)));
        }
        long now = System.currentTimeMillis();
        for (int i = 0; i < targets.size(); i++) {
            final ConfigStore.Target t = targets.get(i);

            String status;
            int dot;
            if (t.pauseUntil > now) {
                status = "暂停至 " + fmtTime(t.pauseUntil);
                dot = c.textSub;
            } else if (!t.enabled) {
                status = "已冻结";
                dot = c.textSub;
            } else if (t.pendingSince > 0) {
                status = "在途等待回复…";
                dot = c.warn;
            } else if (t.last >= todayStart()) {
                status = "今日已签";
                dot = c.ok;
            } else if (t.failCount > 0) {
                status = "重试中（连败 " + t.failCount + "）";
                dot = c.danger;
            } else if (t.nextAt > now) {
                status = "下次 " + fmtTime(t.nextAt);
                dot = c.accent;
            } else {
                status = "待执行";
                dot = c.warn;
            }

            LinearLayout card = card(act, c, c.cardAlt);

            // 行1：状态/类型胶囊
            LinearLayout top = new LinearLayout(act);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(chip(act, status, alphaBg(dot), dot));
            top.addView(chip(act, t.chatId > 0 ? "私聊"
                    : (t.bot.startsWith("频道:") ? "频道" : "群"), c.chipBg, c.textSub));
            if (!t.btnData.isEmpty()) {
                top.addView(chip(act, "按钮型", alphaBg(c.accent), c.accent));
            }
            if (t.chatId == 0) {
                top.addView(chip(act, "待解析", alphaBg(c.warn), c.warn));
            }
            LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            top.addView(new View(act), spacer);
            card.addView(top);

            TextView name = text(act, t.bot, 15f, true, c.textMain);
            name.setPadding(0, dp(act, 4), 0, 0);
            card.addView(name);

            String sub1 = (t.command.isEmpty() ? "按钮签到（自动学习）" : t.command)
                    + (t.keywords.isEmpty() ? "" : " · 判定: " + join(t.keywords));
            card.addView(text(act, sub1, 12f, false, c.textSub));
            String sub2 = (t.last > 0 ? "上次 " + fmtTime(t.last) : "尚未成功")
                    + " · 成功 " + t.successCount + " 次"
                    + (t.btnText.isEmpty() ? "" : " · 按钮「" + t.btnText + "」");
            card.addView(text(act, sub2, 11.5f, false, c.textSub));

            // 行末按钮：高频操作直接放（立即 / 暂停），低频收进「⋯更多」
            final boolean paused = t.pauseUntil > now;
            card.addView(row(act,
                    btn(act, c, "立即", c.ok, v -> {
                        SignEngine.testTargetNow(accId, t.bot);
                        toast(act, "已排程，数秒内执行");
                        refreshTargetsSoon(act);
                    }),
                    btn(act, c, paused ? "恢复" : "暂停7天", paused ? c.ok : c.warn, v -> {
                        SignEngine.pauseTargetFor(accId, t.bot, paused ? 0 : 7);
                        refreshTargetsSoon(act);
                    }),
                    btn(act, c, "⋯ 更多", c.textSub, v -> optionMenu(act, t.bot,
                            new String[]{"判定词…",
                                    t.enabled ? "冻结（停用但不删）" : "解冻（恢复启用）",
                                    "删除目标…"},
                            idx -> {
                                if (idx == 0) {
                                    editKeywords(act, t);
                                } else if (idx == 1) {
                                    SignEngine.setTargetEnabledFor(accId, t.bot, !t.enabled);
                                    refreshTargetsSoon(act);
                                } else {
                                    confirm(act, "删除目标 " + t.bot + "？", () -> {
                                        SignEngine.removeTargetFor(accId, t.bot);
                                        refreshTargetsSoon(act);
                                    });
                                }
                            }))));
            box.addView(card);
        }

        box.addView(row(act,
                btn(act, c, "＋ 添加目标", c.ok, v -> showAdd(act)),
                btn(act, c, targetsFromAccounts ? "账号一览" : "返回", c.textSub, v -> {
                    boolean fromAcc = targetsFromAccounts;
                    targetsFromAccounts = false;
                    if (fromAcc) showAccounts(act);
                    else showMain(act);
                })));
        String tName = SignEngine.accountName(accId);
        show(act, "目标列表 · 账号 " + accId
                + (tName.isEmpty() ? "" : "（" + tName + "）"), box);
    }

    /** 判定词编辑对话框。 */
    private static void editKeywords(Activity act, ConfigStore.Target t) {
        editDialog(act, pal(act), "判定词 · " + t.bot,
                "多个词用逗号分隔；留空 = 任意回复即算成功",
                join(t.keywords), false, v -> {
                    SignEngine.setKeywordsFor(accId, t.bot, v);
                    toast(act, "已保存");
                    refreshTargetsSoon(act);
                });
    }

    private static void refreshTargetsSoon(Activity act) {
        // 配置写入已切到引擎线程，稍等再刷新列表才能看到最新状态
        new android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed(() -> {
                    try {
                        if (act != null && !act.isFinishing()) showTargets(act);
                    } catch (Throwable ignored) {
                    }
                }, 300L);
    }

    // ==================== 页面：添加目标 ====================

    private static void showAdd(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);
        box.addView(card(act, c, text(act,
                "目标可填：@bot · @群用户名 · 群:标题 · 频道:标题\n"
                        + "· 命令：bot 需要先收到指令才出键盘时填（如 /checkin）\n"
                        + "· 命令可留空：bot 会主动推送带签到按钮的消息时，自动学习会接管",
                12f, false, c.textSub)));

        box.addView(fieldLabel(act, c, "目标"));
        final EditText edBot = new EditText(act);
        edBot.setHint("@bot / @群用户名 / 群:标题 / 频道:标题");
        box.addView(edBot);

        box.addView(fieldLabel(act, c, "签到命令（可留空）"));
        final EditText edCmd = new EditText(act);
        edCmd.setHint("/checkin");
        box.addView(edCmd);

        box.addView(fieldLabel(act, c, "判定词（可留空 = 任意回复算成功）"));
        final EditText edKw = new EditText(act);
        edKw.setHint("成功,已签到");
        box.addView(edKw);

        box.addView(row(act,
                btn(act, c, "保存", c.ok, v -> {
                    String bot = edBot.getText().toString().trim();
                    String cmd = edCmd.getText().toString().trim();
                    String kw = edKw.getText().toString().trim();
                    if (bot.isEmpty()) {
                        toast(act, "bot 名不能为空");
                        return;
                    }
                    if (!bot.startsWith("@") && !bot.startsWith("群:") && !bot.startsWith("频道:")) bot = "@" + bot;
                    SignEngine.addTargetFor(accId, bot, cmd, kw);
                    toast(act, cmd.isEmpty() ? "已保存，等待 bot 推送按钮自动接管" : "已保存，首轮自动解析并发送");
                    refreshTargetsSoon(act);
                }),
                btn(act, c, "返回", c.textSub, v -> showTargets(act))));
        show(act, "添加签到目标 · 账号 " + accId, box);
    }

    /** 表单字段小标题。 */
    private static TextView fieldLabel(Activity act, P c, String s) {
        TextView tv = text(act, s, 11.5f, true, c.textSub);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(act, 4), dp(act, 8), 0, dp(act, 2));
        tv.setLayoutParams(lp);
        return tv;
    }

    // ==================== 页面：设置（分组导航） ====================

    private static void showSettings(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);

        boolean en = ConfigStore.enabled(act);
        int anchorM = ConfigStore.timeAnchorMinutes(act);
        String sched = (en ? "总开关 开" : "总开关 关")
                + " · " + (anchorM >= 0
                ? "每天 " + String.format(Locale.getDefault(), "%02d:%02d", anchorM / 60, anchorM % 60)
                : "每隔 " + ConfigStore.intervalHours(act) + " 小时")
                + " · ±" + ConfigStore.windowMinutes(act) + " 分钟"
                + " · 首开补签 " + on(ConfigStore.openRun(act));
        box.addView(section(act, c, "运行"));
        box.addView(menuItem(act, c, "调度", sched, () -> showSettingsSchedule(act)));
        box.addView(menuItem(act, c, "学习与判定",
                "自动学习 " + on(ConfigStore.autoLearn(act))
                        + " · 同步勾选账号 " + on(ConfigStore.learnAll(act))
                        + " · 宽松 " + on(ConfigStore.lenient(act)),
                () -> showSettingsLearn(act)));

        box.addView(section(act, c, "通知"));
        box.addView(menuItem(act, c, "通知偏好",
                "常驻 " + on(ConfigStore.entryNotification(act))
                        + " · 对话 " + on(ConfigStore.logSaved(act))
                        + " · 推送 " + on(ConfigStore.notifyPush(act))
                        + " · 目标 " + (ConfigStore.notifyTarget(act).isEmpty() ? "收藏夹" : ConfigStore.notifyTarget(act))
                        + " · 摘要 " + on(ConfigStore.summaryEnabled(act)),
                () -> showSettingsNotify(act)));

        box.addView(section(act, c, "数据"));
        box.addView(menuItem(act, c, "名单与数据",
                "排除 " + ConfigStore.blockedBots(act).size() + " 个 bot · 清空目标（危险）",
                () -> showSettingsData(act)));

        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "设置", box);
    }

    private static String on(boolean b) {
        return b ? "开" : "关";
    }

    // ---- 设置子页：调度 ----

    private static void showSettingsSchedule(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);

        box.addView(toggleCard(act, c, "总开关", "全局暂停/恢复所有自动签到",
                ConfigStore.enabled(act), v -> {
                    ConfigStore.setEnabled(act, !ConfigStore.enabled(act));
                    showSettingsSchedule(act);
                }));

        box.addView(toggleCard(act, c, "首次打开自动签到",
                "每天第一次打开 TGX 时立即补签今日未完成的目标（已签的不重复）",
                ConfigStore.openRun(act), v -> {
                    ConfigStore.setOpenRun(act, !ConfigStore.openRun(act));
                    showSettingsSchedule(act);
                }));

        // ---- 签到方式：每天定时（默认 23:00）或按间隔小时，自由切换 ----
        int anchor = ConfigStore.timeAnchorMinutes(act);
        String modeText = anchor >= 0
                ? "每天 " + String.format(Locale.getDefault(), "%02d:%02d", anchor / 60, anchor % 60)
                : "每隔 " + ConfigStore.intervalHours(act) + " 小时";
        box.addView(menuItem(act, c, "签到方式", modeText + " · 点击切换",
                () -> pickScheduleMode(act)));

        box.addView(valueCard(act, c, "随机窗口（分钟）", String.valueOf(ConfigStore.windowMinutes(act)),
                "在定时/间隔基础上加 0~N 分钟随机偏移，0 = 关闭", true, "60", v -> {
                    try {
                        int w = Integer.parseInt(v);
                        ConfigStore.setWindowMinutes(act, w);
                        SignEngine.rescheduleAll("窗口改为 " + w + " 分钟");
                        showSettingsSchedule(act);
                    } catch (Throwable t) {
                        toast(act, "请输入数字");
                    }
                }));
        box.addView(valueCard(act, c, "补签截止（小时）", String.valueOf(ConfigStore.makeupHours(act)),
                "错过定时后多久内补跑", true, "24", v -> {
                    try {
                        ConfigStore.setMakeupHours(act, Integer.parseInt(v));
                        showSettingsSchedule(act);
                    } catch (Throwable t) {
                        toast(act, "请输入数字");
                    }
                }));
        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showSettings(act))));
        show(act, "设置 · 调度", box);
    }

    /** 选择签到方式：间隔模型直接改小时；定时模型两级选择（小时 → 半/整点）。 */
    private static void pickScheduleMode(Activity act) {
        optionMenu(act, "签到方式", new String[]{"每天定时（推荐）", "按间隔小时"}, idx -> {
            if (idx == 0) {
                pickAnchorHour(act);
            } else {
                optionMenu(act, "间隔几小时", new String[]{"6", "12", "24", "48", "自定义…"}, h -> {
                    if (h < 4) {
                        applyInterval(act, new String[]{"6", "12", "24", "48"}[h]);
                    } else {
                        editDialog(act, pal(act), "间隔（小时）", "如 24", "24", true, v -> applyInterval(act, v));
                    }
                });
            }
        });
    }

    private static void applyInterval(Activity act, String hours) {
        try {
            int h = Integer.parseInt(hours);
            if (h <= 0) throw new IllegalArgumentException();
            ConfigStore.setTimeAnchorMinutes(act, -1);
            ConfigStore.setIntervalHours(act, h);
            SignEngine.rescheduleAll("改为每隔 " + h + " 小时");
            toast(act, "已改为每隔 " + h + " 小时签到");
            showSettingsSchedule(act);
        } catch (Throwable t) {
            toast(act, "请输入正整数");
        }
    }

    /** 定时时间一级：小时（0-23）→ 二级：分钟（00 / 30 半小时档）。 */
    private static void pickAnchorHour(Activity act) {
        String[] hours = new String[24];
        for (int i = 0; i < 24; i++) hours[i] = String.format(Locale.getDefault(), "%02d 时", i);
        int cur = Math.max(0, ConfigStore.timeAnchorMinutes(act)) / 60;
        optionMenu(act, "每天几点（当前 " + String.format(Locale.getDefault(), "%02d", cur) + " 点左右）",
                hours, h -> pickAnchorMinute(act, h));
    }

    private static void pickAnchorMinute(Activity act, final int hour) {
        optionMenu(act, String.format(Locale.getDefault(), "%02d 点的哪一步", hour),
                new String[]{"00 分", "30 分"}, m -> {
                    int minutes = hour * 60 + (m == 0 ? 0 : 30);
                    ConfigStore.setTimeAnchorMinutes(act, minutes);
                    SignEngine.rescheduleAll("改为每天 "
                            + String.format(Locale.getDefault(), "%02d:%02d", hour, m == 0 ? 0 : 30));
                    toast(act, "已改为每天 "
                            + String.format(Locale.getDefault(), "%02d:%02d", hour, m == 0 ? 0 : 30) + " 签到");
                    showSettingsSchedule(act);
                });
    }

    // ---- 设置子页：学习与判定 ----

    private static void showSettingsLearn(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);

        box.addView(toggleCard(act, c, "零点击自动学习", "带签到按钮的消息自动签；群回复键盘/确认按钮也自动处理",
                ConfigStore.autoLearn(act), v -> {
                    ConfigStore.setAutoLearn(act, !ConfigStore.autoLearn(act));
                    showSettingsLearn(act);
                }));
        box.addView(toggleCard(act, c, "学习后同步其他账号", "新学到的目标同步到勾选「接收同步」的账号（账号一览里设置）",
                ConfigStore.learnAll(act), v -> {
                    ConfigStore.setLearnAll(act, !ConfigStore.learnAll(act));
                    showSettingsLearn(act);
                }));
        box.addView(toggleCard(act, c, "宽松模式", "发出后超时无回复也按成功计",
                ConfigStore.lenient(act), v -> {
                    ConfigStore.setLenient(act, !ConfigStore.lenient(act));
                    showSettingsLearn(act);
                }));

        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showSettings(act))));
        show(act, "设置 · 学习与判定", box);
    }

    // ---- 设置子页：通知 ----

    private static void showSettingsNotify(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);

        box.addView(toggleCard(act, c, "常驻通知入口",
                "通知栏常驻的快捷入口；关闭后可从侧边抽屉「自动签到」或任意聊天发 /sign 打开面板",
                ConfigStore.entryNotification(act), v -> {
                    ConfigStore.setEntryNotification(act, !ConfigStore.entryNotification(act));
                    Notify.postEntryNotification(act);   // 立即生效：关=撤下，开=重新贴出
                    showSettingsNotify(act);
                }));
        box.addView(toggleCard(act, c, "通知栏推送", "签到/学习事件推送到 Android 通知栏",
                ConfigStore.notifyPush(act), v -> {
                    ConfigStore.setNotifyPush(act, !ConfigStore.notifyPush(act));
                    showSettingsNotify(act);
                }));
        String nt = ConfigStore.notifyTarget(act);
        box.addView(valueCard(act, c, "通知目标", nt.isEmpty() ? "收藏夹（默认）" : nt,
                "签到结果/摘要/学习提示集中发到这里；填 @频道 @群 / -100…，输入 - 恢复收藏夹",
                false, "收藏夹 / @频道 / @群 / -100…（- 恢复）", v -> {
                    if (v.equals("-")) v = "";
                    ConfigStore.setNotifyTarget(act, v);
                    showSettingsNotify(act);
                }));
        box.addView(valueCard(act, c, "通知自动删除（分钟）", String.valueOf(ConfigStore.autoDeleteMinutes(act)),
                "发到对话的通知在 N 分钟后自动删除，0 = 不删；默认 1440（24 小时），进程重启也不会漏删", true, "1440", v -> {
                    try {
                        ConfigStore.setAutoDeleteMinutes(act, Integer.parseInt(v));
                        showSettingsNotify(act);
                    } catch (Throwable t) {
                        toast(act, "请输入数字");
                    }
                }));
        box.addView(toggleCard(act, c, "对话推送（收藏夹/通知目标）",
                "签到结果/学习提示/每日摘要发到收藏夹或设置的通知目标，24 小时后自动删除；"
                        + "关闭后只进模块内通知中心（面板·通知中心或 /sign notes 查看）",
                ConfigStore.logSaved(act), v -> {
                    ConfigStore.setLogSaved(act, !ConfigStore.logSaved(act));
                    showSettingsNotify(act);
                }));
        box.addView(toggleCard(act, c, "每日摘要", "每天把完成情况发到收藏夹",
                ConfigStore.summaryEnabled(act), v -> {
                    ConfigStore.setSummaryEnabled(act, !ConfigStore.summaryEnabled(act));
                    showSettingsNotify(act);
                }));

        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showSettings(act))));
        show(act, "设置 · 通知", box);
    }

    // ---- 设置子页：名单与数据 ----

    private static void showSettingsData(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);

        box.addView(section(act, c, "排除名单"));
        box.addView(blockCard(act, c));

        box.addView(section(act, c, "危险操作"));
        box.addView(card(act, c, c.cardAlt,
                text(act, "清空本账号全部目标", 13.5f, true, c.danger),
                text(act, "删除 " + (accId > 0 ? SignEngine.accTag(accId) : "账号…") + " 的全部签到目标，不可恢复",
                        11.5f, false, c.textSub),
                row(act, btn(act, c, "清空全部目标", c.danger, v -> {
                    if (accId <= 0) {
                        toast(act, "尚未识别账号");
                        return;
                    }
                    confirm(act, "确定删除 " + SignEngine.accTag(accId) + " 的全部目标？", () -> {
                        SignEngine.clearAccountTargets(accId);
                        toast(act, "已清空");
                        showSettingsData(act);
                    });
                }))));

        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showSettings(act))));
        show(act, "设置 · 名单与数据", box);
    }

    /** 排除名单卡片：列表 + 移除 + 添加。 */
    private static LinearLayout blockCard(Activity act, P c) {
        LinearLayout card = card(act, c, c.card,
                text(act, "名单内的 bot 不会被自动学习，也不会被 /sign push 复制",
                        11.5f, false, c.textSub));
        List<String> blocked = ConfigStore.blockedBots(act);
        if (blocked.isEmpty()) {
            card.addView(text(act, "（空）暂不排除任何 bot", 12f, false, c.textSub));
        } else {
            for (String b : blocked) {
                LinearLayout r = new LinearLayout(act);
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                TextView name = text(act, b, 12.5f, false, c.textMain);
                name.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                r.addView(name);
                r.addView(btn(act, c, "移除", c.danger, v -> {
                    ConfigStore.unblockBot(act, b);
                    showSettingsData(act);
                }));
                card.addView(r);
            }
        }
        LinearLayout addRow = new LinearLayout(act);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText ed = new EditText(act);
        ed.setHint("@bot");
        addRow.addView(ed, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addRow.addView(btn(act, c, "排除", c.warn, v -> {
            String b = ed.getText().toString().trim();
            if (b.isEmpty()) {
                toast(act, "请输入 bot 名");
                return;
            }
            if (!b.startsWith("@") && !b.startsWith("群:")) b = "@" + b;
            ConfigStore.blockBot(act, b);
            showSettingsData(act);
        }));
        card.addView(addRow);
        return card;
    }

    /** 开关卡片：标题 + 说明 + 右侧 开/关 胶囊，带涟漪。 */
    private static LinearLayout toggleCard(Activity act, P c, String label, String desc,
                                           boolean onState, View.OnClickListener onClick) {
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        rippleBg(card, rounded(c.card, 14, act), act);
        int p = dp(act, 13);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(act, 3), 0, dp(act, 3));
        card.setLayoutParams(lp);

        LinearLayout texts = new LinearLayout(act);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(act, label, 14f, true, c.textMain));
        if (desc != null && !desc.isEmpty()) {
            texts.addView(text(act, desc, 11f, false, c.textSub));
        }
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(texts);
        card.addView(chip(act, onState ? "开" : "关",
                onState ? alphaBg(c.ok) : c.chipBg, onState ? c.ok : c.textSub));
        card.setOnClickListener(v -> {
            try {
                onClick.onClick(v);
            } catch (Throwable t) {
                toast(act, "操作失败：" + t);
            }
        });
        return card;
    }

    // ==================== 页面：统计 ====================

    private static void showStats(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);
        List<String> lines = Diag.statsSnapshot();
        boolean first = true;
        LinearLayout card = null;
        for (String s : lines) {
            boolean isAccountLine = s.startsWith("账号 ");
            if (isAccountLine) {
                card = card(act, c, c.cardAlt);
                // 解析 "账号 123：今日 2/5，共 6 目标"
                String accPart = s.contains("：") ? s.substring(0, s.indexOf("：")) : s;
                String rest = s.contains("：") ? s.substring(s.indexOf("：") + 1) : "";
                card.addView(text(act, accPart, 13.5f, true, c.accent));
                int done = parseDone(rest), total = parseTotal(rest);
                if (total > 0) {
                    card.addView(progressBar(act, done, total, c.ok, c.track));
                }
                box.addView(card);
                first = false;
                continue;
            }
            if (card == null) {
                card = card(act, c, c.cardAlt);
                box.addView(card);
            }
            TextView tv = text(act, s, 11.5f, false, c.textSub);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setPadding(0, dp(act, 2), 0, dp(act, 2));
            if (s.contains("今日已签")) tv.setTextColor(c.ok);
            if (s.contains("暂停中") || s.contains("冻结")) tv.setTextColor(c.textSub);
            if (s.contains("连败")) tv.setTextColor(c.danger);
            card.addView(tv);
        }
        if (first) {
            box.addView(card(act, c, text(act, "（还没有识别到账号）", 12.5f, false, c.textSub)));
        }
        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "统计", box);
    }

    private static int parseDone(String s) {
        try {
            int i = s.indexOf("今日 ") + 3;
            return Integer.parseInt(s.substring(i, s.indexOf('/', i)).trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int parseTotal(String s) {
        try {
            int i = s.indexOf('/') + 1;
            int end = s.indexOf('，', i);
            if (end < 0) end = s.length();
            return Integer.parseInt(s.substring(i, end).trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    // ==================== 页面：通知中心 ====================

    private static void showNotes(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);
        List<ConfigStore.Note> notes = ConfigStore.loadNotes(act);
        if (notes.isEmpty()) {
            box.addView(card(act, c, text(act,
                    "（空）还没有事件\n签到结果、学习提示会记录在这里\n是否发往频道/收藏夹由设置·通知偏好决定",
                    12.5f, false, c.textSub)));
        } else {
            for (int i = notes.size() - 1; i >= Math.max(0, notes.size() - 50); i--) {
                ConfigStore.Note n = notes.get(i);
                LinearLayout card = card(act, c, c.cardAlt);
                TextView head = text(act, fmtTimeFull(n.t) + " · " + SignEngine.accTag(n.acc), 10.5f, true, c.textSub);
                card.addView(head);
                String body = n.text.startsWith("[TGX自动签到]") && n.text.length() > 13
                        ? n.text.substring(13).trim() : n.text;
                TextView tv = text(act, body, 12f, false, c.textMain);
                tv.setPadding(0, dp(act, 3), 0, 0);
                card.addView(tv);
                box.addView(card);
            }
        }
        box.addView(row(act,
                btn(act, c, "清空", c.danger, v -> {
                    ConfigStore.clearNotes(act);
                    showNotes(act);
                }),
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "通知中心 · " + notes.size() + " 条", box);
    }

    // ==================== 页面：运行日志 ====================

    private static void showLogs(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);
        java.util.ArrayDeque<String> ring = Diag.logSnapshot();
        StringBuilder sb = new StringBuilder();
        for (String s : ring) sb.append(s).append('\n');
        if (sb.length() == 0) sb.append("（暂无日志）");

        LinearLayout card = card(act, c, c.cardAlt);
        LinearLayout innerBox = new LinearLayout(act);
        innerBox.setOrientation(LinearLayout.VERTICAL);
        for (String line : sb.toString().split("\n")) {
            int color = c.textSub;
            if (line.contains("失败") || line.contains("错误") || line.contains("reject")
                    || line.contains("无法") || line.contains("不可用")) {
                color = c.danger;
            } else if (line.contains("成功") || line.contains("已按压") || line.contains("已登记")
                    || line.contains("已学习") || line.contains("已挂接")) {
                color = c.ok;
            } else if (line.contains("重试") || line.contains("顺延") || line.contains("退避")) {
                color = c.warn;
            }
            TextView tv = text(act, line, 10.5f, false, color);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setPadding(0, 0, 0, dp(act, 2));
            innerBox.addView(tv);
        }
        ScrollView inner = new ScrollView(act);
        inner.addView(innerBox, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 300)));
        inner.post(() -> inner.fullScroll(View.FOCUS_DOWN));
        card.addView(inner);
        box.addView(card);

        box.addView(row(act,
                btn(act, c, "复制全部", c.accent, v -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("TgxAutoSign log", sb.toString()));
                        toast(act, "已复制");
                    } catch (Throwable t) {
                        toast(act, "复制失败：" + t);
                    }
                }),
                btn(act, c, "清空", c.danger, v -> {
                    Diag.clearLogs();
                    showLogs(act);
                })));
        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "运行日志 · " + ring.size() + " 条", box);
    }

    // ==================== 页面：自诊断 ====================

    private static void showDiag(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);
        List<String> lines = Diag.diagLines();
        LinearLayout card = card(act, c, c.cardAlt);
        for (String s : lines) {
            int color = c.textSub;
            if (s.contains("未发现") || s.contains("未挂接") || s.contains("不可用")) color = c.warn;
            if (s.contains("已挂接") || s.contains("可用")) color = c.ok;
            TextView tv = text(act, s, 11.5f, false, color);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setPadding(0, dp(act, 2), 0, dp(act, 2));
            card.addView(tv);
        }
        box.addView(card);
        box.addView(row(act,
                btn(act, c, "重扫符号", c.accent, v -> {
                    SignEngine.rescanNow();
                    toast(act, "已触发重新发现");
                }),
                btn(act, c, "识别账号", c.accent, v -> {
                    SignEngine.refreshAccountsNow();
                    toast(act, "已触发识别");
                }),
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "自诊断", box);
    }

    // ==================== 页面：未识别回复池 ====================

    private static void showUnk(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);
        String snapshot = Diag.unkSnapshot();
        LinearLayout card = card(act, c, c.cardAlt);
        for (String line : snapshot.split("\n")) {
            TextView tv = text(act, line, 12f, false, c.textMain);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setPadding(0, 0, 0, dp(act, 2));
            card.addView(tv);
        }
        box.addView(card);
        box.addView(text(act, "补判定词：目标列表点「判定词」或 /sign kw @bot 词1,词2", 12f, false, c.textSub));
        box.addView(row(act,
                btn(act, c, "清空", c.danger, v -> {
                    Diag.clearUnk();
                    showUnk(act);
                }),
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "未识别回复池", box);
    }

    // ==================== 页面：导入/导出 ====================

    private static void showBackup(Activity act) {
        P c = pal(act);
        LinearLayout box = column(act);
        box.addView(card(act, c,
                text(act, "备份目录", 13.5f, true, c.textMain),
                text(act, Backup.backupDirPath() + "\n（需 root 文件管理器访问）", 11.5f, false, c.textSub),
                text(act, "导出生成 JSON（含全部账号目标与全部设置）；\n导入合并目录下全部 *.json（不清空已有），设置同步应用。",
                        11.5f, false, c.textSub)));
        box.addView(row(act,
                btn(act, c, "导出配置", c.ok, v -> {
                    toast(act, "正在导出…");
                    Backup.exportConfigAsync(p ->
                            toast(act, p != null ? "已导出：" + p : "导出失败，看运行日志"));
                }),
                btn(act, c, "导入配置", c.accent, v -> {
                    toast(act, "正在导入…");
                    Backup.importConfigAsync(r ->
                            toast(act, r != null ? "导入完成：" + r : "导入失败，看运行日志"));
                })));
        box.addView(card(act, c, c.cardAlt,
                text(act, "剪贴板搬运（免 root，换机最方便）", 12.5f, true, c.textMain),
                text(act, "复制导出的 JSON 文本 → 发给自己任意聊天/备忘录 → 新设备复制后点「从剪贴板导入」",
                        11f, false, c.textSub),
                row(act,
                        btn(act, c, "复制导出到剪贴板", c.accent, v -> {
                            Backup.buildExportJsonAsync(json -> {
                                if (json == null) {
                                    toast(act, "导出失败，看运行日志");
                                    return;
                                }
                                try {
                                    ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                                    cm.setPrimaryClip(ClipData.newPlainText("tgxautosign-backup", json));
                                    toast(act, "已复制 JSON（" + Math.max(1, json.length() / 1024) + " KB）");
                                } catch (Throwable t) {
                                    toast(act, "复制失败：" + t);
                                }
                            });
                        }),
                        btn(act, c, "从剪贴板导入", c.accent, v -> {
                            try {
                                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                                CharSequence txt = null;
                                if (cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                                    txt = cm.getPrimaryClip().getItemAt(0).coerceToText(act);
                                }
                                if (txt == null || txt.length() == 0) {
                                    toast(act, "剪贴板是空的");
                                    return;
                                }
                                Backup.importFromJsonAsync(txt.toString(),
                                        r -> toast(act, r != null ? "已导入：" + r : "导入失败，看运行日志"));
                            } catch (Throwable t) {
                                toast(act, "导入失败：" + t);
                            }
                        }))));
        box.addView(row(act,
                btn(act, c, "返回", c.textSub, v -> showMain(act))));
        show(act, "配置导入 / 导出", box);
    }
}
