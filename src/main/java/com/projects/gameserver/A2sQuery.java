package com.projects.gameserver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Steam A2S_INFO client (Enshrouded, Valheim and anything else on the Source query protocol).
 * Lifted from the deleted Valheim monitor (commit 0700a77) and trimmed to what the live status
 * post needs.
 *
 * <p>The ping it reports is the round trip of the FINAL request/response pair only. A2S answers
 * the first request with a challenge, so timing the whole exchange would show two round trips and
 * make the tunnel look twice as slow as it is.
 */
public final class A2sQuery {
  private static final Logger logger = LoggerFactory.getLogger(A2sQuery.class);
  private static final byte[] PAYLOAD = "Source Engine Query\0".getBytes(StandardCharsets.UTF_8);
  private static final byte HEADER_INFO = 0x49; // 'I'
  private static final byte HEADER_CHALLENGE = 0x41; // 'A'
  private static final int TIMEOUT_MS = 3000;

  private A2sQuery() {}

  /** What the server says about itself. */
  public record Info(
      String name,
      String game,
      int players,
      int maxPlayers,
      String version,
      boolean passwordProtected) {}

  /** A parsed reply plus the single-round-trip time in milliseconds. */
  public record Result(Info info, long pingMillis) {}

  /** Queries host:port over UDP. Empty means nothing usable answered within the timeout. */
  public static Optional<Result> query(final String host, final int port) {
    try (DatagramSocket socket = new DatagramSocket()) {
      socket.setSoTimeout(TIMEOUT_MS);
      final InetAddress target = InetAddress.getByName(host);
      long started = System.nanoTime();
      byte[] response = exchange(socket, target, port, request(null));
      if (response.length >= 9 && response[4] == HEADER_CHALLENGE) {
        final byte[] challenge = new byte[4];
        System.arraycopy(response, 5, challenge, 0, 4);
        started = System.nanoTime();
        response = exchange(socket, target, port, request(challenge));
      }
      final long rtt = (System.nanoTime() - started) / 1_000_000L;
      return parseInfo(response).map(info -> new Result(info, rtt));
    } catch (final IOException | RuntimeException e) {
      logger.debug("A2S query to {}:{} failed: {}", host, port, e.toString());
      return Optional.empty();
    }
  }

  private static byte[] request(final byte[] challenge) {
    final int extra = challenge == null ? 0 : challenge.length;
    final ByteBuffer buf = ByteBuffer.allocate(5 + PAYLOAD.length + extra);
    buf.putInt(0xFFFFFFFF);
    buf.put((byte) 0x54); // 'T' - A2S_INFO
    buf.put(PAYLOAD);
    if (challenge != null) {
      buf.put(challenge);
    }
    return buf.array();
  }

  private static byte[] exchange(
      final DatagramSocket socket, final InetAddress target, final int port, final byte[] payload)
      throws IOException {
    socket.send(new DatagramPacket(payload, payload.length, target, port));
    final byte[] buffer = new byte[4096];
    final DatagramPacket in = new DatagramPacket(buffer, buffer.length);
    socket.receive(in);
    final byte[] out = new byte[in.getLength()];
    System.arraycopy(buffer, 0, out, 0, in.getLength());
    return out;
  }

  /** Parses a raw A2S_INFO datagram; anything else or a truncated reply is empty. */
  public static Optional<Info> parseInfo(final byte[] datagram) {
    if (datagram == null || datagram.length < 6 || datagram[4] != HEADER_INFO) {
      return Optional.empty();
    }
    try {
      final ByteBuffer buf = ByteBuffer.wrap(datagram).order(ByteOrder.LITTLE_ENDIAN);
      buf.position(5);
      buf.get(); // protocol
      final String name = readString(buf);
      readString(buf); // map
      readString(buf); // folder
      final String game = readString(buf);
      buf.getShort(); // app id
      final int players = Byte.toUnsignedInt(buf.get());
      final int maxPlayers = Byte.toUnsignedInt(buf.get());
      buf.get(); // bots
      buf.get(); // server type
      buf.get(); // environment
      final boolean passworded = buf.get() != 0;
      buf.get(); // vac
      final String version = readString(buf);
      return Optional.of(new Info(name, game, players, maxPlayers, version, passworded));
    } catch (final RuntimeException e) {
      return Optional.empty();
    }
  }

  private static String readString(final ByteBuffer buf) {
    final int start = buf.position();
    while (buf.get() != 0) {
      // scan to the null terminator; BufferUnderflowException on truncation is caught by caller
    }
    final int end = buf.position() - 1;
    return new String(buf.array(), start, end - start, StandardCharsets.UTF_8);
  }
}
