package com.projects.coding;

import java.util.Map;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class CodingRequirementVerifier {

  private static final Logger logger = LoggerFactory.getLogger(CodingRequirementVerifier.class);
  private static final int MAX_AUTO_RESUMES = 2;
  
  private static final long STARTUP_DELAY_MS = 8000;

  private CodingRequirementVerifier() {}

  
  public static void report(final JDA jda) {
    Thread.startVirtualThread(() -> {
      try {
        Thread.sleep(STARTUP_DELAY_MS);
        run(jda);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (final RuntimeException e) {
        logger.error("[CODING] requirement verifier failed", e);
      }
    });
  }

  private static void run(final JDA jda) {
    final Map<String, CodingSessionStore.Record> pending = CodingSessionStore.pendingVerify();
    for (final Map.Entry<String, CodingSessionStore.Record> e : pending.entrySet()) {
      final String threadId = e.getKey();
      final CodingSessionStore.Record rec = e.getValue();
      final ThreadChannel thread = jda.getThreadChannelById(threadId);
      if (thread == null) {
        logger.warn("[CODING] verify: thread {} not found, dropping state", threadId);
        CodingSessionStore.clearVerify(threadId);
        continue;
      }

      if (rec.unmet().isEmpty()) {
        final int n = rec.requirements().size();
        if (n > 0) {
          thread.sendMessage("✅ " + n + "/" + n + " requirements met, rebuilt and live.")
              .queue(null, err -> logger.warn("[CODING] verify post failed: {}", err.getMessage()));
        }
        CodingSessionStore.clearVerify(threadId);
        continue;
      }

      if (rec.attempts() >= MAX_AUTO_RESUMES) {
        thread.sendMessage("⚠️ " + rec.unmet().size() + " requirement(s) still unmet after "
                + rec.attempts() + " auto-resume(s) — needs a human:\n- "
                + String.join("\n- ", rec.unmet()))
            .queue(null, err -> logger.warn("[CODING] verify post failed: {}", err.getMessage()));
        CodingSessionStore.clearVerify(threadId);
        continue;
      }

      CodingSessionStore.recordResumeAttempt(threadId);
      thread.sendMessage("🔁 post-rebuild: " + rec.unmet().size()
              + " unmet requirement(s) — resuming (attempt " + (rec.attempts() + 1) + "/"
              + MAX_AUTO_RESUMES + ")")
          .queue(null, err -> logger.warn("[CODING] verify post failed: {}", err.getMessage()));
      final CodingSession session = CodingFlow.rehydrate(threadId, rec);
      CodingFlow.continueWithAnswer(session,
          "[text kept private]"
              + " the rebuild:\n- " + String.join("\n- ", rec.unmet())
              + "[text kept private]"
              + " finish with a status:done block carrying a verdict per requirement.",
          jda);
    }
  }
}
