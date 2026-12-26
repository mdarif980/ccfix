package com.ccfix;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Member;

public class Hook implements IXposedHookLoadPackage {
    private static final String PKG = "dev.flexy.controlcenter.";
    private static volatile boolean done;
    private static float drag; // pixels pulled down on the lock screen
    // > 0 while the Notification Center itself is asking about the lock screen
    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>() {
        @Override protected int[] initialValue() { return new int[1]; }
    };

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) {
        if (!"com.android.systemui".equals(p.packageName)) return;
        // The original module's classes are found when it adds its view to the shade.
        XposedBridge.hookAllMethods(ViewGroup.class, "addView", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam m) {
                if (done || !(m.args[0] instanceof View)) return;
                Class<?> c = m.args[0].getClass();
                if (!c.getName().equals(PKG + "NotifCenter")) return;
                done = true;
                try {
                    install(c);
                    Context context = ((View) m.args[0]).getContext();
                    followDrag(c, context.getResources().getDisplayMetrics().density, context.getClassLoader());
                    XposedBridge.log("CCFix: installed");
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });
    }

    private static void install(Class<?> center) throws Exception {
        final Class<?> host = Class.forName(PKG + "CCHost", false, center.getClassLoader());
        XC_MethodHook scope = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam m) { DEPTH.get()[0]++; }
            @Override protected void afterHookedMethod(MethodHookParam m) { DEPTH.get()[0]--; }
        };
        for (String name : new String[] {"update", "route"}) {
            for (XC_MethodHook.Unhook u : XposedBridge.hookAllMethods(center, name, scope)) {
                deoptimize(u.getHookedMethod());
            }
        }
        XposedBridge.hookAllMethods(host, "lockScreenUp", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam m) {
                if (DEPTH.get()[0] <= 0 || !Boolean.TRUE.equals(m.getResult())) return;
                // 2 = shade pulled down over the lock screen; 1 = lock screen, possibly mid-drag
                int state = XposedHelpers.getStaticIntField(host, "barState");
                if (state != 1) drag = 0f;
                if (state == 2 || (state == 1 && drag > 0f)) m.setResult(false);
            }
        });
    }

    // On the lock screen the panel "expansion" stays at 1.0 while the shade is pulled, so
    // only One UI's drag-down amount shows that a finger is pulling it.
    private static void followDrag(final Class<?> center, final float density, ClassLoader systemUi) throws Exception {
        final Class<?> host = Class.forName(PKG + "CCHost", false, center.getClassLoader());
        XC_MethodHook onDrag = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam m) {
                try {
                    float amount = (Float) m.args[0];
                    if (XposedHelpers.getStaticIntField(host, "barState") != 1) amount = 0f;
                    if (amount == drag) return;
                    if (drag == 0f) XposedBridge.log("CCFix: drag started");
                    drag = amount;
                    XposedHelpers.callStaticMethod(center, "update");
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };
        Class<?> controller = Class.forName(
                "com.android.systemui.statusbar.LockscreenShadeTransitionController", false, systemUi);
        int hooked = 0;
        for (java.lang.reflect.Method method : controller.getDeclaredMethods()) {
            Class<?>[] args = method.getParameterTypes();
            if (method.getName().startsWith("setDragDownAmount") && args.length == 1 && args[0] == float.class) {
                XposedBridge.hookMethod(method, onDrag);
                hooked++;
            }
        }
        XposedBridge.log("CCFix: drag hooks = " + hooked);
        // Fade the Notification Center in with the finger instead of showing it all at once.
        XposedBridge.hookAllMethods(center, "show", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam m) {
                if (drag <= 0f || XposedHelpers.getStaticIntField(host, "barState") != 1) return;
                for (int i = 0; i < m.args.length; i++) {
                    if (m.args[i] instanceof Float) m.args[i] = Math.min(1f, drag / (160f * density));
                }
            }
        });
    }

    // Stops the callers from using an inlined copy of lockScreenUp (LSPosed only).
    private static void deoptimize(Member m) {
        try {
            XposedHelpers.callStaticMethod(XposedBridge.class, "deoptimizeMethod", m);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }
}
