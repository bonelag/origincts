package io.github.origincts;

final class CallerPolicy {
    static boolean allows(String operation, String[] uidPackages, boolean platformSigned, boolean systemApp) {
        if (!"startContextualSearch".equals(operation) || !platformSigned || !systemApp || uidPackages == null) {
            return false;
        }
        for (String name : uidPackages) if (BridgeContract.SYSTEM_UI.equals(name)) return true;
        return false;
    }

    static boolean allowsInternal(String operation, int callingPid, int myPid, int callingUid, int systemUid) {
        return "startContextualSearch".equals(operation) && callingPid == myPid && callingUid == systemUid;
    }

    static boolean allowsAssistant(String permission, String[] uidPackages, boolean platformSigned, boolean systemApp) {
        if (!"android.permission.ACCESS_VOICE_INTERACTION_SERVICE".equals(permission)
                || !platformSigned || !systemApp || uidPackages == null) {
            return false;
        }
        for (String name : uidPackages) {
            if (BridgeContract.SYSTEM_UI.equals(name) || BridgeContract.VIVO_UPSLIDE.equals(name)) {
                return true;
            }
        }
        return false;
    }

    static boolean allowsInternalAssistant(String permission, int callingPid, int myPid, int callingUid, int systemUid) {
        return "android.permission.ACCESS_VOICE_INTERACTION_SERVICE".equals(permission)
                && callingPid == myPid && callingUid == systemUid;
    }
}
