package yc999g.tgxcheck;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 零依赖自检（不跑 Android，不需要 JUnit）。
 *
 * 直接编译模块源码 + android.jar 存根，反射调用纯逻辑函数做断言校验：
 *   isSignCommand / boundaryContains / parseKeywords / ConfigStore.mergeSlotOf 等。
 *
 * 用法（见 tools/selfcheck.ps1）：
 *   javac -encoding UTF-8 -cp "<android.jar>;<libxposed.jar>" -d <out> <src>... SelfCheck.java
 *   java  -cp "<out>;<android.jar>" yc999g.tgxcheck.SelfCheck
 *
 * 退出码 0 = 全部通过；1 = 有失败用例。
 *
 * 注意：本文件位于 tools/ 而非 app/src/main/java，不会打进 APK。
 */
public final class SelfCheck {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        try {
            Method isSignCommand = priv(SignEngine.class, "isSignCommand", String.class);
            Method boundaryContains = priv(Text.class, "boundaryContains", String.class, String.class);
            Method parseKeywords = priv(Text.class, "parseKeywords", String.class);

            // ---- 1. 命令前缀严格匹配（防 /signal、/signup 误命中）----
            eq("cmd:/sign", true, isSignCommand.invoke(null, "/sign"));
            eq("cmd:/sign panel", true, isSignCommand.invoke(null, "/sign panel"));
            eq("cmd:/sign\\n", true, isSignCommand.invoke(null, "/sign\n"));
            eq("cmd:/sign\\t", true, isSignCommand.invoke(null, "/sign\t"));
            eq("cmd:/sign(U+3000)", true, isSignCommand.invoke(null, "/sign\u3000x"));
            eq("cmd:/signal", false, isSignCommand.invoke(null, "/signal"));
            eq("cmd:/sign123", false, isSignCommand.invoke(null, "/sign123"));
            eq("cmd:/signup", false, isSignCommand.invoke(null, "/signup"));
            eq("cmd:/sig", false, isSignCommand.invoke(null, "/sig"));
            eq("cmd:empty", false, isSignCommand.invoke(null, ""));

            // ---- 2. 英文整词匹配（按钮/回复判定）----
            eq("kw:sign in", true, boundaryContains.invoke(null, "sign in", "sign"));
            eq("kw:a sign b", true, boundaryContains.invoke(null, "a sign b", "sign"));
            eq("kw:sign", true, boundaryContains.invoke(null, "sign", "sign"));
            eq("kw:signature", false, boundaryContains.invoke(null, "signature", "sign"));
            eq("kw:design", false, boundaryContains.invoke(null, "design", "sign"));
            eq("kw:signup", false, boundaryContains.invoke(null, "signup", "sign"));
            eq("kw:signsign", false, boundaryContains.invoke(null, "signsign", "sign"));
            eq("kw:multi sign", true, boundaryContains.invoke(null, "signature x sign", "sign"));
            eq("kw:no match", false, boundaryContains.invoke(null, "abc", "sign"));

            // ---- 3. 判定词 CSV 解析（中英文逗号、空项）----
            eq("csv:mixed", Arrays.asList("a", "b", "c"), parseKeywords.invoke(null, "a, b，c"));
            eq("csv:blank", new ArrayList<String>(), parseKeywords.invoke(null, " , ，"));
            eq("csv:empty", new ArrayList<String>(), parseKeywords.invoke(null, ""));
            eq("csv:null", new ArrayList<String>(), parseKeywords.invoke(null, (String) null));

            // ---- 4. 导入/推送合并定位（chatId 优先，未解析退回同名 bot）----
            List<ConfigStore.Target> l1 = new ArrayList<>();
            l1.add(target("foo", 0L));
            eq("merge:unresolved-by-bot", 0, ConfigStore.mergeSlotOf(l1, 0L, "foo"));
            eq("merge:unresolved-by-bot-ci", 0, ConfigStore.mergeSlotOf(l1, 0L, "FOO"));
            eq("merge:fills-unresolved", 0, ConfigStore.mergeSlotOf(l1, 123L, "foo"));

            List<ConfigStore.Target> l2 = new ArrayList<>();
            l2.add(target("foo", 123L));
            // 同 chatId 但不同 bot：不再复用该槽位（同一群里可能有多个 bot 目标）
            eq("merge:by-chat-different-bot", -1, ConfigStore.mergeSlotOf(l2, 123L, "bar"));
            eq("merge:resolved-not-slot", -1, ConfigStore.mergeSlotOf(l2, 0L, "foo"));

            // 同一个群里两个 bot：各占各的槽位
            List<ConfigStore.Target> l2b = new ArrayList<>();
            l2b.add(target("foo", -100L));
            l2b.add(target("bar", -100L));
            eq("merge:multi-bot-same-chat", 1, ConfigStore.mergeSlotOf(l2b, -100L, "bar"));
            eq("merge:multi-bot-same-chat-foo", 0, ConfigStore.mergeSlotOf(l2b, -100L, "foo"));

            // 同名 bot：私聊目标 + 群目标 + 未解析条目并存时按 chatId 精确命中，不串号
            List<ConfigStore.Target> l3 = new ArrayList<>();
            l3.add(target("foo", 11L));
            l3.add(target("foo", -100L));
            l3.add(target("foo", 0L));
            eq("merge:pick-priv", 0, ConfigStore.mergeSlotOf(l3, 11L, "foo"));
            eq("merge:pick-group", 1, ConfigStore.mergeSlotOf(l3, -100L, "foo"));
            eq("merge:pick-unresolved", 2, ConfigStore.mergeSlotOf(l3, 0L, "foo"));
            eq("merge:learn-into-unresolved", 2, ConfigStore.mergeSlotOf(l3, 999L, "foo"));
            eq("merge:unknown-bot", -1, ConfigStore.mergeSlotOf(l3, 999L, "bar"));

