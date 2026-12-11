package io.github.origincts;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.Context;
import android.os.PowerManager;
import android.provider.Settings;
import de.robv.android.xposed.XposedHelpers;

/** Guards shared by navigation and power hooks; one accepted physical hold sends one request. */
final class NavigationLaunch {

    static boolean canStart(Context context, ClassLoader loader) {
        if (context == null) return false;
        try {
            KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
            PowerManager power = context.getSystemService(PowerManager.class);
            ActivityManager activity = context.getSystemService(ActivityManager.class);
            if (keyguard == null || keyguard.isKeyguardLocked() || power == null
                    || !power.isInteractive() || activity == null
                    || activity.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE) {
                HookEntry.log("Launch blocked by lock/power/pinning state");
                return false;
            }
            int user = (int) XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityManager", loader), "getCurrentUser");
            int setup = (int) XposedHelpers.callStaticMethod(Settings.Secure.class,
                    "getIntForUser", context.getContentResolver(), "user_setup_complete", 0, user);
            if (setup != 1) {
                HookEntry.log("Launch blocked by incomplete user setup");
                return false;
            }
            return true;
        } catch (Throwable failure) {
            HookEntry.log("Launch readiness check failed: " + failure);
            return false;
        }
    }

    static boolean start(Context context, ClassLoader loader, int entrypoint, Runnable consumeInput) {
        return start(context, loader, entrypoint, null, consumeInput);
    }

    static boolean start(Context context, ClassLoader loader, int entrypoint, Runnable before, Runnable accepted) {
        int action = HookSettings.action(FeatureState.TRIGGER_NAV);
        if (action == FeatureState.ACTION_NONE) return false;
        if (!canStart(context, loader)) return false;
        try {
            Runnable request = prepareAction(loader, action, entrypoint);
            LaunchSequence.run(before, request, accepted,
                    failure -> HookEntry.log("Navigation action accepted; input cleanup failed: " + failure));
            HookEntry.log("Navigation request sent, action=" + action + ", entrypoint=" + entrypoint);
            return true;
        } catch (Throwable failure) {
            HookEntry.log("Navigation action unavailable: " + failure);
            return false;
        }
    }

    private static Runnable prepareAction(ClassLoader loader, int action, int entrypoint) {
        if (action == FeatureState.ACTION_CTS) return NativeLauncher.prepare(loader, entrypoint);
        if (action == FeatureState.ACTION_ASSISTANT) return PowerAssistantHook.prepareGoogleAssistant(loader);
        throw new IllegalStateException("Unsupported navigation action: " + action);
    }
}
