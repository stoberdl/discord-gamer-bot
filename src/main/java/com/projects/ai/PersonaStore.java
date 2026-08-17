package com.projects.ai;

import com.projects.botconfig.AppPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class PersonaStore {
  private static final Logger logger = LoggerFactory.getLogger(PersonaStore.class);

  private static final Path DIR = Paths.get(AppPaths.PROJECT_DIR, "personas");
  private static final String SHARED = "_shared";
  private static final int MAX_ENTRIES = 500;

  
  private static final Map<String, String> SESSION_PERSONA = Collections.synchronizedMap(
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
          return size() > MAX_ENTRIES;
        }
      });

  private PersonaStore() {}

  
  public static List<String> available() {
    try (Stream<Path> files = Files.list(DIR)) {
      final List<String> names = new ArrayList<>();
      files.map(p -> p.getFileName().toString())
          .filter(n -> n.endsWith(".md"))
          .map(n -> n.substring(0, n.length() - 3))
          .filter(n -> !n.startsWith("_") && !"README".equalsIgnoreCase(n))
          .forEach(names::add);
      Collections.sort(names);
      return names;
    } catch (final IOException e) {
      logger.warn("Could not list personas in {}: {}", DIR, e.getMessage());
      return List.of();
    }
  }

  
  public static String pick(final String resumeSessionId) {
    if (resumeSessionId != null) {
      final String bound = SESSION_PERSONA.get(resumeSessionId);
      if (bound != null) {
        return bound;
      }
    }
    final List<String> names = available();
    if (names.isEmpty()) {
      return null;
    }
    return names.get(ThreadLocalRandom.current().nextInt(names.size()));
  }

  
  public static void bind(final String sessionId, final String personaName) {
    if (sessionId != null && !sessionId.isEmpty() && personaName != null) {
      SESSION_PERSONA.put(sessionId, personaName);
    }
  }

  
  public static String load(final String personaName) {
    if (personaName == null) {
      return "";
    }
    final String shared = read(DIR.resolve(SHARED + ".md"));
    final String character = read(DIR.resolve(personaName + ".md"));
    if (character.isEmpty()) {
      logger.warn("Persona '{}' not found in {}", personaName, DIR);
      return shared;
    }
    return shared.isEmpty() ? character : shared + "\n\n---\n\n" + character;
  }

  
  public static String displayName(final String personaName) {
    if (personaName == null || personaName.isEmpty()) {
      return personaName == null ? "" : personaName;
    }
    final String body = read(DIR.resolve(personaName + ".md"));
    final int nl = body.indexOf('\n');
    final String first = (nl >= 0 ? body.substring(0, nl) : body).strip();
    return first.startsWith("# ") ? first.substring(2).strip() : personaName;
  }

  
  public static String appendPersonaFooter(final String text, final String sessionId) {
    if (text == null || text.isBlank() || sessionId == null) {
      return text;
    }
    final String persona = SESSION_PERSONA.get(sessionId);
    if (persona == null) {
      return text;
    }
    return text + "\n-# persona: " + displayName(persona);
  }

  /** Test hook: forget every session binding. */
  static void clearForTest() {
    SESSION_PERSONA.clear();
  }

  private static String read(final Path path) {
    try {
      return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
    } catch (final IOException e) {
      logger.warn("Could not read {}: {}", path, e.getMessage());
      return "";
    }
  }
}
