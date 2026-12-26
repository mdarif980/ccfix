package com.ccfix;

import android.view.View;
import android.view.ViewGroup;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Member;

public class Hook implements IXposedHookLoadPackage {
    private static final String PKG = "dev.flexy.controlcenter.";
    private static volatile boolean done;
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
                    diagnose(c, ((View) m.args[0]).getContext().getClassLoader());
                    XposedBridge.log("CCFix: installed");
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });
    }

    private static void install(Class<?> center) throws Exception {
        final Class<?> host = Class.forName(PKG + "CCHost", false, center.getClassLoader());
        final Class<?> panel = Class.forName(PKG + "ControlCenter", false, center.getClassLoader());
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
                if (state == 2 || (state == 1 && dragging(panel))) m.setResult(false);
            }
        });
    }

    // Diagnostic build: writes the values to the LSPosed log whenever they change.
    private static String last = "";

    private static void diagnose(Class<?> center, ClassLoader systemUi) throws Exception {
        ClassLoader cl = center.getClassLoader();
        final Class<?> host = Class.forName(PKG + "CCHost", false, cl);
        final Class<?> panel = Class.forName(PKG + "ControlCenter", false, cl);
        XC_MethodHook log = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam m) {
                try {
                    float e = XposedHelpers.getStaticFloatField(panel, "expansion");
                    String now = "state=" + XposedHelpers.getStaticIntField(host, "barState")
                            + " split=" + XposedHelpers.getStaticIntField(panel, "splitState")
                            + " exp=" + Math.round(e * 10) / 10f
                            + " track=" + XposedHelpers.getStaticBooleanField(panel, "tracking");
                    if (m.method.getName().toLowerCase().contains("drag")) now += " via " + m.method.getName();
                    if (!now.equals(last)) {
                        last = now;
                        XposedBridge.log("CCFix " + now);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };
        XposedBridge.hookAllMethods(center, "update", log);
        XposedBridge.hookAllMethods(panel, "onExpansion", log);
        XposedBridge.hookAllMethods(panel, "onSplitState", log);
        try {
            Class<?> drag = Class.forName(
                    "com.android.systemui.statusbar.LockscreenShadeTransitionController", false, systemUi);
            for (java.lang.reflect.Method method : drag.getDeclaredMethods()) {
                if (method.getName().toLowerCase().contains("dragdownamount")) XposedBridge.hookMethod(method, log);
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    // True while the shade is being pulled down, before the state has changed to 2.
    // A lock screen at rest is neither tracked by a finger nor partly expanded.
    private static boolean dragging(Class<?> panel) {
        try {
            float e = XposedHelpers.getStaticFloatField(panel, "expansion");
            return e > 0f && (e < 0.99f || XposedHelpers.getStaticBooleanField(panel, "tracking"));
        } catch (Throwable t) {
            XposedBridge.log(t);
            return false;
        }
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
