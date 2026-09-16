package com.projects.valheim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projects.valheim.ValheimQuery.Address;
import com.projects.valheim.ValheimQuery.ServerInfo;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;


class ValheimQueryTest {

  
  private static byte[] infoPacket(
      final String name,
      final String world,
      final int appId,
      final int players,
      final int maxPlayers,
      final String version,
      final String keywords) {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
    out.write(0x49);    out.write(17);    writeString(out, name);
    writeString(out, world);
    writeString(out, "valheim");
    writeString(out, "Valheim");
    out.write(appId & 0xFF);
    out.write((appId >> 8) & 0xFF);
    out.write(players);
    out.write(maxPlayers);
    out.write(0);    out.write('d');    out.write('l');    out.write(1);    out.write(0);    writeString(out, version);
    out.write(0x21);    writeString(out, keywords);
    writeGameId(out, ValheimQuery.VALHEIM_APP_ID);
    return out.toByteArray();
  }

  private static void writeGameId(final ByteArrayOutputStream out, final long gameId) {
    for (int i = 0; i < 8; i++) {
      out.write((int) ((gameId >> (8 * i)) & 0xFF));
    }
  }

  private static void writeString(final ByteArrayOutputStream out, final String value) {
    out.writeBytes(value.getBytes(StandardCharsets.UTF_8));
    out.write(0);
  }

  @Test
  void parsesAValheimInfoResponse() {
    final byte[] packet =
        infoPacket(
            "GRID Modded",
            "Midgard",
            ValheimQuery.VALHEIM_APP_ID_TRUNCATED,
            3,
            10,
            "0.220.3",
            "g0.220.3,mod");

    final ServerInfo info = ValheimQuery.parseInfo(packet, 2457, 42).orElseThrow();

    assertEquals("GRID Modded", info.name());
    assertEquals("Midgard", info.world());
    assertEquals(ValheimQuery.VALHEIM_APP_ID, info.appId());
    assertEquals(3, info.players());
    assertEquals(10, info.maxPlayers());
    assertEquals("3/10", info.playerCount());
    assertEquals("0.220.3", info.version());
    assertEquals("g0.220.3,mod", info.keywords());
    assertTrue(info.passwordProtected());
    assertFalse(info.vac());
    assertEquals(2457, info.queryPort());
    assertEquals(42, info.roundTripMillis());
    assertTrue(info.isValheim());
  }

  @Test
  void parsesAnInfoResponseWithNoExtraDataFlag() {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
    out.write(0x49);
    out.write(17);
    writeString(out, "Bare");
    writeString(out, "World");
    writeString(out, "valheim");
    writeString(out, "Valheim");
    out.write(0x2A);
    out.write(0xA0);
    out.write(0);
    out.write(10);
    out.write(0);
    out.write('d');
    out.write('w');
    out.write(0);
    out.write(0);
    writeString(out, "1.0.0");

    final ServerInfo info = ValheimQuery.parseInfo(out.toByteArray(), 2457, 1).orElseThrow();
    assertEquals("Bare", info.name());
    assertEquals("0/10", info.playerCount());
    assertEquals("", info.keywords());
    assertFalse(info.passwordProtected());
    assertEquals(ValheimQuery.VALHEIM_APP_ID_TRUNCATED, info.appId());
    assertTrue(info.isValheim());
  }

  @Test
  void rejectsChallengeAndGarbageResponses() {
    final byte[] challenge =
        new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x41, 1, 2, 3, 4};
    assertEquals(Optional.empty(), ValheimQuery.parseInfo(challenge, 2457, 1));
    assertEquals(Optional.empty(), ValheimQuery.parseInfo(new byte[0], 2457, 1));
    assertEquals(Optional.empty(), ValheimQuery.parseInfo(null, 2457, 1));
  }

  @Test
  void truncatedResponseIsTreatedAsNoResponse() {
    final byte[] full =
        infoPacket(
            "GRID", "Midgard", ValheimQuery.VALHEIM_APP_ID_TRUNCATED, 1, 10, "0.220.3", "g0.220.3");
    final byte[] cut = new byte[12];
    System.arraycopy(full, 0, cut, 0, cut.length);
    assertEquals(Optional.empty(), ValheimQuery.parseInfo(cut, 2457, 1));
  }

  @Test
  void truncatedAppIdStillIdentifiesValheim() {
    assertEquals(41002, ValheimQuery.VALHEIM_APP_ID_TRUNCATED);
    assertEquals(
        ValheimQuery.VALHEIM_APP_ID & 0xFFFF, ValheimQuery.VALHEIM_APP_ID_TRUNCATED);
  }

  @Test
  void queryPortIsGamePortPlusOne() {
    assertEquals(2457, ValheimQuery.queryPortFor(2456));
    assertEquals(2457, ValheimQuery.queryPortFor(ValheimConfig.DEFAULT_GAME_PORT));
  }

  @Test
  void parsesAddressesPastedInChat() {
    final Address withPort = ValheimQuery.parseAddress("203.0.113.10:2456").orElseThrow();
    assertEquals("203.0.113.10", withPort.host());
    assertEquals(2456, withPort.gamePort());
    assertEquals("203.0.113.10:2456", withPort.toString());

    final Address bare = ValheimQuery.parseAddress("  valheim.example.com  ").orElseThrow();
    assertEquals("valheim.example.com", bare.host());
    assertEquals(2456, bare.gamePort());

    final Address steam =
        ValheimQuery.parseAddress("steam://connect/203.0.113.10:2456").orElseThrow();
    assertEquals("203.0.113.10", steam.host());
    assertEquals(2456, steam.gamePort());
  }

  @Test
  void rejectsUnusableAddresses() {
    assertTrue(ValheimQuery.parseAddress(null).isEmpty());
    assertTrue(ValheimQuery.parseAddress("   ").isEmpty());
    assertTrue(ValheimQuery.parseAddress(":2456").isEmpty());
    assertTrue(ValheimQuery.parseAddress("host:notaport").isEmpty());
    assertTrue(ValheimQuery.parseAddress("host:99999").isEmpty());
  }

  @Test
  void queryingADeadHostReturnsEmptyRatherThanThrowing() {
    assertTrue(ValheimQuery.query("203.0.113.1", 2456).isEmpty());
  }
}
