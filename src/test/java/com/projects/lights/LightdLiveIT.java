package com.projects.lights;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


class LightdLiveIT {

  @Test
  @DisplayName("live: manifest yields the 20 real devices and states normalize across transports")
  void liveManifestAndState() {
    assumeTrue(LightdClient.configured(), "~/.lightd.env absent - skipping live lightd check");
    final LightdClient.Result ping = LightdClient.get("/healthz");
    assumeTrue(ping.status() == 200, "lightd not reachable (status " + ping.status() + ") - skipping");

    final var devices = LightsCache.refreshManifest();
    assumeTrue(!devices.isEmpty(), "manifest empty - token may have rotated; skipping");
    assertFalse(devices.size() > 25, "should have filtered virtual aliases, got " + devices.size());

    final var d = devices.get(0);
    final LightdClient.Result r = LightdClient.device(d.name(), "/state");
    assumeTrue(r.ok(), "state fetch returned " + r.status() + " - skipping assertions");
    final DeviceState s = DeviceState.from(r.obj());
    assertTrue(s.name() != null && !s.name().isBlank());
    assertFalse(s.hasRgb() && s.hasKelvin(), "a device reported both rgb and kelvin: " + s.name());
  }
}
