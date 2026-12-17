package yc999g.tgxcheck;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import static yc999g.tgxcheck.SignEngine.accTag;

import static yc999g.tgxcheck.SignEngine.accTag;

/**
 * Android 通知栏：
 * 1. 常驻「入口」通知：点击直接在 Telegram X 进程内唤起 /sign 面板
 *    （PendingIntent 广播到 TGX 包内动态注册的 receiver，同 app 身份）。
 * 2. 事件推送：签到结果 / 学习提示发一条系统通知（无通知权限时静默跳过）。
 *
 * 全部 best-effort：任何一步失败只记日志，绝不让异常跑到宿主。
 */
final class Notify {

    static final String ACTION_OPEN_PANEL = "yc999g.tgxcheck.OPEN_PANEL";

    private static final String CH_ENTRY = "tgxautosign_entry";
    private static final String CH_EVENT = "tgxautosign_event";

    private Notify() {
    }

    /** 广播接收器导出标志：动态注册的 receiver 在 targetSdk 34+ 必须声明；
     *  API 26/27 无该常量，走老的重载（lint 对分支不敏感，误报时压制）。 */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    static void registerPanelReceiver(Context ctx) {
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    try {
                        SignEngine.openPanelFromNotification();
                    } catch (Throwable ignored) {
                    }
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_OPEN_PANEL);
            if (Build.VERSION.SDK_INT >= 33) {
                // 同 app（TGX uid）发出的 PendingIntent 广播，NOT_EXPORTED 即可收到
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter);
            }
        } catch (Throwable t) {
            SignEngine.logStatic("通知入口 receiver 注册失败：" + t);
        }
    }

    /** 常驻入口通知：LOW 优先级、无声音，点击唤起面板；设置关闭时立即撤下（v1.2.0）。 */
    @SuppressLint("MissingPermission")
    static void postEntryNotification(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (!ConfigStore.entryNotification(ctx)) {
                nm.cancel(1001);   // 开关已关：撤下常驻入口（抽屉 / /sign 仍可进面板）
                return;
            }
            if (!nm.areNotificationsEnabled()) return;
            ensureChannel(nm, CH_ENTRY, NotificationManager.IMPORTANCE_LOW);

            Intent i = new Intent(ACTION_OPEN_PANEL).setPackage(ctx.getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 1, i, flags);

            Notification.Builder b = new Notification.Builder(ctx, CH_ENTRY);
            b.setContentTitle("TGX自动签到")
                    .setContentText("点击打开签到面板（也可在任意聊天发送 /sign）")
                    .setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .setShowWhen(false);
            nm.notify(1001, b.build());
        } catch (Throwable t) {
            SignEngine.logStatic("入口通知失败：" + t);
        }
    }

    /** 事件推送：一条普通通知，几秒后自动消失不可见（系统按时清理）。 */
    @SuppressLint("MissingPermission")
    static void pushEvent(Context ctx, long acc, String text) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return;
            ensureChannel(nm, CH_EVENT, NotificationManager.IMPORTANCE_DEFAULT);

            Notification.Builder b = new Notification.Builder(ctx, CH_EVENT);
            b.setContentTitle("TGX自动签到 · " + accTag(acc))
                    .setContentText(firstLine(text))
                    .setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis());
            // 每账号一条覆盖式通知，避免通知栏刷屏
            nm.notify((int) ((100000 + acc) % 2100000000), b.build());
        } catch (Throwable t) {
            SignEngine.logStatic("事件通知失败：" + t);
        }
    }

    /** 已创建过的通知渠道（进程内缓存，避免每条推送都重建一次渠道）。 */
    private static final java.util.Set<String> CREATED_CHANNELS = new java.util.HashSet<>();

    private static void ensureChannel(NotificationManager nm, String id, int importance) {
        synchronized (CREATED_CHANNELS) {
            if (CREATED_CHANNELS.contains(id)) return;
        }
        try {
            NotificationChannel ch = new NotificationChannel(id, "TGX自动签到", importance);
            ch.setDescription("签到模块通知");
            nm.createNotificationChannel(ch);
            synchronized (CREATED_CHANNELS) {
                CREATED_CHANNELS.add(id);
            }
        } catch (Throwable t) {
            SignEngine.logStatic("通知渠道创建失败：" + t);
        }
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        String line = s.contains("\n") ? s.substring(0, s.indexOf('\n')) : s;
        return line.length() > 80 ? line.substring(0, 80) + "…" : line;
    }
}
