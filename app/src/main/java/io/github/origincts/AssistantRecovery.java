package io.github.origincts;

import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Self-heals Google's VoiceInteractionService inside system_server when OriginOS kills, freezes,
 * or leaves a stale session on :interactor so Assistant/Gemini launches on the first gesture
 * without requiring the user to toggle the default assistant app manually.
 */
final class AssistantRecovery {
    static final String GOOGLE_VIS_CLASS = "com.google.android.voiceinteraction.GsaVoiceInteractionService";
    static final String GOOGLE_VIS = HookEntry.GOOGLE + "/" + GOOGLE_VIS_CLASS;
    private static final String ROLE_ASSISTANT = "android.app.role.ASSISTANT";
    private static final String EXTRA_TRACK = "origincts.assistant.retryArgs";

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "OriginCTS-assistant-recovery");
        thread.setDaemon(true);
        return thread;
    });
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "OriginCTS-assistant-watchdog");
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicLong SEQUENCE = new AtomicLong();

    private static volatile Method showSessionMethod;
    private static volatile Object lastStub;
    private static volatile Object lastOuter;
    private static volatile Object[] lastRetryArgs;
    private static volatile long lastTriggerMs;
    private static volatile long lastTriggerSeq;
    private static volatile boolean lastRecovered;

    static void install(ClassLoader loader, Class<?> serviceStub) {
        try {
            Method target = null;
            for (Method method : serviceStub.getDeclaredMethods()) {
                if ("showSessionForActiveService".equals(method.getName())) {
                    Class<?>[] types = method.getParameterTypes();
                    if (types.length >= 1 && Bundle.class.equals(types[0])) {
                        target = method;
                        break;
                    }
                }
            }
            if (target == null) {
                HookEntry.log("Assistant recovery: showSessionForActiveService not found");
                return;
            }
            target.setAccessible(true);
            showSessionMethod = target;

            HookSupport.required(XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Bundle args)) return;
                    if (!args.getBoolean(PowerAssistantHook.RECOVER_KEY, false)) return;
                    Object stub = param.thisObject;
                    Object outer = XposedHelpers.getObjectField(stub, "this$0");
                    if (!isAuthorizedCaller(outer)) return;
                    args.remove(PowerAssistantHook.RECOVER_KEY);
                    Object[] retryArgs = copyArgs(param.args, new Bundle(args));
                    long seq = SEQUENCE.incrementAndGet();
                    lastStub = stub;
                    lastOuter = outer;
                    lastRetryArgs = retryArgs;
                    lastTriggerMs = SystemClock.uptimeMillis();
                    lastTriggerSeq = seq;
                    lastRecovered = false;

                    long identity = Binder.clearCallingIdentity();
                    try {
                        if (!isHealthyGoogleImpl(stub, outer)) {
                            lastRecovered = true;
                            HookEntry.log("Assistant recovery: unhealthy Google VoiceInteractionService; rebinding");
                            recoverAndRetryAsync(stub, outer, retryArgs, seq);
                            param.setResult(true);
                            return;
                        }
                    } catch (Throwable failure) {
                        HookEntry.log("Assistant recovery pre-check error: " + failure);
                    } finally {
                        Binder.restoreCallingIdentity(identity);
                    }
                    param.setObjectExtra(EXTRA_TRACK, new TrackState(stub, outer, retryArgs, seq));
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object extra = param.getObjectExtra(EXTRA_TRACK);
                    if (!(extra instanceof TrackState track)) return;
                    if (param.hasThrowable() || !Boolean.TRUE.equals(param.getResult())) {
                        HookEntry.log("Assistant recovery: showSessionForActiveService failed (throwable="
                                + param.getThrowable() + ", result=" + param.getResult() + "); rebinding");
                        lastRecovered = true;
                        param.setResult(true);
                        recoverAndRetryAsync(track.stub, track.outer, track.retryArgs, track.seq);
                    } else {
                        scheduleWatchdog(track);
                    }
                }
            }));

            hookSessionFailureCallback(loader);
            HookEntry.log("Assistant recovery hook installed");
        } catch (Throwable failure) {
            HookEntry.log("Assistant recovery unavailable: " + failure);
        }
    }

    private static void hookSessionFailureCallback(ClassLoader loader) {
        try {
            Class<?> conn = XposedHelpers.findClass(
                    "com.android.server.voiceinteraction.VoiceInteractionSessionConnection", loader);
            for (Method method : conn.getDeclaredMethods()) {
                if ("notifyPendingShowCallbacksFailedLocked".equals(method.getName())) {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            onAsyncSessionFailure();
                        }
                    });
                    return;
                }
            }
        } catch (Throwable failure) {
            HookEntry.log("Assistant session-failure callback hook skipped: " + failure);
        }
    }

    private static void onAsyncSessionFailure() {
        long now = SystemClock.uptimeMillis();
        if (lastRecovered || now - lastTriggerMs > 4000) return;
        Object stub = lastStub;
        Object outer = lastOuter;
        Object[] retryArgs = lastRetryArgs;
        long seq = lastTriggerSeq;
        if (stub == null || outer == null || retryArgs == null) return;
        lastRecovered = true;
        HookEntry.log("Assistant recovery: session show callback failed asynchronously; rebinding");
        recoverAndRetryAsync(stub, outer, retryArgs, seq);
    }

    private static void scheduleWatchdog(TrackState track) {
        WATCHDOG.schedule(() -> {
            if (SEQUENCE.get() != track.seq || lastRecovered) return;
            long identity = Binder.clearCallingIdentity();
            try {
                if (isSessionStuckOrDead(track.stub, track.outer)) {
                    lastRecovered = true;
                    HookEntry.log("Assistant recovery: session stuck/dead after 900ms; rebinding");
                    recoverAndRetryAsync(track.stub, track.outer, track.retryArgs, track.seq);
                }
            } catch (Throwable failure) {
                HookEntry.log("Assistant recovery watchdog error: " + failure);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }, 900, TimeUnit.MILLISECONDS);
    }

    private static void recoverAndRetryAsync(Object stub, Object outer, Object[] retryArgs, long seq) {
        WORKER.execute(() -> {
            if (SEQUENCE.get() != seq) return;
            long identity = Binder.clearCallingIdentity();
            try {
                int user = getCurrentUser(stub);
                forceRebindGoogle(stub, outer, user);
                boolean ready = false;
                for (int i = 0; i < 40; i++) {
                    if (SEQUENCE.get() != seq) return;
                    if (isImplReadyForShow(stub, outer)) {
                        ready = true;
                        break;
                    }
                    try { Thread.sleep(50); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
                }
                boolean accepted = false;
                if (ready && showSessionMethod != null) {
                    try {
                        Object result = showSessionMethod.invoke(stub, retryArgs);
                        accepted = Boolean.TRUE.equals(result);
                    } catch (Throwable failure) {
                        HookEntry.log("Assistant recovery retry invocation failed: " + failure);
                    }
                }
                if (accepted) {
                    HookEntry.log("Assistant recovery: retry session accepted");
                    try { Thread.sleep(900); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
                    if (SEQUENCE.get() == seq && isSessionStuckOrDead(stub, outer)) {
                        HookEntry.log("Assistant recovery: retry session still stuck; launching activity fallback");
                        launchAssistantActivityFallback(outer, user);
                    }
                } else if (SEQUENCE.get() == seq) {
                    HookEntry.log("Assistant recovery: rebind not ready/accepted (ready=" + ready + "); launching fallback");
                    launchAssistantActivityFallback(outer, user);
                }
            } catch (Throwable failure) {
                HookEntry.log("Assistant recovery failed: " + failure);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        });
    }

    private static void forceRebindGoogle(Object stub, Object outer, int user) {
        try {
            Context context = (Context) XposedHelpers.callMethod(outer, "getContext");
            ensureGoogleAssistantConfigured(context, user);
            synchronized (outer) {
                clearTemporarilyDisabled(stub);
                XposedHelpers.callMethod(stub, "switchImplementationIfNeededLocked", true);
            }
            HookEntry.log("Assistant recovery: forced switchImplementationIfNeededLocked(true) for user=" + user);
        } catch (Throwable failure) {
            HookEntry.log("Assistant recovery rebind error: " + failure);
        }
    }

    private static void ensureGoogleAssistantConfigured(Context context, int user) {
        if (context == null) return;
        try {
            PackageManager pm = context.getPackageManager();
            pm.getServiceInfo(new ComponentName(HookEntry.GOOGLE, GOOGLE_VIS_CLASS), 0);
        } catch (Throwable missing) {
            return;
        }
        try {
            ContentResolver cr = context.getContentResolver();
            String curVis = (String) XposedHelpers.callStaticMethod(Settings.Secure.class,
                    "getStringForUser", cr, "voice_interaction_service", user);
            if (!GOOGLE_VIS.equals(curVis)) {
                XposedHelpers.callStaticMethod(Settings.Secure.class,
                        "putStringForUser", cr, "voice_interaction_service", GOOGLE_VIS, user);
            }
            String curAssist = (String) XposedHelpers.callStaticMethod(Settings.Secure.class,
                    "getStringForUser", cr, "assistant", user);
            if (!GOOGLE_VIS.equals(curAssist)) {
                XposedHelpers.callStaticMethod(Settings.Secure.class,
                        "putStringForUser", cr, "assistant", GOOGLE_VIS, user);
            }
        } catch (Throwable failure) {
            HookEntry.log("Assistant secure settings restore skipped: " + failure);
        }
        try {
            RoleManager rm = context.getSystemService(RoleManager.class);
            if (rm != null) {
                UserHandle handle = userHandleOf(user);
                @SuppressWarnings("unchecked")
                List<String> holders = (List<String>) XposedHelpers.callMethod(
                        rm, "getRoleHoldersAsUser", ROLE_ASSISTANT, handle);
                if (holders == null || !holders.contains(HookEntry.GOOGLE)) {
                    Consumer<Boolean> cb = ok -> HookEntry.log("Assistant role restore result=" + ok);
                    XposedHelpers.callMethod(rm, "addRoleHolderAsUser",
                            ROLE_ASSISTANT, HookEntry.GOOGLE, 0, handle, WORKER, cb);
                }
            }
        } catch (Throwable failure) {
            HookEntry.log("Assistant role restore skipped: " + failure);
        }
    }

    private static void launchAssistantActivityFallback(Object outer, int user) {
        try {
            Context context = (Context) XposedHelpers.callMethod(outer, "getContext");
            if (context == null) return;
            UserHandle handle = userHandleOf(user);
            for (String action : new String[]{Intent.ACTION_VOICE_COMMAND, Intent.ACTION_ASSIST}) {
                try {
                    Intent intent = new Intent(action)
                            .setPackage(HookEntry.GOOGLE)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    XposedHelpers.callMethod(context, "startActivityAsUser", intent, handle);
                    HookEntry.log("Assistant recovery: launched fallback " + action);
                    return;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable failure) {
            HookEntry.log("Assistant recovery activity fallback failed: " + failure);
        }
    }

    private static boolean isHealthyGoogleImpl(Object stub, Object outer) {
        synchronized (outer) {
            clearTemporarilyDisabled(stub);
            Object impl = XposedHelpers.getObjectField(stub, "mImpl");
            if (impl == null) return false;
            ComponentName comp = (ComponentName) XposedHelpers.getObjectField(impl, "mComponent");
            if (comp == null || !HookEntry.GOOGLE.equals(comp.getPackageName())) return false;
            if (!XposedHelpers.getBooleanField(impl, "mBound")) return false;
            Object service = XposedHelpers.getObjectField(impl, "mService");
            if (!isBinderAlive(service)) return false;
            Object session = XposedHelpers.getObjectField(impl, "mActiveSession");
            return session == null || !isBrokenSession(session);
        }
    }

    private static boolean isImplReadyForShow(Object stub, Object outer) {
        synchronized (outer) {
            Object impl = XposedHelpers.getObjectField(stub, "mImpl");
            if (impl == null) return false;
            ComponentName comp = (ComponentName) XposedHelpers.getObjectField(impl, "mComponent");
            if (comp == null || !HookEntry.GOOGLE.equals(comp.getPackageName())) return false;
            if (!XposedHelpers.getBooleanField(impl, "mBound")) return false;
            return isBinderAlive(XposedHelpers.getObjectField(impl, "mService"));
        }
    }

    private static boolean isSessionStuckOrDead(Object stub, Object outer) {
        synchronized (outer) {
            Object impl = XposedHelpers.getObjectField(stub, "mImpl");
            if (impl == null) return true;
            if (!XposedHelpers.getBooleanField(impl, "mBound")) return true;
            if (!isBinderAlive(XposedHelpers.getObjectField(impl, "mService"))) return true;
            Object session = XposedHelpers.getObjectField(impl, "mActiveSession");
            if (session == null) return false;
            boolean shown = XposedHelpers.getBooleanField(session, "mShown");
            if (!shown) return false;
            boolean bound = XposedHelpers.getBooleanField(session, "mBound");
            Object remoteSession = XposedHelpers.getObjectField(session, "mSession");
            return !bound || !isBinderAlive(remoteSession);
        }
    }

    private static boolean isBrokenSession(Object session) {
        try {
            boolean bound = XposedHelpers.getBooleanField(session, "mBound");
            boolean shown = XposedHelpers.getBooleanField(session, "mShown");
            Object remoteService = XposedHelpers.getObjectField(session, "mService");
            Object remoteSession = XposedHelpers.getObjectField(session, "mSession");
            if (remoteService != null && !isBinderAlive(remoteService)) return true;
            if (remoteSession != null && !isBinderAlive(remoteSession)) return true;
            return !bound && !shown;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isBinderAlive(Object iface) {
        if (!(iface instanceof IInterface)) return false;
        IBinder binder = ((IInterface) iface).asBinder();
        return binder != null && binder.isBinderAlive() && binder.pingBinder();
    }

    private static void clearTemporarilyDisabled(Object stub) {
        try {
            if (XposedHelpers.getBooleanField(stub, "mTemporarilyDisabled")) {
                XposedHelpers.setBooleanField(stub, "mTemporarilyDisabled", false);
                HookEntry.log("Assistant recovery: cleared mTemporarilyDisabled");
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isAuthorizedCaller(Object outer) {
        String perm = "android.permission.ACCESS_VOICE_INTERACTION_SERVICE";
        if (CallerPolicy.allowsInternalAssistant(perm, Binder.getCallingPid(),
                Process.myPid(), Binder.getCallingUid(), Process.SYSTEM_UID)) {
            return true;
        }
        try {
            Context context = (Context) XposedHelpers.callMethod(outer, "getContext");
            if (context == null) return false;
            if (context.checkCallingPermission(perm) == PackageManager.PERMISSION_GRANTED) return true;
            PackageManager pm = context.getPackageManager();
            String[] packages = pm.getPackagesForUid(Binder.getCallingUid());
            if (!CallerPolicy.allowsAssistant(perm, packages, true, true)) return false;
            for (String pkg : packages) {
                if (!BridgeContract.SYSTEM_UI.equals(pkg)
                        && !BridgeContract.VIVO_UPSLIDE.equals(pkg)) continue;
                boolean signed = pm.checkSignatures("android", pkg) == PackageManager.SIGNATURE_MATCH;
                boolean system = (pm.getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                if (signed && system) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static UserHandle userHandleOf(int user) {
        return (UserHandle) XposedHelpers.callStaticMethod(UserHandle.class, "of", user);
    }

    private static int getCurrentUser(Object stub) {
        try {
            int user = XposedHelpers.getIntField(stub, "mCurUser");
            if (user >= 0) return user;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static Object[] copyArgs(Object[] original, Bundle cleanArgs) {
        Object[] copy = original.clone();
        copy[0] = cleanArgs;
        return copy;
    }

    private static final class TrackState {
        final Object stub, outer;
        final Object[] retryArgs;
        final long seq;
        TrackState(Object stub, Object outer, Object[] retryArgs, long seq) {
            this.stub = stub; this.outer = outer; this.retryArgs = retryArgs; this.seq = seq;
        }
    }
}
