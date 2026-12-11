package io.github.origincts;

import android.content.ContentResolver;
import android.content.Context;
import android.hardware.input.InputManager;
import android.provider.Settings;
import android.view.ViewGroup;
import android.view.WindowManager;
import java.lang.reflect.Method;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Customizes Google Live Translate overlay opacity without modifying Android's global
 * maximum_obscuring_opacity_for_touch setting:
 * - In Google App, returns the configured opacity for touch-obscuring opacity queries and applies
 *   it to Google's pass-through TYPE_APPLICATION_OVERLAY windows.
 * - In system_server, marks only Google's Live Translate TYPE_APPLICATION_OVERLAY window as a
 *   trusted overlay when opacity exceeds 80%, preserving Android's 80% untrusted-touch protection
 *   for every other application.
 */
final class OverlayOpacityHook {
    static final String SETTING_KEY = "maximum_obscuring_opacity_for_touch";
    private static final int OVERLAY_TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;

    static void installGoogle(ClassLoader loader) {
        XC_MethodHook opacityHook = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!param.hasThrowable() && HookSettings.enabled(FeatureState.TRANSLATE)) {
                    param.setResult(HookSettings.overlayOpacity());
                }
            }
        };
        HookSupport.required(XposedHelpers.findAndHookMethod(
                InputManager.class, "getMaximumObscuringOpacityForTouch", opacityHook));
        try {
            Class<?> inputSettings = XposedHelpers.findClass(
                    "android.hardware.input.InputSettings", InputManager.class.getClassLoader());
            XposedHelpers.findAndHookMethod(inputSettings, "getMaximumObscuringOpacityForTouch",
                    Context.class, opacityHook);
        } catch (Throwable failure) {
            HookEntry.log("InputSettings opacity hook skipped: " + failure);
        }
        XC_MethodHook floatSettingHook = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (SETTING_KEY.equals(param.args[1]) && HookSettings.enabled(FeatureState.TRANSLATE)) {
                    param.setResult(HookSettings.overlayOpacity());
                }
            }
        };
        HookSupport.required(XposedHelpers.findAndHookMethod(
                Settings.Global.class, "getFloat",
                ContentResolver.class, String.class, float.class, floatSettingHook));
        HookSupport.required(XposedHelpers.findAndHookMethod(
                Settings.Global.class, "getFloat",
                ContentResolver.class, String.class, floatSettingHook));
        HookSupport.required(XposedHelpers.findAndHookMethod(
                Settings.Global.class, "getString",
                ContentResolver.class, String.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (SETTING_KEY.equals(param.args[1]) && HookSettings.enabled(FeatureState.TRANSLATE)) {
                            param.setResult(Float.toString(HookSettings.overlayOpacity()));
                        }
                    }
                }));
        installWindowAlphaHook(loader);
        HookEntry.log("Live Translate overlay opacity hook installed in Google App");
    }

    private static void installWindowAlphaHook(ClassLoader loader) {
        try {
            Class<?> wmg = XposedHelpers.findClass("android.view.WindowManagerGlobal", loader);
            XC_MethodHook lpHook = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || !HookSettings.enabled(FeatureState.TRANSLATE)) return;
                    for (Object arg : param.args) {
                        if (arg instanceof WindowManager.LayoutParams lp
                                && lp.type == OVERLAY_TYPE
                                && (lp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
                                && lp.alpha > 0f) {
                            float target = HookSettings.overlayOpacity();
                            if (Math.abs(lp.alpha - target) > 0.001f) {
                                HookEntry.log("Live Translate overlay alpha " + lp.alpha + " -> " + target);
                                lp.alpha = target;
                            }
                            return;
                        }
                    }
                }
            };
            for (Method method : wmg.getDeclaredMethods()) {
                String name = method.getName();
                if (!"addView".equals(name) && !"updateViewLayout".equals(name)) continue;
                for (Class<?> type : method.getParameterTypes()) {
                    if (ViewGroup.LayoutParams.class.isAssignableFrom(type)) {
                        XposedBridge.hookMethod(method, lpHook);
                        break;
                    }
                }
            }
        } catch (Throwable failure) {
            HookEntry.log("WindowManagerGlobal opacity hook skipped: " + failure);
        }
    }

    static void installFramework(ClassLoader loader) {
        try {
            Class<?> windowState = XposedHelpers.findClass("com.android.server.wm.WindowState", loader);
            deoptimizeCallers(windowState, "setInitialSurfaceControlProperties",
                    "updateTrustedOverlay", "prepareSurfaces", "makeSurface",
                    "getInputConfig", "fillInputWindowInfo");
            try {
                Class<?> inputMonitor = XposedHelpers.findClass("com.android.server.wm.InputMonitor", loader);
                deoptimizeCallers(inputMonitor, "populateInputWindowHandle");
            } catch (Throwable failure) {
                HookEntry.log("InputMonitor deoptimize skipped: " + failure);
            }

            XC_MethodHook trustedHook = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || Boolean.TRUE.equals(param.getResult())) return;
                    if (!windowState.isInstance(param.thisObject)) return;
                    if (!HookSettings.enabled(FeatureState.TRANSLATE)) return;
                    if (HookSettings.overlayOpacityPercent() <= FeatureState.DEFAULT_OVERLAY_OPACITY) return;
                    try {
                        if (isGoogleTranslateOverlay(param.thisObject)) {
                            param.setResult(true);
                        }
                    } catch (Throwable failure) {
                        HookEntry.log("Trusted overlay check failed: " + failure);
                    }
                }
            };

            int hooked = hookTrustedOverlayMethods(windowState, trustedHook);
            if (hooked == 0 && windowState.getSuperclass() != null) {
                hooked = hookTrustedOverlayMethods(windowState.getSuperclass(), trustedHook);
            }
            if (hooked > 0) {
                HookEntry.log("Scoped trusted overlay hook installed (" + hooked + " method(s))");
            } else {
                HookEntry.log("Scoped trusted overlay hook: no matching WindowState method found");
            }
        } catch (Throwable failure) {
            HookEntry.log("Scoped trusted overlay hook unavailable: " + failure);
        }
    }

    static void syncTrustedOverlay(Object window) {
        if (window == null || HookSettings.overlayOpacityPercent() <= FeatureState.DEFAULT_OVERLAY_OPACITY) return;
        try {
            Method update = window.getClass().getDeclaredMethod("updateTrustedOverlay");
            update.setAccessible(true);
            update.invoke(window);
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable failure) {
            HookEntry.log("Trusted overlay sync failed: " + failure);
        }
    }

    static boolean isGoogleTranslateOverlay(Object window) {
        if (window == null) return false;
        Object attrs = XposedHelpers.getObjectField(window, "mAttrs");
        if (attrs == null) return false;
        return XposedHelpers.getIntField(attrs, "type") == OVERLAY_TYPE
                && HookEntry.GOOGLE.equals(XposedHelpers.getObjectField(attrs, "packageName"));
    }

    private static int hookTrustedOverlayMethods(Class<?> target, XC_MethodHook hook) {
        int count = 0;
        for (Method method : target.getDeclaredMethods()) {
            String name = method.getName();
            if (("isWindowTrustedOverlay".equals(name) || "isTrustedOverlay".equals(name))
                    && method.getParameterCount() == 0 && method.getReturnType() == boolean.class) {
                HookSupport.required(XposedBridge.hookMethod(method, hook));
                count++;
            }
        }
        return count;
    }

    private static void deoptimizeCallers(Class<?> target, String... names) {
        for (Method method : target.getDeclaredMethods()) {
            for (String name : names) {
                if (name.equals(method.getName())) {
                    try { HookSupport.deoptimize(method); }
                    catch (Throwable failure) {
                        HookEntry.log("Deoptimize skipped for " + target.getSimpleName() + "." + name + ": " + failure);
                    }
                    break;
                }
            }
        }
    }
}
