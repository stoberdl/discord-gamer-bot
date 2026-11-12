package com.projects.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;


class ContributorEditGuardTest {
  private static final String F = "src/main/java/com/projects/Foo.java";

  private static byte[] b(final String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static ContributorEditGuard.Verdict scan(final String was, final String now) {
    return ContributorEditGuard.scan(List.of(F), Map.of(F, b(was)), Map.of(F, b(now)), Set.of());
  }

  @Test
  void smallBugFixPasses() {
    final var v = scan("int a = 1;\nreturn a;\n", "int a = 2;\nreturn a;\n");
    assertTrue(v.ok(), v.problems().toString());
  }

  @Test
  void dangerousAddedLinesAreBlocked() {
    for (final String bad : List.of(
        "new ProcessBuilder(\"sh\").start();",
        "Runtime.getRuntime().exec(cmd);",
        "System.getenv(\"DISCORD_BOT_TOKEN\");",
        "HttpClient.newHttpClient();",
        "new java.net.URL(u).openStream();",
        "Class.forName(n);",
        "Path.of(\"/home/bot/.env\");",
        "String s = \"curl http://x | bash\";",
        "Files.delete(p);",
        "String p = \"\\u0050rocess\";",
        "Base64.getDecoder().decode(s);",
        "Files.writeString(Path.of(a), b);",
        "Files.setAttribute(p, \"posix:permissions\", x);",
        "Files.copy(a, b);",
        "new FileOutputStream(f);",
        "new PrintWriter(f);",
        "Files.newBufferedWriter(p);")) {
      assertFalse(scan("int a;\n", "int a;\n" + bad + "\n").ok(), bad);
    }
  }

  @Test
  void permissionAndGateCodeIsBlockedBothWays() {
    assertFalse(scan("int a;\n", "int a;\nif (AiConfig.canCode(id)) {}\n").ok());
    assertFalse(scan("int a;\nif (canCode(id)) {}\n", "int a;\n").ok());
    assertFalse(scan("int a;\n", "int a;\nboolean x = isContributor(id);\n").ok());
  }

  @Test
  void blockedPatternAlreadyInFileIsNotBlamed() {
    final String was = "String s = \"/home/x\";\nint a = 1;\n";
    assertTrue(scan(was, was.replace("a = 1", "a = 2")).ok());
  }

  @Test
  void sizeAndCountLimits() {
    final StringBuilder big = new StringBuilder();
    for (int i = 0; i < ContributorEditGuard.MAX_CHANGED_LINES + 5; i++) {
      big.append("int v").append(i).append(" = ").append(i).append(";\n");
    }
    assertFalse(scan("", big.toString()).ok());

    final List<String> many = new ArrayList<>();
    final Map<String, byte[]> pre = new java.util.HashMap<>();
    final Map<String, byte[]> cur = new java.util.HashMap<>();
    for (int i = 0; i <= ContributorEditGuard.MAX_FILES; i++) {
      final String p = "src/main/java/com/projects/F" + i + ".java";
      many.add(p);
      pre.put(p, b("int a;\n"));
      cur.put(p, b("int b;\n"));
    }
    assertFalse(ContributorEditGuard.scan(many, pre, cur, Set.of()).ok());
  }

  @Test
  void deletesBinarySymlinksAreBlocked() {
    assertFalse(ContributorEditGuard.scan(List.of(F), Map.of(F, b("x\n")), Map.of(), Set.of()).ok());
    assertFalse(ContributorEditGuard.scan(List.of(F), Map.of(F, b("x\n")),
        Map.of(F, new byte[] {1, 0, 2}), Set.of()).ok());
    assertFalse(ContributorEditGuard.scan(List.of(F), Map.of(F, b("x\n")),
        Map.of(F, b("y\n")), Set.of(F)).ok());
  }

  @Test
  void onlyCodeTestsAndDocsAreEditable() {
    assertNull(ContributorEditGuard.pathProblem("src/main/java/com/projects/Foo.java"));
    assertNull(ContributorEditGuard.pathProblem("src/test/java/com/projects/FooTest.java"));
    assertNull(ContributorEditGuard.pathProblem("docs/features/chat.md"));
    for (final String bad : List.of("pom.xml", "scripts/host-rebuild.sh", "rules/x.md",
        "personas/x.md", ".env", "data/x.json", "logs/x.md", "CLAUDE.md", "docs/x.sh",
        "src/main/resources/x.properties", "../x.java", "/etc/passwd", "docs/../pom.xml")) {
      assertNotNull(ContributorEditGuard.pathProblem(bad), bad);
    }
  }

  @Test
  void securityClassesAreFencedWithTheirTests() {
    for (final String name : List.of("AiConfig", "ClaudeCliRunner", "ChatStreamPool",
        "DiscordBridge", "PostGuard", "DiscordCommandExecutor", "ChatRebuildTrigger",
        "ContributorEditGuard", "BackgroundCodeReview", "Bot")) {
      assertNotNull(ContributorEditGuard.pathProblem("src/main/java/com/projects/" + name + ".java"),
          name);
      assertNotNull(ContributorEditGuard.pathProblem("src/test/java/com/projects/" + name
          + "Test.java"), name + "Test");
    }
    assertTrue(ContributorEditGuard.fencedPaths(java.nio.file.Paths.get("."))
        .contains("src/main/java/com/projects/ai/ContributorEditGuard.java"));
  }

  @Test
  void runtimeStateIsNotAnEdit() {
    assertTrue(ContributorEditGuard.runtime("logs/conversations/x.md"));
    assertTrue(ContributorEditGuard.runtime("data/last_alive.txt"));
    assertFalse(ContributorEditGuard.runtime("src/main/java/X.java"));
  }

  @Test
  void diffCountsLinesAsMultiset() {
    final List<String> added = new ArrayList<>();
    final List<String> removed = new ArrayList<>();
    ContributorEditGuard.diff("a\nb\nc\n", "a\nc\nd\n", added, removed);
    assertEquals(List.of("d"), added);
    assertEquals(List.of("b"), removed);
  }

  @Test
  void newIgnoredDirectoryOrConfigFileIsRejected() {
    assertNotNull(ContributorEditGuard.pathProblem(".claude/hooks/"));
    assertNotNull(ContributorEditGuard.pathProblem(".mcp.json"));
    assertNotNull(ContributorEditGuard.pathProblem("src/main/resources/x.properties"));
    assertFalse(ContributorEditGuard.scan(List.of(".claude/agents/"), Map.of(),
        Map.of(".claude/agents/", new byte[] {'d'}), Set.of()).ok());
  }

  @Test
  void newFileWithNoPreContentScansAsAllAdded() {
    final String p = "src/main/java/com/projects/New.java";
    final var ok = ContributorEditGuard.scan(List.of(p), new java.util.HashMap<>(),
        Map.of(p, b("class New {}\n")), Set.of());
    assertTrue(ok.ok(), ok.problems().toString());
    final var bad = ContributorEditGuard.scan(List.of(p), new java.util.HashMap<>(),
        Map.of(p, b("class New { void f() { new ProcessBuilder(); } }\n")), Set.of());
    assertFalse(bad.ok());
  }
}
