package yc999g.tgxcheck;

import java.util.ArrayList;
import java.util.List;

/**
 * Text —— 从 SignEngine 拆出的职责模块（v1.17.0 结构重构）。
 *
 * 与原引擎同包，使用包内可见的静态状态；方法均为静态无状态调用。
 */
final class Text {

    static final String[] SIGN_BTN_WORDS = {
            // 中文
            "签到", "簽到", "打卡", "签到领", "每日签到", "每日打卡", "签到奖励", "簽到獎勵", "出勤",
            // 英文多词短语
            "checkin", "check in", "check-in", "signin", "sign in", "sign-in",
            "daily sign", "daily check", "clock in", "clock-in", "punch in", "attendance",
            // 英文单词（靠下方排除名单避开 sign up / check balance 等）
            "sign", "check", "daily", "claim", "reward", "bonus"
    };

    static final String[] SIGN_BTN_EXCLUDE = {
            "sign up", "signup", "register", "login", "log in", "logout", "sign out",
            "balance", "status", "settings", "setting", "help", "cancel", "exit", "quit",
            "invite", "share", "buy", "pay", "order", "subscribe", "unsubscribe",
            "delete", "remove", "history", "profile", "support",
            "注册", "登录", "登入", "注销", "退出", "取消", "余额", "设置", "帮助",
            "购买", "支付", "订单", "分享", "邀请", "删除", "历史", "个人中心",
            // 否定/拒绝类：bot 发「不需要签到」「无需打卡」这类整蛊按钮时不能学（v1.0.9 实测踩坑）
            "不需要", "无需", "不用", "不必", "没必要", "退下", "没签到", "未签到",
            "停止签到", "签到结束", "no need", "not need", "don't need"
    };

    static boolean isAsciiWord(String w) {
        for (int i = 0; i < w.length(); i++) {
            char ch = w.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == ' ' || ch == '-' || ch == '_';
            if (!ok) return false;
        }
        return true;
    }

    static boolean isWordChar(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9');
    }

    static boolean boundaryContains(String text, String word) {
        int from = 0;
        while (true) {
            int i = text.indexOf(word, from);
            if (i < 0) return false;
            boolean leftOk = i == 0 || !isWordChar(text.charAt(i - 1));
            int end = i + word.length();
            boolean rightOk = end >= text.length() || !isWordChar(text.charAt(end));
            if (leftOk && rightOk) return true;
            from = i + 1;
        }
    }

    static boolean containsWord(String lower, String word) {
        return isAsciiWord(word) ? boundaryContains(lower, word) : lower.contains(word);
    }

    static boolean isSignButtonText(String text) {
        if (text == null || text.isEmpty()) return false;
        String low = text.toLowerCase(java.util.Locale.ROOT);
        for (String ex : SIGN_BTN_EXCLUDE) {
            if (containsWord(low, ex)) return false;
        }
        for (String w : SIGN_BTN_WORDS) {
            if (containsWord(low, w)) return true;
        }
        return false;
    }

    static boolean isNumeric(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    static boolean hasFlag(String[] tk, String flag) {
        for (String t : tk) if (t.equalsIgnoreCase(flag)) return true;
        return false;
    }

    static int parseInt(String[] tk, int i, int def) {
        try {
            return Integer.parseInt(tk[i]);
        } catch (Throwable e) {
            return def;
        }
    }

    static int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    static List<String> parseKeywords(String csv) {
        List<String> out = new ArrayList<>();
        if (csv != null && !csv.isEmpty()) {
            for (String s : csv.split("[，,]")) {
                if (!s.trim().isEmpty()) out.add(s.trim());
            }
        }
        return out;
    }

    static boolean containsAny(String text, List<String> keywords) {
        String lower = text == null ? "" : text.toLowerCase(java.util.Locale.ROOT);
        for (String k : keywords) {
            if (!k.isEmpty() && lower.contains(k.toLowerCase(java.util.Locale.ROOT))) return true;
        }
        return false;
    }

    /** 明显表示「这次没签成」的回复词（防止「签到失败」被关键词/任意回复判定成成功）。 */
    static final String[] FAIL_WORDS = {
            "签到失败", "失败", "未成功", "不能签到", "无法签到", "签到出错", "错误",
            "failed", "error", "not signed", "invalid"
    };

    /** 回复是否明显是失败信息。 */
    static boolean looksLikeFailure(String text) {
        if (text == null || text.isEmpty()) return false;
        String low = text.toLowerCase(java.util.Locale.ROOT);
        for (String w : FAIL_WORDS) {
            if (low.contains(w)) return true;
        }
        return false;
    }

    static String normalizeBot(String s) {
        if (s == null) return "";
        s = s.trim();
        // 「群:标题」「频道:标题」是私有群/频道学习后的标记名，不再加 @
        if (s.startsWith("@") || s.startsWith("群:") || s.startsWith("频道:")) return s;
        return "@" + s;
    }

    static final ThreadLocal<java.text.SimpleDateFormat> TS_FMT =
            ThreadLocal.withInitial(() -> new java.text.SimpleDateFormat(
                    "MM-dd HH:mm", java.util.Locale.getDefault()));

    static String formatTime(long ms) {
        return TS_FMT.get().format(new java.util.Date(ms));
    }

    static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        String line = i >= 0 ? s.substring(0, i) : s;
        return line.length() > 120 ? line.substring(0, 120) + "…" : line;
    }

    static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
