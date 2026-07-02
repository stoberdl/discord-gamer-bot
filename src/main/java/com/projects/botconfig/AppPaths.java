package com.projects.botconfig;

/**
 * Resolves the project root directory.
 *
 * <p>The bot runs on the host via systemd, which sets the {@code PROJECT_DIR} env var to the repo
 * path. Falls back to the process working directory when the env var is unset.
 */
public final class AppPaths {

  /** Project root: {@code PROJECT_DIR} env var, or the process working directory as default. */
  public static final String PROJECT_DIR =
      System.getenv("PROJECT_DIR") != null ? System.getenv("PROJECT_DIR") : System.getProperty("user.dir");

  private AppPaths() {}
}
