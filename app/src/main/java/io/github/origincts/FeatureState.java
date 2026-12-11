package io.github.origincts;

/** Persist only public feature flags, trigger actions, and overlay opacity. Unknown bits can never enable a feature. */
final class FeatureState {
    static final int MASTER = 1, TRANSLATE = 8, VOICE = 16;
    static final int ACTION_NONE = 0, ACTION_CTS = 1, ACTION_ASSISTANT = 2;
    static final int TRIGGER_NAV = 0, TRIGGER_POWER = 1;
    static final int MIN_OVERLAY_OPACITY = 10, MAX_OVERLAY_OPACITY = 100, DEFAULT_OVERLAY_OPACITY = 80;

    private static final int LEGACY_CTS = 2, LEGACY_GEMINI = 4;
    private static final int NAV_SHIFT = 5, NAV_MASK = 0x3 << NAV_SHIFT;
    private static final int POWER_SHIFT = 7, POWER_MASK = 0x3 << POWER_SHIFT;
    private static final int CONFIGURED = 1 << 9;
    private static final int OPACITY_SHIFT = 10, OPACITY_MASK = 0x7F << OPACITY_SHIFT;
    private static final int OPACITY_CONFIGURED = 1 << 17;
    private static final int FEATURE_MASK = MASTER | TRANSLATE | VOICE;

    static final int DEFAULT = FEATURE_MASK | CONFIGURED | OPACITY_CONFIGURED
            | (ACTION_CTS << NAV_SHIFT) | (ACTION_ASSISTANT << POWER_SHIFT)
            | (DEFAULT_OVERLAY_OPACITY << OPACITY_SHIFT);

    static int sanitize(int raw) {
        int nav, power;
        if ((raw & CONFIGURED) == 0) {
            nav = (raw & LEGACY_CTS) != 0 ? ACTION_CTS : ACTION_NONE;
            power = (raw & LEGACY_GEMINI) != 0 ? ACTION_ASSISTANT : ACTION_NONE;
        } else {
            nav = normalizeAction((raw & NAV_MASK) >>> NAV_SHIFT);
            power = normalizeAction((raw & POWER_MASK) >>> POWER_SHIFT);
        }
        int opacity = (raw & OPACITY_CONFIGURED) == 0
                ? DEFAULT_OVERLAY_OPACITY
                : clampOpacity((raw & OPACITY_MASK) >>> OPACITY_SHIFT);
        return (raw & FEATURE_MASK) | CONFIGURED | OPACITY_CONFIGURED
                | (nav << NAV_SHIFT) | (power << POWER_SHIFT)
                | (opacity << OPACITY_SHIFT);
    }

    static boolean enabled(int state, int feature) {
        int clean = sanitize(state);
        if ((clean & MASTER) == 0 || feature == 0 || (feature & ~FEATURE_MASK) != 0) return false;
        return (clean & feature) == feature;
    }

    static int set(int state, int feature, boolean enabled) {
        int clean = sanitize(state);
        int valid = feature & FEATURE_MASK;
        if (valid == 0) return clean;
        return enabled ? (clean | valid) : (clean & ~valid);
    }

    static int configuredAction(int state, int trigger) {
        int clean = sanitize(state);
        if (trigger == TRIGGER_NAV) return (clean & NAV_MASK) >>> NAV_SHIFT;
        if (trigger == TRIGGER_POWER) return (clean & POWER_MASK) >>> POWER_SHIFT;
        return ACTION_NONE;
    }

    static int triggerAction(int state, int trigger) {
        int clean = sanitize(state);
        if ((clean & MASTER) == 0) return ACTION_NONE;
        return configuredAction(clean, trigger);
    }

    static int setTriggerAction(int state, int trigger, int action) {
        int clean = sanitize(state);
        if (!isValidAction(action)) return clean;
        if (trigger == TRIGGER_NAV) return (clean & ~NAV_MASK) | (action << NAV_SHIFT);
        if (trigger == TRIGGER_POWER) return (clean & ~POWER_MASK) | (action << POWER_SHIFT);
        return clean;
    }

    static int configuredOverlayOpacity(int state) {
        return (sanitize(state) & OPACITY_MASK) >>> OPACITY_SHIFT;
    }

    static int overlayOpacityPercent(int state) {
        int clean = sanitize(state);
        if (!enabled(clean, TRANSLATE)) return DEFAULT_OVERLAY_OPACITY;
        return (clean & OPACITY_MASK) >>> OPACITY_SHIFT;
    }

    static float overlayOpacity(int state) {
        return overlayOpacityPercent(state) / 100f;
    }

    static int setOverlayOpacity(int state, int percent) {
        int clean = sanitize(state);
        int clamped = clampOpacity(percent);
        return (clean & ~OPACITY_MASK) | OPACITY_CONFIGURED | (clamped << OPACITY_SHIFT);
    }

    private static boolean isValidAction(int action) {
        return action == ACTION_NONE || action == ACTION_CTS || action == ACTION_ASSISTANT;
    }

    private static int normalizeAction(int action) {
        return isValidAction(action) ? action : ACTION_NONE;
    }

    private static int clampOpacity(int percent) {
        if (percent < MIN_OVERLAY_OPACITY) return MIN_OVERLAY_OPACITY;
        if (percent > MAX_OVERLAY_OPACITY) return MAX_OVERLAY_OPACITY;
        return percent;
    }
}
