package com.projects.valheim;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public final class ValheimQuery {
  private static final Logger logger = LoggerFactory.getLogger(ValheimQuery.class);

  
  public static final int VALHEIM_APP_ID = 892970;

  
  public static final int VALHEIM_APP_ID_TRUNCATED = VALHEIM_APP_ID & 0xFFFF;

  private static final byte[] A2S_INFO_PAYLOAD =
      "Source Engine Query\0".getBytes(StandardCharsets.UTF_8);
  private static final byte HEADER_INFO = 0x49;  private static final byte HEADER_CHALLENGE = 0x41;
  private static final int SOCKET_TIMEOUT_MS = 4000;
  private static final int MAX_DATAGRAM = 8192;

  private ValheimQuery() {}

  
  public record ServerInfo(
      String name,
      String world,
      String game,
      int appId,
      int players,
      int maxPlayers,
      int bots,
      String version,
      boolean passwordProtected,
      boolean vac,
      String keywords,
      int queryPort,
      long roundTripMillis) {

    
    public boolean isValheim() {
      return appId == VALHEIM_APP_ID
          || appId == VALHEIM_APP_ID_TRUNCATED
          || "Valheim".equalsIgnoreCase(game);
    }

    
    public String playerCount() {
      return players + "/" + maxPlayers;
    }
  }

  
  public record Address(String host, int gamePort) {
    @Override
    public String toString() {
      return host + ":" + gamePort;
    }
  }

  
  public static Optional<Address> parseAddress(final String raw) {
    if (raw == null) {
      return Optional.empty();
    }
    String text = raw.trim();
    if (text.startsWith("steam://connect/")) {
      text = text.substring("steam://connect/".length());
    }
    if (text.isEmpty()) {
      return Optional.empty();
    }
    final int colon = text.lastIndexOf(':');
    if (colon < 0) {
      return Optional.of(new Address(text, ValheimConfig.DEFAULT_GAME_PORT));
    }
    final String host = text.substring(0, colon).trim();
    if (host.isEmpty()) {
      return Optional.empty();
    }
    final int port;
    try {
      port = Integer.parseInt(text.substring(colon + 1).trim());
    } catch (final NumberFormatException e) {
      return Optional.empty();
    }
    if (port < 1 || port > 65535) {
      return Optional.empty();
    }
    return Optional.of(new Address(host, port));
  }

  
  public static int queryPortFor(final int gamePort) {
    return gamePort + 1;
  }

  
  public static Optional<ServerInfo> query(final String host, final int gamePort) {
    final int queryPort = queryPortFor(gamePort);
    final Optional<ServerInfo> primary = queryPortDirect(host, queryPort);
    if (primary.isPresent()) {
      return primary;
    }
    return queryPortDirect(host, gamePort);
  }

  
  static Optional<ServerInfo> queryPortDirect(final String host, final int port) {
    final long started = System.nanoTime();
    try (DatagramSocket socket = new DatagramSocket()) {
      socket.setSoTimeout(SOCKET_TIMEOUT_MS);
      final InetAddress target = InetAddress.getByName(host);

      byte[] response = exchange(socket, target, port, request(null));
      if (response.length >= 5 && response[4] == HEADER_CHALLENGE) {
        final byte[] challenge = new byte[4];
        System.arraycopy(response, 5, challenge, 0, Math.min(4, response.length - 5));
        response = exchange(socket, target, port, request(challenge));
      }
      final long rtt = (System.nanoTime() - started) / 1_000_000L;
      return parseInfo(response, port, rtt);
    } catch (final SocketTimeoutException e) {
      return Optional.empty();
    } catch (final IOException | RuntimeException e) {
      logger.debug("Valheim A2S query to {}:{} failed: {}", host, port, e.toString());
      return Optional.empty();
    }
  }

  private static byte[] request(final byte[] challenge) {
    final int extra = challenge == null ? 0 : challenge.length;
    final ByteBuffer buf = ByteBuffer.allocate(5 + A2S_INFO_PAYLOAD.length + extra);
    buf.putInt(0xFFFFFFFF);
    buf.put((byte) 0x54);    buf.put(A2S_INFO_PAYLOAD);
    if (challenge != null) {
      buf.put(challenge);
    }
    return buf.array();
  }

  private static byte[] exchange(
      final DatagramSocket socket, final InetAddress target, final int port, final byte[] payload)
      throws IOException {
    socket.send(new DatagramPacket(payload, payload.length, target, port));
    final byte[] buffer = new byte[MAX_DATAGRAM];
    final DatagramPacket in = new DatagramPacket(buffer, buffer.length);
    socket.receive(in);
    final byte[] out = new byte[in.getLength()];
    System.arraycopy(buffer, 0, out, 0, in.getLength());
    return out;
  }

  
  public static Optional<ServerInfo> parseInfo(
      final byte[] datagram, final int queryPort, final long rttMillis) {
    if (datagram == null || datagram.length < 6 || datagram[4] != HEADER_INFO) {
      return Optional.empty();
    }
    try {
      final ByteBuffer buf = ByteBuffer.wrap(datagram).order(ByteOrder.LITTLE_ENDIAN);
      buf.position(5);      buf.get();      final String name = readString(buf);
      final String world = readString(buf);
      readString(buf);      final String game = readString(buf);
      int appId = Short.toUnsignedInt(buf.getShort());
      final int players = Byte.toUnsignedInt(buf.get());
      final int maxPlayers = Byte.toUnsignedInt(buf.get());
      final int bots = Byte.toUnsignedInt(buf.get());
      buf.get();      buf.get();      final boolean passworded = buf.get() != 0;
      final boolean vac = buf.get() != 0;
      final String version = readString(buf);

      String keywords = "";
      if (buf.hasRemaining()) {
        final int edf = Byte.toUnsignedInt(buf.get());
        if ((edf & 0x80) != 0 && buf.remaining() >= 2) {
          buf.getShort();        }
        if ((edf & 0x10) != 0 && buf.remaining() >= 8) {
          buf.getLong();        }
        if ((edf & 0x40) != 0 && buf.remaining() >= 2) {
          buf.getShort();          readString(buf);        }
        if ((edf & 0x20) != 0) {
          keywords = readString(buf);
        }
        if ((edf & 0x01) != 0 && buf.remaining() >= 8) {
          final long gameId = buf.getLong();
          if (gameId > 0 && gameId <= Integer.MAX_VALUE) {
            appId = (int) gameId;
          }
        }
      }
      return Optional.of(
          new ServerInfo(
              name, world, game, appId, players, maxPlayers, bots, version, passworded, vac,
              keywords, queryPort, rttMillis));
    } catch (final RuntimeException e) {
      logger.debug("Malformed A2S_INFO response: {}", e.toString());
      return Optional.empty();
    }
  }

  private static String readString(final ByteBuffer buf) {
    final int start = buf.position();
    while (buf.hasRemaining() && buf.get() != 0) {
    }
    final int end = buf.position() - 1;
    final byte[] bytes = new byte[Math.max(0, end - start)];
    final int mark = buf.position();
    buf.position(start);
    buf.get(bytes);
    buf.position(mark);
    return new String(bytes, StandardCharsets.UTF_8);
  }
}
