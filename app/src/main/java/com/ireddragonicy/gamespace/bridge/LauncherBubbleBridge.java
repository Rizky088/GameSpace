/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 */
package com.ireddragonicy.gamespace.bridge;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure-Java bridge loaded into Launcher3QuickStep by GameSpace's Zygisk module
 * so GameSpace's in-game sidebar can open any app directly inside Android 17's
 * native Bubble Bar via SystemUiProxy.showAppBubble().
 *
 * Intentionally pure Java (no Kotlin stdlib or Hilt types) so it loads cleanly
 * inside Launcher3's ClassLoader without external dependencies.
 */
public final class LauncherBubbleBridge {
    private static final String TAG = "GameSpaceBubble";
    public static final String ACTION_SHOW_APP_BUBBLE =
            "com.ireddragonicy.gamespace.ACTION_SHOW_APP_BUBBLE";
    public static final String EXTRA_PACKAGE = "package_name";
    public static final String EXTRA_CALLER_TOKEN = "caller_token";
    private static final String ALLOWED_CALLER_PKG = "com.ireddragonicy.gamespace";

    private static final AtomicBoolean sInstalled = new AtomicBoolean(false);

    private LauncherBubbleBridge() {}

    /** Called once from Zygisk inside com.android.launcher3 after Application init. */
    public static void install(final Context appContext) {
        if (appContext == null || !sInstalled.compareAndSet(false, true)) {
            return;
        }
        try {
            final Context ctx = appContext.getApplicationContext() != null
                    ? appContext.getApplicationContext() : appContext;
            final Handler mainHandler = new Handler(Looper.getMainLooper());
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !ACTION_SHOW_APP_BUBBLE.equals(intent.getAction())) {
                        return;
                    }
                    // Verify caller identity via AMS-authenticated PendingIntent token
                    PendingIntent token = intent.getParcelableExtra(
                            EXTRA_CALLER_TOKEN, PendingIntent.class);
                    if (token == null || !ALLOWED_CALLER_PKG.equals(token.getCreatorPackage())) {
                        Log.w(TAG, "Rejected unauthorized bubble request");
                        return;
                    }
                    final String pkg = intent.getStringExtra(EXTRA_PACKAGE);
                    if (pkg == null || pkg.isEmpty()) return;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showAppBubbleInternal(ctx, pkg);
                        }
                    });
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_SHOW_APP_BUBBLE);
            ctx.registerReceiver(receiver, filter, null, mainHandler, Context.RECEIVER_EXPORTED);
            Log.i(TAG, "Android 17 Bubble bridge registered in " + ctx.getPackageName());
        } catch (Throwable t) {
            sInstalled.set(false);
            Log.w(TAG, "Failed to register Bubble bridge: " + t.getMessage(), t);
        }
    }

    private static void showAppBubbleInternal(Context ctx, String packageName) {
        try {
            Intent launchIntent = ctx.getPackageManager().getLaunchIntentForPackage(packageName);
            if (launchIntent == null) {
                Log.w(TAG, "No launch intent for " + packageName);
                return;
            }
            launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

            ClassLoader cl = ctx.getClassLoader();
            Class<?> proxyCls = cl.loadClass("com.android.quickstep.SystemUiProxy");

            Object singletonHolder = null;
            try {
                Field instanceField = proxyCls.getField("INSTANCE");
                singletonHolder = instanceField.get(null);
            } catch (NoSuchFieldException ignored) {
                Field companionField = proxyCls.getField("Companion");
                Object companion = companionField.get(null);
                Method getInst = companion.getClass().getMethod("getINSTANCE");
                singletonHolder = getInst.invoke(companion);
            }
            if (singletonHolder == null) {
                Log.w(TAG, "SystemUiProxy.INSTANCE is null");
                return;
            }

            Method getProxy = singletonHolder.getClass().getMethod("get", Context.class);
            Object proxy = getProxy.invoke(singletonHolder, ctx);
            if (proxy == null) {
                Log.w(TAG, "SystemUiProxy.INSTANCE.get(ctx) returned null");
                return;
            }

            Object entryPoint = resolveEntryPoint(cl);
            UserHandle user = Process.myUserHandle();

            Method target4 = null;
            Method target3 = null;
            Method target2 = null;
            for (Method m : proxy.getClass().getMethods()) {
                if (!"showAppBubble".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 2 || pt[0] != Intent.class) continue;
                if (pt.length == 4) target4 = m;
                else if (pt.length == 3) target3 = m;
                else if (pt.length == 2) target2 = m;
            }

            if (target4 != null) {
                target4.invoke(proxy, launchIntent, user, entryPoint, null);
                Log.i(TAG, "Opened Android 17 App Bubble (4-arg) for " + packageName);
            } else if (target3 != null) {
                target3.invoke(proxy, launchIntent, user, entryPoint);
                Log.i(TAG, "Opened Android 17 App Bubble (3-arg) for " + packageName);
            } else if (target2 != null) {
                target2.invoke(proxy, launchIntent, user);
                Log.i(TAG, "Opened Android 17 App Bubble (2-arg) for " + packageName);
            } else {
                Log.w(TAG, "SystemUiProxy.showAppBubble method not found");
            }
        } catch (Throwable t) {
            Log.e(TAG, "showAppBubble failed for " + packageName + ": " + t.getMessage(), t);
        }
    }

    private static Object resolveEntryPoint(ClassLoader cl) {
        try {
            Class<?> epCls = cl.loadClass("com.android.wm.shell.shared.bubbles.logging.EntryPoint");
            Object[] constants = epCls.getEnumConstants();
            if (constants != null && constants.length > 0) {
                for (Object c : constants) {
                    String name = c.toString();
                    if ("TASKBAR_ICON_MENU".equals(name) || "ALL_APPS_ICON_MENU".equals(name)) {
                        return c;
                    }
                }
                return constants[0];
            }
        } catch (Throwable ignored) {}
        return null;
    }
}