            // ---- 5. 基础定位函数 ----
            eq("indexOf:bot-ci", 0, ConfigStore.indexOf(l3, "FOO"));
            eq("indexOf:missing", -1, ConfigStore.indexOf(l3, "bar"));
            eq("indexOfChat:group", 1, ConfigStore.indexOfChat(l3, -100L));
            eq("indexOfChat:zero-guard", -1, ConfigStore.indexOfChat(l3, 0L));

            // ---- 6. 签到按钮文案判定（关键词命中 + 风险词排除）----
            Method isSignBtn = priv(Text.class, "isSignButtonText", String.class);
            eq("btn:签到", true, isSignBtn.invoke(null, "签到"));
            eq("btn:每日打卡", true, isSignBtn.invoke(null, "每日打卡"));
            eq("btn:Check in", true, isSignBtn.invoke(null, "Check in"));
            eq("btn:Sign", true, isSignBtn.invoke(null, "Sign"));
            eq("btn:signup-excluded", false, isSignBtn.invoke(null, "Sign up"));
            eq("btn:signature-excluded", false, isSignBtn.invoke(null, "Signature of Me"));
            eq("btn:login-excluded", false, isSignBtn.invoke(null, "Log in"));
            eq("btn:help-excluded", false, isSignBtn.invoke(null, "Help & Support"));
            eq("btn:null", false, isSignBtn.invoke(null, (String) null));
            // v1.0.9 实测踩坑：整蛊 bot 的「不需要签到」按钮不能被学成签到目标
            eq("btn:refuse-excluded", false, isSignBtn.invoke(null, "给我退下，本爷不需要签到"));
            eq("btn:no-need-excluded", false, isSignBtn.invoke(null, "无需签到"));
            eq("btn:refuse-en-excluded", false, isSignBtn.invoke(null, "No need to check in"));
            eq("btn:already-ok", true, isSignBtn.invoke(null, "已签到成功"));

            // ---- 7. 目标名规范化（bot/群/频道前缀）----
            Method normalizeBot = priv(Text.class, "normalizeBot", String.class);
            eq("norm:bot", "@foo", normalizeBot.invoke(null, "foo"));
            eq("norm:keep@", "@foo", normalizeBot.invoke(null, "@foo"));
            eq("norm:trim", "@foo", normalizeBot.invoke(null, " foo "));
            eq("norm:group", "群:测试群", normalizeBot.invoke(null, "群:测试群"));
            eq("norm:channel", "频道:测试频道", normalizeBot.invoke(null, "频道:测试频道"));

            // ---- 8. 失败退避阶梯（5m→15m→45m→2h→4h，之后封顶）----
            Method backoffMs = priv(SignEngine.class, "backoffMs", int.class);
            eq("bk:1", 300_000L, backoffMs.invoke(null, 1));
            eq("bk:2", 900_000L, backoffMs.invoke(null, 2));
            eq("bk:3", 2_700_000L, backoffMs.invoke(null, 3));
            eq("bk:4", 7_200_000L, backoffMs.invoke(null, 4));
            eq("bk:5", 14_400_000L, backoffMs.invoke(null, 5));
            eq("bk:99-cap", 14_400_000L, backoffMs.invoke(null, 99));
            eq("bk:0-clamp", 300_000L, backoffMs.invoke(null, 0));

            // ---- 9. 帮助文档（与说明页共用同一份，防两处漂移）----
            Method helpText = priv(Commands.class, "helpText");
            String help = String.valueOf(helpText.invoke(null));
            eq("help:add", true, help.contains("/sign add"));
            eq("help:notify", true, help.contains("/sign notify"));
            eq("help:notes", true, help.contains("/sign notes"));
            eq("help:channel", true, help.contains("频道"));
            eq("help:no-stale-usage", false, help.contains("#sign"));
        } catch (Throwable t) {
            failures.add("FATAL: " + t);
            t.printStackTrace();
        }

        System.out.println();
        System.out.println("通过 " + passed + " 项"
                + (failures.isEmpty() ? "，全部用例 OK" : "，失败 " + failures.size() + " 项："));
        for (String f : failures) System.out.println("  [FAIL] " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    private static ConfigStore.Target target(String bot, long chatId) {
        ConfigStore.Target t = new ConfigStore.Target();
        t.bot = bot;
        t.chatId = chatId;
        return t;
    }

    private static Method priv(Class<?> cls, String name, Class<?>... sig) throws Exception {
        Method m = cls.getDeclaredMethod(name, sig);
        m.setAccessible(true);
        return m;
    }

    private static void eq(String name, Object expect, Object actual) {
        boolean ok = expect == null ? actual == null : expect.equals(actual);
        if (ok) {
            passed++;
        } else {
            failures.add(name + " 期望=" + str(expect) + " 实际=" + str(actual));
        }
    }

    private static String str(Object o) {
        if (o instanceof List) {
            StringBuilder sb = new StringBuilder("[");
            List<?> l = (List<?>) o;
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(l.get(i));
            }
            return sb.append(']').toString();
        }
        return String.valueOf(o);
    }
}
