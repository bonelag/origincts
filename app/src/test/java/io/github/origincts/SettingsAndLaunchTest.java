package io.github.origincts;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class SettingsAndLaunchTest {
    @Test public void masterDisableKeepsIndividualChoicesForReenable() {
        int state = FeatureState.setTriggerAction(FeatureState.DEFAULT, FeatureState.TRIGGER_POWER, FeatureState.ACTION_NONE);
        state = FeatureState.set(state, FeatureState.MASTER, false);
        assertEquals(FeatureState.ACTION_NONE, FeatureState.triggerAction(state, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_NONE, FeatureState.triggerAction(state, FeatureState.TRIGGER_POWER));
        assertFalse(FeatureState.enabled(state, FeatureState.TRANSLATE));
        assertFalse(FeatureState.enabled(state, FeatureState.VOICE));
        assertEquals(FeatureState.ACTION_CTS, FeatureState.configuredAction(state, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_NONE, FeatureState.configuredAction(state, FeatureState.TRIGGER_POWER));
        state = FeatureState.set(state, FeatureState.MASTER, true);
        assertEquals(FeatureState.ACTION_CTS, FeatureState.triggerAction(state, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_NONE, FeatureState.triggerAction(state, FeatureState.TRIGGER_POWER));
        assertTrue(FeatureState.enabled(state, FeatureState.TRANSLATE));
        assertTrue(FeatureState.enabled(state, FeatureState.VOICE));
        assertEquals(FeatureState.DEFAULT, FeatureState.set(FeatureState.DEFAULT, 1 << 20, true));
        assertFalse(FeatureState.enabled(FeatureState.DEFAULT, 1 << 20));
    }
    @Test public void triggersAllowIndependentAndDuplicateActions() {
        int state = FeatureState.setTriggerAction(FeatureState.DEFAULT, FeatureState.TRIGGER_POWER, FeatureState.ACTION_CTS);
        assertEquals(FeatureState.ACTION_CTS, FeatureState.triggerAction(state, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_CTS, FeatureState.triggerAction(state, FeatureState.TRIGGER_POWER));

        state = FeatureState.setTriggerAction(state, FeatureState.TRIGGER_NAV, FeatureState.ACTION_ASSISTANT);
        assertEquals(FeatureState.ACTION_ASSISTANT, FeatureState.triggerAction(state, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_CTS, FeatureState.triggerAction(state, FeatureState.TRIGGER_POWER));

        state = FeatureState.setTriggerAction(state, FeatureState.TRIGGER_POWER, FeatureState.ACTION_ASSISTANT);
        assertEquals(FeatureState.ACTION_ASSISTANT, FeatureState.triggerAction(state, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_ASSISTANT, FeatureState.triggerAction(state, FeatureState.TRIGGER_POWER));

        assertEquals(state, FeatureState.setTriggerAction(state, FeatureState.TRIGGER_NAV, 3));
        assertEquals(FeatureState.ACTION_NONE, FeatureState.triggerAction((1 << 9) | FeatureState.MASTER | (3 << 5), FeatureState.TRIGGER_NAV));
    }
    @Test public void legacyFeatureBitmaskMigratesCleanly() {
        assertEquals(FeatureState.DEFAULT, FeatureState.sanitize(31));
        int navOnly = FeatureState.sanitize(1 | 2 | 8);
        assertEquals(FeatureState.ACTION_CTS, FeatureState.triggerAction(navOnly, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_NONE, FeatureState.triggerAction(navOnly, FeatureState.TRIGGER_POWER));
        assertTrue(FeatureState.enabled(navOnly, FeatureState.TRANSLATE));
        assertFalse(FeatureState.enabled(navOnly, FeatureState.VOICE));
        int disabled = FeatureState.sanitize(0);
        assertFalse(FeatureState.enabled(disabled, FeatureState.MASTER));
        assertEquals(FeatureState.ACTION_NONE, FeatureState.configuredAction(disabled, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_NONE, FeatureState.configuredAction(disabled, FeatureState.TRIGGER_POWER));
        assertEquals(FeatureState.DEFAULT_OVERLAY_OPACITY, FeatureState.configuredOverlayOpacity(disabled));
    }
    @Test public void overlayOpacityPersistsClampsAndHonorsTranslateToggle() {
        assertEquals(80, FeatureState.overlayOpacityPercent(FeatureState.DEFAULT));
        assertEquals(0.8f, FeatureState.overlayOpacity(FeatureState.DEFAULT), 0.0001f);

        int full = FeatureState.setOverlayOpacity(FeatureState.DEFAULT, 100);
        assertEquals(100, FeatureState.overlayOpacityPercent(full));
        assertEquals(1.0f, FeatureState.overlayOpacity(full), 0.0001f);
        assertEquals(FeatureState.ACTION_CTS, FeatureState.triggerAction(full, FeatureState.TRIGGER_NAV));
        assertEquals(FeatureState.ACTION_ASSISTANT, FeatureState.triggerAction(full, FeatureState.TRIGGER_POWER));

        int translateOff = FeatureState.set(full, FeatureState.TRANSLATE, false);
        assertEquals(100, FeatureState.configuredOverlayOpacity(translateOff));
        assertEquals(80, FeatureState.overlayOpacityPercent(translateOff));
        int translateOn = FeatureState.set(translateOff, FeatureState.TRANSLATE, true);
        assertEquals(100, FeatureState.overlayOpacityPercent(translateOn));

        int masterOff = FeatureState.set(full, FeatureState.MASTER, false);
        assertEquals(100, FeatureState.configuredOverlayOpacity(masterOff));
        assertEquals(80, FeatureState.overlayOpacityPercent(masterOff));

        assertEquals(FeatureState.MIN_OVERLAY_OPACITY,
                FeatureState.configuredOverlayOpacity(FeatureState.setOverlayOpacity(FeatureState.DEFAULT, 0)));
        assertEquals(FeatureState.MAX_OVERLAY_OPACITY,
                FeatureState.configuredOverlayOpacity(FeatureState.setOverlayOpacity(FeatureState.DEFAULT, 150)));

        // Unconfigured opacity bit on previously saved trigger-configured state defaults to 80%.
        int previousFormat = FeatureState.MASTER | FeatureState.TRANSLATE | (1 << 9) | (FeatureState.ACTION_CTS << 5);
        assertEquals(80, FeatureState.overlayOpacityPercent(previousFormat));
        // Corrupted out-of-range raw bits are clamped during sanitize.
        int corrupted = previousFormat | (1 << 17) | (127 << 10);
        assertEquals(100, FeatureState.overlayOpacityPercent(corrupted));
    }
    @Test public void failedRequestDoesNotConsumeHome() {
        List<String> events = new ArrayList<>();
        try {
            LaunchSequence.run(null, () -> { throw new IllegalStateException("service unavailable"); },
                    () -> events.add("consume"), failure -> events.add("cleanup error"));
            fail("Request failure must propagate to native fallback");
        } catch (IllegalStateException expected) { assertTrue(events.isEmpty()); }
    }
    @Test public void launcherCancellationPrecedesRequestAndHomeConsumptionFollowsIt() {
        List<String> events = new ArrayList<>();
        LaunchSequence.run(() -> events.add("cancel launcher"), () -> events.add("CTS"),
                () -> events.add("consume"), failure -> fail("Unexpected failure"));
        assertEquals(List.of("cancel launcher", "CTS", "consume"), events);
    }
    @Test public void cleanupFailureDoesNotReplayNativeGestureAfterSuccessfulLaunch() {
        List<String> events = new ArrayList<>();
        LaunchSequence.run(null, () -> events.add("CTS"), () -> { throw new IllegalStateException(); },
                failure -> events.add("reported"));
        assertEquals(List.of("CTS", "reported"), events);
    }
    @Test public void preparationFailureNeverStartsCtsOrConsumesHome() {
        List<String> events = new ArrayList<>();
        try {
            LaunchSequence.run(() -> { throw new IllegalStateException(); }, () -> events.add("CTS"),
                    () -> events.add("consume"), failure -> fail("Unexpected failure"));
            fail("Preparation failure must propagate");
        } catch (IllegalStateException expected) { assertTrue(events.isEmpty()); }
    }
}
