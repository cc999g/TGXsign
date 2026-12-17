package yc999g.tgxcheck;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 模块说明页（桌面入口）。
 *
 * 业务配置都在 Telegram X 进程内的面板完成；本页只负责：
 * 安装使用说明、快速命令参考（与 /sign help 单一来源）、排障、
 * 以及「打开 / 停止 TGX」等便捷跳转。
 *
 * 视觉与 Panel 统一：深/浅色自适应的卡片式布局。
 */
public final class MainActivity extends Activity {

    private static final String HELP_CMD = "/sign help";
    private static final String TGX_PKG = "org.thunderdog.challegram";

    // ---- 配色（与 Panel 同一体系） ----
    private boolean dark;
    private int bg, card, textMain, textSub, accent, accentEnd, line;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applyPalette();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, dp(24));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 头部卡片 ----
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{accent, accentEnd});
        g.setCornerRadius(dp(18));
        head.setBackground(g);
        int hp = dp(18);
        head.setPadding(hp, hp, hp, hp);
        head.addView(text("AUTOSIGN · MODULE", 10f, true, 0xCCFFFFFF, 0.12f, Typeface.DEFAULT));
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text("TGX自动签到", 24f, true, 0xFFFFFFFF, 0f, Typeface.DEFAULT_BOLD);
        titleRow.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ver = text("v" + SignEngine.MODULE_VERSION, 12f, true, 0xFFFFFFFF, 0f, Typeface.DEFAULT_BOLD);
        ver.setBackground(rounded(0x2EFFFFFF, 14));
        ver.setPadding(dp(12), dp(5), dp(12), dp(5));
        titleRow.addView(ver);
        head.addView(titleRow);
        head.addView(text("Telegram X 多账号定时自动签到", 14f, false, 0xE6FFFFFF, 0f, Typeface.DEFAULT));
        root.addView(head, margins(0, 0, 0, 14));

        // ---- 快速开始 ----
        root.addView(sectionLabel("快速开始"));
        root.addView(stepCard(1, "启用模块",
                "LSPosed 中开启本模块，作用域勾选「Telegram X」；仅支持 Modern API（LSPosed 2.x）"));
        root.addView(stepCard(2, "重启 Telegram X",
                "强停后重新打开 TGX，出现「已注入」提示即生效；可用下方按钮跳转系统设置停止"));
        root.addView(stepCard(3, "打开面板",
                "侧边抽屉「自动签到」/ 通知栏入口 / 任意聊天发送 /sign；先给 10 个账号登录 TGX"));

        // ---- 动作 ----
        root.addView(sectionLabel("快捷操作"));
        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.addView(actionBtn("打开 Telegram X", accent, v -> openTgx()), weights());
        acts.addView(actionBtn("停止 TGX（系统设置）", textSub, v -> stopTgx()), weights());
        acts.addView(actionBtn("复制 /sign help", textSub, v -> copy(HELP_CMD, "已复制，粘贴到 TGX 任意聊天发送")), weights());
        root.addView(acts);
        root.addView(text("「停止 TGX」会跳到系统应用详情页，点「强行停止」即可让模块下次注入生效（无需 root）。", 11f, false, textSub, 0f, Typeface.DEFAULT));

        // ---- 命令参考（与 /sign help 单一来源） ----
        root.addView(sectionLabel("命令参考"));
        LinearLayout cmdCard = new LinearLayout(this);
        cmdCard.setOrientation(LinearLayout.VERTICAL);
        cmdCard.setBackground(rounded(card, 16));
        int cp = dp(14);
        cmdCard.setPadding(cp, cp, cp, cp);
        String[] lines = Commands.helpText().split("\n");
        for (String ln : lines) {
            boolean isTitle = ln.startsWith("[TGX自动签到]");
            TextView t = text(ln.replace("[TGX自动签到] ", ""), isTitle ? 12.5f : 12f,
                    isTitle, isTitle ? textMain : textSub, 0f,
                    isTitle ? Typeface.DEFAULT_BOLD : Typeface.MONOSPACE);
            t.setLineSpacing(dp(3), 1f);
            if (isTitle) t.setPadding(0, dp(2), 0, dp(4));
            cmdCard.addView(t);
        }
        root.addView(cmdCard, margins(0, 0, 0, 0));

        // ---- 说明 ----
        root.addView(sectionLabel("说明"));
        root.addView(bulletCard(
                "· 签到依赖 TGX 进程存活，进程被杀不执行，重开后自动补跑",
                "· 建议在 TGX 设置里把「账号自删期」设为 12 个月",
                "· 群/频道签到：自动学习按钮后无需发言，模块只按压不发言",
                "· 数据全部保存在 TGX 进程内（本地 SharedPreferences），不上传",
                "· 失败自动退避 5m→4h，尊重 FLOOD_WAIT；TGX 升级后请到面板·自诊断确认挂接"));

        // ---- 排障 ----
        root.addView(sectionLabel("排障"));
        root.addView(bulletCard(
                "· 收不到 /sign help 回执：重开 TGX 看有没有「已注入」Toast",
                "· 有 Toast 但没回执：符号发现失败，面板·自诊断 / adb logcat -s TgxAutoSign",
                "· 没 Toast：检查 LSPosed 模块启用与作用域勾选"));

        setContentView(scroll);
    }

    // ==================== 视觉 ====================

    private void applyPalette() {
        dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            bg = 0xFF141A24; card = 0xFF1B2431; textMain = 0xFFEAF0F8; textSub = 0xFF8E9AAF;
            accent = 0xFF22D3EE; accentEnd = 0xFF3B82F6; line = 0xFF2A3547;
        } else {
            bg = 0xFFF6F8FC; card = 0xFFFFFFFF; textMain = 0xFF16202E; textSub = 0xFF5E6878;
            accent = 0xFF0891B2; accentEnd = 0xFF2563EB; line = 0xFFE3E9F2;
        }
    }

    private TextView text(String s, float sp, boolean bold, int color, float letter, Typeface tf) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.getPaint().setFakeBoldText(bold);
        if (tf != null) tv.setTypeface(tf);
        if (letter > 0) tv.setLetterSpacing(letter);
        tv.setPadding(0, dp(3), 0, dp(3));
        return tv;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView sectionLabel(String s) {
        TextView tv = text(s, 11f, true, textSub, 0.14f, Typeface.DEFAULT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(6), dp(14), 0, dp(6));
        tv.setLayoutParams(lp);
        return tv;
    }

    /** 步骤卡：圆形序号 + 标题 + 描述。 */
    private LinearLayout stepCard(int no, String title, String desc) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setBackground(rounded(card, 16));
        int p = dp(14);
        row.setPadding(p, p, p, p);

        TextView num = text(String.valueOf(no), 14f, true, 0xFFFFFFFF, 0f, Typeface.DEFAULT_BOLD);
        num.setBackground(rounded(accent, 20));
        num.setGravity(Gravity.CENTER);
        num.setPadding(dp(11), dp(8), dp(11), dp(8));
        row.addView(num);
        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(dp(12), 1));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(title, 14.5f, true, textMain, 0f, Typeface.DEFAULT));
        texts.addView(text(desc, 12f, false, textSub, 0f, Typeface.DEFAULT));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setLayoutParams(margins(0, 0, 0, dp(6)));
        return row;
    }

    /** 要点卡：若干行小字。 */
    private LinearLayout bulletCard(String... lines) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(card, 16));
        int p = dp(14);
        box.setPadding(p, dp(10), p, dp(10));
        for (String s : lines) {
            box.addView(text(s, 12.5f, false, textSub, 0f, Typeface.DEFAULT));
        }
        return box;
    }

    private Button actionBtn(String label, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(11.5f);
        b.setTextColor(color);
        GradientDrawable bg = rounded((color & 0x00FFFFFF) | 0x2E000000, 24);
        try {
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), bg, null));
        } catch (Throwable ignored) {
            b.setBackground(bg);
        }
        b.setPadding(dp(6), dp(9), dp(6), dp(9));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(v -> {
            try {
                l.onClick(v);
            } catch (Throwable t) {
                toast("操作失败：" + t);
            }
        });
        return b;
    }

    private LinearLayout.LayoutParams weights() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        return lp;
    }

    private LinearLayout.LayoutParams margins(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    // ==================== 动作 ====================

    private void openTgx() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(TGX_PKG);
            if (i == null) {
                toast("未安装 Telegram X（" + TGX_PKG + "）");
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast("打开失败：" + t);
        }
    }

    /** 跳到系统应用详情页（不需要 root），由用户在系统页点「强行停止」。 */
    private void stopTgx() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + TGX_PKG));
            startActivity(i);
            toast("在系统页点「强行停止」，再重新打开 TGX 即可重新注入");
        } catch (Throwable t) {
            toast("跳转失败：" + t);
        }
    }

    private void copy(String value, String doneTip) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("TGX自动签到", value));
            toast(doneTip);
        } catch (Throwable t) {
            toast("复制失败：" + t);
        }
    }

    private void toast(String s) {
        try {
            Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
