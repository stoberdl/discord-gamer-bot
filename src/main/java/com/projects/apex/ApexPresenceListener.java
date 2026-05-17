package com.projects.apex;

import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.events.user.UserActivityEndEvent;
import net.dv8tion.jda.api.events.user.UserActivityStartEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;


public final class ApexPresenceListener extends ListenerAdapter {
  private static final String APEX = "Apex Legends";

  @Override
  public void onUserActivityStart(@NotNull final UserActivityStartEvent event) {
    if (isApex(event.getNewActivity())) {
      ApexSessionManager.onMemberApexStart(event.getMember());
    }
  }

  @Override
  public void onUserActivityEnd(@NotNull final UserActivityEndEvent event) {
    if (isApex(event.getOldActivity())) {
      ApexSessionManager.onMemberApexStop(event.getMember());
    }
  }

  private static boolean isApex(final Activity activity) {
    return activity != null
        && activity.getName() != null
        && activity.getName().equalsIgnoreCase(APEX);
  }
}
