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
