package com.projects.botconfig;


public final class AppPaths {

  
  public static final String PROJECT_DIR =
      System.getenv("PROJECT_DIR") != null ? System.getenv("PROJECT_DIR") : "/app/project";

  private AppPaths() {}
}
