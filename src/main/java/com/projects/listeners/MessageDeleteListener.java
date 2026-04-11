package com.projects.listeners;

import com.projects.ReadyCheckManager;
import net.dv8tion.jda.api.events.message.MessageDeleteEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class MessageDeleteListener extends ListenerAdapter {
  private static final Logger logger = LoggerFactory.getLogger(MessageDeleteListener.class);

  @Override
  public void onMessageDelete(final MessageDeleteEvent event) {
    final String messageId = event.getMessageId();
    ReadyCheckManager.removeReadyCheckByMessageId(messageId);
  }
}
