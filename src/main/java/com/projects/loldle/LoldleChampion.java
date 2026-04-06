package com.projects.loldle;

import java.util.List;


public record LoldleChampion(
    String name,
    String gender,
    List<String> positions,
    String species,
    String range,
    String resource,
    String region,
    int releaseYear
) {
  
  public String getIconUrl() {
    final String key = name
        .replace("'", "")
        .replace(".", "")
        .replace(" ", "")
        .replace("Nunu", "Nunu");    return "https://ddragon.leagueoflegends.com/cdn/14.10.1/img/champion/" + key + ".png";
  }
}
