package com.projects.ai;

/** Exposes package-private DiscordCommandExecutor helpers to tests in other packages. */
public final class DiscordCommandExecutorTestHook {
  private DiscordCommandExecutorTestHook() {}

  public static boolean isFailure(final String resultText) {
    return DiscordCommandExecutor.isFailureResult(resultText);
  }
}
