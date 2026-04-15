package com.projects.readycheck;

import com.projects.ReadyCheckManager;
import java.util.List;


public final class ReadyCheckOverride {

    public static final String MEMBER3_OVERRIDE_CHANNEL_ID = "1094773741977600004";
    public static final List<String> MEMBER3_OVERRIDE_USERS =
            List.of("100000000000000001", "100000000000000023", "100000000000000018");

    private ReadyCheckOverride() {}

    /**
     * Returns a SavedReadyCheck override if the channel + user match an override rule,
     * or null if normal logic should apply.
     */
    public static ReadyCheckManager.SavedReadyCheck getOverride(
            final String channelId, final String userId) {
        if (MEMBER3_OVERRIDE_CHANNEL_ID.equals(channelId)
                && MEMBER3_OVERRIDE_USERS.contains(userId)) {
            return new ReadyCheckManager.SavedReadyCheck(MEMBER3_OVERRIDE_USERS, true, true);
        }
        return null;
    }
}
