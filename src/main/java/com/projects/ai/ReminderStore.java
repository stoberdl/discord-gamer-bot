package com.projects.ai;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Supabase-backed storage for persistent reminders.
 *
 * <p>Requires a 'reminders' table in Supabase:
 * <pre>
 *   id           BIGSERIAL PRIMARY KEY
 *   user_id      TEXT NOT NULL
 *   channel_id   TEXT NOT NULL
 *   message      TEXT NOT NULL
 *   trigger_time TIMESTAMPTZ NOT NULL
 *   fired        BOOLEAN DEFAULT FALSE
 * </pre>
 */
public final class ReminderStore {
  private static final Logger logger = LoggerFactory.getLogger(ReminderStore.class);
  private static final OkHttpClient client = new OkHttpClient();
  private static final Gson gson = new Gson();
  private static final String SUPABASE_URL = System.getenv("SUPABASE_URL");
  private static final String SUPABASE_KEY = System.getenv("SUPABASE_KEY");
  private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

  private ReminderStore() {}

  public record Reminder(long id, String userId, String channelId,
      String message, OffsetDateTime triggerTime) {}

  /** Saves a reminder to Supabase and returns its generated id, or -1 on failure. */
  public static long save(final String userId, final String channelId,
      final String message, final OffsetDateTime triggerTime) {
    final JsonObject body = new JsonObject();
    body.addProperty("user_id", userId);
    body.addProperty("channel_id", channelId);
    body.addProperty("message", message);
    body.addProperty("trigger_time", triggerTime.toString());
    body.addProperty("fired", false);

    final Request req = new Request.Builder()
        .url(SUPABASE_URL + "/rest/v1/reminders")
        .header("apikey", SUPABASE_KEY)
        .header("Authorization", "Bearer " + SUPABASE_KEY)
        .header("Prefer", "return=representation")
        .post(RequestBody.create(gson.toJson(body), JSON))
        .build();

    try (Response resp = client.newCall(req).execute()) {
      if (resp.isSuccessful() && resp.body() != null) {
        final String respBody = resp.body().string();
        final JsonArray arr = gson.fromJson(respBody, JsonArray.class);
        if (arr != null && arr.size() > 0) {
          return arr.get(0).getAsJsonObject().get("id").getAsLong();
        }
      }
      logger.warn("save reminder got status {}", resp.code());
    } catch (final Exception e) {
      logger.error("Failed to save reminder", e);
    }
    return -1;
  }

  /** Loads all reminders that have not yet fired. */
  public static List<Reminder> loadPending() {
    final List<Reminder> reminders = new ArrayList<>();
    final Request req = new Request.Builder()
        .url(SUPABASE_URL + "/rest/v1/reminders?fired=eq.false&select=*")
        .header("apikey", SUPABASE_KEY)
        .header("Authorization", "Bearer " + SUPABASE_KEY)
        .get()
        .build();

    try (Response resp = client.newCall(req).execute()) {
      if (resp.isSuccessful() && resp.body() != null) {
        final String respBody = resp.body().string();
        final JsonArray arr = gson.fromJson(respBody, JsonArray.class);
        if (arr != null) {
          for (final JsonElement el : arr) {
            final JsonObject obj = el.getAsJsonObject();
            final long id = obj.get("id").getAsLong();
            final String userId = obj.get("user_id").getAsString();
            final String channelId = obj.get("channel_id").getAsString();
            final String message = obj.get("message").getAsString();
            final OffsetDateTime triggerTime =
                OffsetDateTime.parse(obj.get("trigger_time").getAsString());
            reminders.add(new Reminder(id, userId, channelId, message, triggerTime));
          }
        }
      }
    } catch (final Exception e) {
      logger.error("Failed to load pending reminders", e);
    }
    return reminders;
  }

  /**
   * Marks a still-pending reminder as fired so it never sends.
   *
   * @return true if a pending row was changed, false if there was none, null on a database error
   */
  public static Boolean cancel(final long id) {
    final JsonObject body = new JsonObject();
    body.addProperty("fired", true);

    final Request req = new Request.Builder()
        .url(SUPABASE_URL + "/rest/v1/reminders?id=eq." + id + "&fired=eq.false")
        .header("apikey", SUPABASE_KEY)
        .header("Authorization", "Bearer " + SUPABASE_KEY)
        .header("Prefer", "return=representation")
        .patch(RequestBody.create(gson.toJson(body), JSON))
        .build();

    try (Response resp = client.newCall(req).execute()) {
      if (resp.isSuccessful() && resp.body() != null) {
        final JsonArray arr = gson.fromJson(resp.body().string(), JsonArray.class);
        return arr != null && arr.size() > 0;
      }
      logger.warn("cancel reminder id={} got status {}", id, resp.code());
    } catch (final Exception e) {
      logger.error("Failed to cancel reminder id={}", id, e);
    }
    return null;
  }

  /** Marks a reminder as fired so it won't be re-loaded on restart. */
  public static void markFired(final long id) {
    final JsonObject body = new JsonObject();
    body.addProperty("fired", true);

    final Request req = new Request.Builder()
        .url(SUPABASE_URL + "/rest/v1/reminders?id=eq." + id)
        .header("apikey", SUPABASE_KEY)
        .header("Authorization", "Bearer " + SUPABASE_KEY)
        .patch(RequestBody.create(gson.toJson(body), JSON))
        .build();

    try (Response resp = client.newCall(req).execute()) {
      logger.debug("markFired id={} status={}", id, resp.code());
    } catch (final Exception e) {
      logger.error("Failed to mark reminder fired id={}", id, e);
    }
  }
}
