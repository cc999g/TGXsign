package yc999g.tgxcheck;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * TgxAutoSign —— LSPosed 模块入口（libxposed API 102，Modern API 仅此一个入口）。
 *
 * 更新流 Hook 通过 markUpdateHooked() 抢注防重复；SignEngine 静态状态全模块共享。
 */
public final class Entry extends XposedModule {

    private static final String HOST_PACKAGE = "org.thunderdog.challegram";

    private final SignEngine.LogSink sink = new SignEngine.LogSink() {
        @Override
        public void info(String tag, String msg) {
            try {
                log(Log.INFO, tag, msg);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void error(String tag, String msg, Throwable t) {
            try {
                log(Log.ERROR, tag, msg, t != null ? t : new RuntimeException(msg));
            } catch (Throwable ignored) {
            }
        }
    };

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        sink.info("TGX自动签到", "module loaded (libxposed API), process=" + safeProcessName(param));
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        if (!param.isFirstPackage()) return;
        if (!HOST_PACKAGE.equals(param.getPackageName())) return;

        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            hook(attach)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        Object arg = chain.getArg(0);
                        if (arg instanceof Context) {
                            Context ctx = (Context) arg;
                            try {
                                SignEngine.init(sink, ctx);
                            } catch (Throwable t) {
                                sink.error("TGX自动签到", "init failed", t);
                            }
                            if (!SignEngine.isMainProcess()) {
                                // 子进程不挂 Hook、不调度：否则会重复签到、并发写配置
                                sink.info("TGX自动签到", "非主进程，跳过 Hook 安装");
                                return result;
                            }
                            try {
                                SignEngine.installFrameworkHooks((m, cb) -> {
                                    hook(m)
                                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                            .intercept(ch -> {
                                                Object r = ch.proceed();
                                                try {
                                                    cb.after(ch.getThisObject());
                                                } catch (Throwable ignored) {
                                                }
                                                return r;
                                            });
                                });
                            } catch (Throwable t) {
                                sink.error("TGX自动签到", "installFrameworkHooks failed", t);
                            }
                            try {
                                SignEngine.setCtorHookInstaller(ctor -> {
                                    hook(ctor)
                                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                            .intercept(ch -> {
                                                Object r = ch.proceed();
                                                try {
                                                    SignEngine.onTdlibCreated(ch.getThisObject());
                                                } catch (Throwable ignored) {
                                                }
                                                return r;
                                            });
                                });
                            } catch (Throwable t) {
                                sink.error("TGX自动签到", "setCtorHookInstaller failed", t);
                            }
                            try {
                                SignEngine.setupUpdateHook(target -> {
                                    try {
                                        hook(target)
                                                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                                .intercept(ch -> {
                                                    Object r = ch.proceed();
                                                    try {
                                                        java.util.List<Object> as = ch.getArgs();
                                                        SignEngine.onUpdateHookFired(
                                                                ch.getThisObject(),
                                                                as != null ? as.toArray() : new Object[0]);
                                                    } catch (Throwable t2) {
                                                        sink.error("TGX自动签到", "update dispatch failed", t2);
                                                    }
                                                    return r;
                                                });
                                        sink.info("TGX自动签到", "已挂接更新流监听（libxposed API）");
                                    } catch (Throwable t2) {
                                        sink.error("TGX自动签到", "libxposed hook failed", t2);
                                    }
                                });
                            } catch (Throwable t) {
                                sink.error("TGX自动签到", "setupUpdateHook failed", t);
                            }
                            try {
                                SignEngine.setSendHookInstaller(target -> {
                                    try {
                                        hook(target)
                                                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                                .intercept(ch -> {
                                                    Object r = ch.proceed();
                                                    try {
                                                        SignEngine.onClientSend(ch.getThisObject(), ch.getArgs());
                                                    } catch (Throwable ignored) {
                                                    }
                                                    return r;
                                                });
                                        // 汇总日志由 SignEngine.maybeHookConcreteSends 输出（会挂具体类的多个 send 重载）
                                    } catch (Throwable t2) {
                                        sink.error("TGX自动签到", "Client send hook failed", t2);
                                    }
                                });
                                SignEngine.setupSendHook();
                            } catch (Throwable t) {
                                sink.error("TGX自动签到", "setSendHookInstaller failed", t);
                            }
                            try {
                                Drawer.setupDrawerEntry((target, cb) -> {
                                    try {
                                        hook(target)
                                                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                                .intercept(ch -> {
                                                    java.util.List<Object> as = ch.getArgs();
                                                    Object[] arr = as != null ? as.toArray() : new Object[0];
                                                    try {
                                                        if (cb.before(ch.getThisObject(), arr)) {
                                                            // 已处理（onClick 为 void，返回 null 安全）
                                                            return null;
                                                        }
                                                    } catch (Throwable ignored) {
                                                    }
                                                    return ch.proceed();
                                                });
                                    } catch (Throwable t2) {
                                        sink.error("TGX自动签到", "drawer hook failed: " + target, t2);
                                    }
                                });
                            } catch (Throwable t) {
                                sink.error("TGX自动签到", "setupDrawerEntry failed", t);
                            }
                            // 注：Activity.onResume 不再单独挂第二个 Hook ——
                            // installFrameworkHooks 里的那一个同时负责面板跟踪与「首次打开自动签到」
                        }
                        return result;
                    });
            sink.info("TGX自动签到", "hooked Application.attach for " + HOST_PACKAGE);
        } catch (Throwable t) {
            sink.error("TGX自动签到", "hook Application.attach failed", t);
        }
    }

    private static String safeProcessName(XposedModuleInterface.ModuleLoadedParam param) {
        try {
            return param.getProcessName();
        } catch (Throwable ignored) {
            return "unknown";
        }
    }
}
