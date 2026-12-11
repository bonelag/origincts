package io.github.origincts;

import org.junit.Test;
import static org.junit.Assert.*;

public class CallerPolicyTest {
    @Test public void onlyPlatformSystemUiCanStart() {
        String[] ui = {"com.android.systemui"};
        assertTrue(CallerPolicy.allows("startContextualSearch", ui, true, true));
        assertFalse(CallerPolicy.allows("getContextualSearchState", ui, true, true));
        assertFalse(CallerPolicy.allows("startContextualSearch", null, true, true));
        assertFalse(CallerPolicy.allows("startContextualSearch", new String[]{"io.github.origincts"}, true, true));
        assertFalse(CallerPolicy.allows("startContextualSearch", ui, false, true));
        assertFalse(CallerPolicy.allows("startContextualSearch", ui, true, false));
    }
    @Test public void internalSystemServerCallAllowedOnlyInSameProcess() {
        assertTrue(CallerPolicy.allowsInternal("startContextualSearch", 1000, 1000, 1000, 1000));
        assertFalse(CallerPolicy.allowsInternal("startContextualSearch", 2000, 1000, 1000, 1000));
        assertFalse(CallerPolicy.allowsInternal("startContextualSearch", 1000, 1000, 10123, 1000));
        assertFalse(CallerPolicy.allowsInternal("getContextualSearchState", 1000, 1000, 1000, 1000));
    }
    @Test public void assistantAccessAllowedOnlyForPlatformSystemPackagesOrInternalServer() {
        String perm = "android.permission.ACCESS_VOICE_INTERACTION_SERVICE";
        assertTrue(CallerPolicy.allowsAssistant(perm, new String[]{"com.android.systemui"}, true, true));
        assertTrue(CallerPolicy.allowsAssistant(perm, new String[]{"com.vivo.upslide"}, true, true));
        assertFalse(CallerPolicy.allowsAssistant(perm, new String[]{"io.github.origincts"}, true, true));
        assertFalse(CallerPolicy.allowsAssistant(perm, new String[]{"com.vivo.upslide"}, false, true));
        assertFalse(CallerPolicy.allowsAssistant(perm, new String[]{"com.vivo.upslide"}, true, false));
        assertFalse(CallerPolicy.allowsAssistant("android.permission.MANAGE_VOICE_KEYPHRASES",
                new String[]{"com.vivo.upslide"}, true, true));
        assertTrue(CallerPolicy.allowsInternalAssistant(perm, 1000, 1000, 1000, 1000));
        assertFalse(CallerPolicy.allowsInternalAssistant(perm, 2000, 1000, 1000, 1000));
    }
    @Test public void permissionOwnerAndProtectionMustMatch() {
        assertTrue(BridgeContract.trustedPermission("io.github.origincts", 2, 0));
        assertFalse(BridgeContract.trustedPermission("other.app", 2, 0));
        assertFalse(BridgeContract.trustedPermission("io.github.origincts", 0, 0));
        assertFalse(BridgeContract.trustedPermission("io.github.origincts", 18, 0));
        assertFalse(BridgeContract.trustedPermission("io.github.origincts", 2, -1));
    }
}
