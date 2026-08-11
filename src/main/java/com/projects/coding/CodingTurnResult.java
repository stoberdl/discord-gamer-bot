package com.projects.coding;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;


public final class CodingTurnResult {

  
  public final String status;
  public final String prose;
  public final String question;
  public final List<CodingSession.Option> options;
  public final String plan;
  public final String summary;
  public final List<String> files;
  
  public final List<String> requirements;
  
  public final List<Verdict> verdicts;
  
  public final String resetTime;

  
  public record Verdict(String req, String status, String evidence) {
    public boolean met() {
      return "met".equalsIgnoreCase(status);
    }
  }

  private CodingTurnResult(final String status, final String prose, final String question,
      final List<CodingSession.Option> options, final String plan, final String summary,
      final List<String> files, final List<String> requirements, final List<Verdict> verdicts,
      final String resetTime) {
    this.status = status;
    this.prose = prose;
    this.question = question;
    this.options = options;
    this.plan = plan;
    this.summary = summary;
    this.files = files;
    this.requirements = requirements;
    this.verdicts = verdicts;
    this.resetTime = resetTime;
  }

  public static CodingTurnResult parse(final String resultText) {
    final String text = resultText == null ? "" : resultText;
    if (text.contains("session limit") && text.contains("resets")) {
      return new CodingTurnResult("usage_limit", text.trim(), null, List.of(),
          null, null, List.of(), List.of(), List.of(), extractResetTime(text));
    }
    final int marker = text.indexOf("%%CODE");
    if (marker < 0) {
      return info(text.trim());
    }
    final String prose = text.substring(0, marker).trim();
    final String json = extractJson(text, marker);
    if (json == null) {
      return info(prose.isEmpty() ? text.trim() : prose);
    }
    try {
      final JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
      final String status = getString(obj, "status", "info");
      final String question = getString(obj, "question", null);
      final String plan = getString(obj, "plan", null);
      final String summary = getString(obj, "summary", null);

      final List<CodingSession.Option> options = new ArrayList<>();
      if (obj.has("options") && obj.get("options").isJsonArray()) {
        final JsonArray arr = obj.getAsJsonArray("options");
        for (int i = 0; i < arr.size(); i++) {
          final JsonObject o = arr.get(i).getAsJsonObject();
          final String key = getString(o, "key", String.valueOf((char) ('a' + i)));
          final String label = getString(o, "label", "");
          final String desc = getString(o, "desc", null);
          options.add(new CodingSession.Option(key, label, desc));
        }
      }

      final List<String> files = stringList(obj, "files");
      final List<String> requirements = stringList(obj, "requirements");

      final List<Verdict> verdicts = new ArrayList<>();
      if (obj.has("verdicts") && obj.get("verdicts").isJsonArray()) {
        for (final var el : obj.getAsJsonArray("verdicts")) {
          if (!el.isJsonObject()) continue;
          final JsonObject v = el.getAsJsonObject();
          verdicts.add(new Verdict(getString(v, "req", ""),
              getString(v, "status", "cant_verify"), getString(v, "evidence", null)));
        }
      }
      return new CodingTurnResult(status, prose, question, options, plan, summary,
          files, requirements, verdicts, null);
    } catch (final Exception e) {
      return info(prose.isEmpty() ? text.trim() : prose);
    }
  }

  private static CodingTurnResult info(final String prose) {
    return new CodingTurnResult("info", prose, null, List.of(), null, null,
        List.of(), List.of(), List.of(), null);
  }

  private static List<String> stringList(final JsonObject obj, final String key) {
    final List<String> out = new ArrayList<>();
    if (obj.has(key) && obj.get(key).isJsonArray()) {
      for (final var el : obj.getAsJsonArray(key)) {
        if (!el.isJsonNull()) out.add(el.getAsString());
      }
    }
    return out;
  }

  
  public List<Verdict> unmetVerdicts() {
    final List<Verdict> out = new ArrayList<>();
    for (final Verdict v : verdicts) {
      if (!v.met()) out.add(v);
    }
    return out;
  }

  
  private static String extractResetTime(final String text) {
    final int idx = text.indexOf("resets");
    if (idx < 0) return null;
    return text.substring(idx + "resets".length()).trim().replaceAll("[·]", "").trim();
  }

  
  private static String extractJson(final String text, final int markerIndex) {
    final int start = text.indexOf('{', markerIndex);
    if (start < 0) return null;
    int depth = 0;
    boolean inString = false;
    boolean escaped = false;
    for (int i = start; i < text.length(); i++) {
      final char c = text.charAt(i);
      if (inString) {
        if (escaped) {
          escaped = false;
        } else if (c == '\\') {
          escaped = true;
        } else if (c == '"') {
          inString = false;
        }
        continue;
      }
      if (c == '"') {
        inString = true;
      } else if (c == '{') {
        depth++;
      } else if (c == '}') {
        depth--;
        if (depth == 0) {
          return text.substring(start, i + 1);
        }
      }
    }
    return null;
  }

  private static String getString(final JsonObject obj, final String key, final String def) {
    return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : def;
  }
}
