package com.projects.loldle;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class LoldleChampionData {
  private static final Logger logger = LoggerFactory.getLogger(LoldleChampionData.class);
  private static final List<LoldleChampion> CHAMPIONS;
  private static final Map<String, LoldleChampion> BY_NAME;

  static {
    List<LoldleChampion> loaded = Collections.emptyList();
    try {
      final InputStream is = LoldleChampionData.class.getResourceAsStream("/champions.json");
      if (is != null) {
        final Type listType = new TypeToken<List<LoldleChampion>>() {}.getType();
        loaded = new Gson().fromJson(new InputStreamReader(is, StandardCharsets.UTF_8), listType);
        logger.info("Loaded {} champions for Loldle", loaded.size());
      } else {
        logger.error("champions.json not found in resources!");
      }
    } catch (final Exception e) {
      logger.error("Failed to load champions.json", e);
    }
    CHAMPIONS = Collections.unmodifiableList(loaded);
    BY_NAME = CHAMPIONS.stream()
        .collect(Collectors.toMap(c -> c.name().toLowerCase(), c -> c));
  }

  private LoldleChampionData() {}

  public static List<LoldleChampion> getAll() {
    return CHAMPIONS;
  }

  
  public static LoldleChampion findByName(final String name) {
    return BY_NAME.get(name.toLowerCase().trim());
  }

  
  public static boolean isValidChampion(final String name) {
    return BY_NAME.containsKey(name.toLowerCase().trim());
  }

  public static int count() {
    return CHAMPIONS.size();
  }
}
