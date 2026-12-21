/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.Driver;
import org.postgresql.PGProperty;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Properties;

/**
 * A server, or anyone who answers for it when the server is not verified, can restart the SCRAM
 * exchange instead of completing it: it answers the client with a new AuthenticationSASL request,
 * or with another server-first-message. Every new server-first-message makes the driver derive the
 * salted password again, up to {@code scramMaxIterations} rounds each time, and the authentication
 * loop has no limit, so a single connection attempt could derive the password any number of times.
 * The driver must refuse the repeat, as libpq does.
 *
 * <p>The fake backend runs on one thread that every test closes and joins before it returns.</p>
 */
class DuplicateSaslRequestTest {

  private static final int TIMEOUT_MS = 10000;

  private static final int AUTH_REQ_SASL = 10;
  private static final int AUTH_REQ_SASL_CONTINUE = 11;

  private static final String MECHANISM = "SCRAM-SHA-256";

  /** What the fake backend sends instead of completing the exchange. */
  private enum Repeat {
    /** A new AuthenticationSASL right after the SASLInitialResponse. */
    SASL_AFTER_INITIAL_RESPONSE,
    /** A new AuthenticationSASL in answer to the client-final-message. */
    SASL_AFTER_CLIENT_FINAL,
    /** Another server-first-message in answer to the client-final-message. */
    SERVER_FIRST_AFTER_CLIENT_FINAL
  }

  @Test
  void duplicateSaslRequestAfterInitialResponseIsRefused() throws Exception {
    assertRepeatRefused(Repeat.SASL_AFTER_INITIAL_RESPONSE, PSQLState.PROTOCOL_VIOLATION);
  }

  @Test
  void duplicateSaslRequestAfterClientFinalIsRefused() throws Exception {
    assertRepeatRefused(Repeat.SASL_AFTER_CLIENT_FINAL, PSQLState.PROTOCOL_VIOLATION);
  }

  @Test
  void duplicateServerFirstMessageIsRefused() throws Exception {
    assertRepeatRefused(Repeat.SERVER_FIRST_AFTER_CLIENT_FINAL, PSQLState.CONNECTION_REJECTED);
  }

  private static void assertRepeatRefused(Repeat repeat, PSQLState expectedState)
      throws Exception {
    try (FakeBackend backend = new FakeBackend(repeat)) {
      backend.start();

      SQLException e = assertThrows(SQLException.class, () -> connect(backend.getPort()));

      int answer = backend.awaitAnswerToRepeat();
      assertTrue(answer != 'p',
          () -> "The driver must not answer a repeated " + repeat
              + " with another SASL message, it got " + e);
      assertEquals(expectedState.getState(), e.getSQLState(),
          () -> "A repeated " + repeat + " must be refused, got " + e);
      assertTrue(e.getMessage().contains("duplicate SASL"),
          () -> "A repeated " + repeat + " must be refused, got " + e);
    }
  }

  private static void connect(int port) throws SQLException {
    Properties props = new Properties();
    PGProperty.USER.set(props, "test");
    PGProperty.PASSWORD.set(props, "test");
    PGProperty.SSL_MODE.set(props, "disable");
    PGProperty.GSS_ENC_MODE.set(props, "disable");
    PGProperty.CONNECT_TIMEOUT.set(props, 10);
    PGProperty.SOCKET_TIMEOUT.set(props, 10);
    // Connect on the test thread, so the driver does not start a thread of its own
    PGProperty.LOGIN_TIMEOUT.set(props, 0);
    String url = "jdbc:postgresql://127.0.0.1:" + port + "/test";
    Connection con = new Driver().connect(url, props);
    if (con != null) {
      con.close();
    }
  }

  /**
   * Speaks just enough of the protocol to take the driver through a SCRAM exchange up to the
   * repeat, then records the first byte the driver sends after it.
   */
  private static final class FakeBackend implements AutoCloseable {
    private static final int NOT_READ = -2;

    private final Repeat repeat;
    private final ServerSocket server;
    private final Thread thread;
    private volatile Socket accepted;
    private volatile int answerToRepeat = NOT_READ;
    private volatile Throwable failure;

    FakeBackend(Repeat repeat) throws IOException {
      this.repeat = repeat;
      this.server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
      this.thread = new Thread(this::serve, "DuplicateSaslRequestTest backend");
      thread.setDaemon(true);
    }

    void start() throws IOException {
      server.setSoTimeout(TIMEOUT_MS);
      thread.start();
    }

    int getPort() {
      return server.getLocalPort();
    }

    /**
     * Waits for the backend to finish and returns the first byte the driver sent after the repeat,
     * or -1 when the driver closed the connection instead.
     */
    int awaitAnswerToRepeat() throws InterruptedException {
      thread.join(2L * TIMEOUT_MS);
      assertFalse(thread.isAlive(), "The fake backend did not finish");
      assertNull(failure, () -> "The fake backend failed: " + failure);
      return answerToRepeat;
    }

    private void serve() {
      try (Socket socket = server.accept()) {
        accepted = socket;
        socket.setSoTimeout(TIMEOUT_MS);
        DataInputStream in = new DataInputStream(socket.getInputStream());
        // Each message goes out in one write: a driver that gives up after the header of a message
        // must not cut the backend off in the middle of writing it
        DataOutputStream out =
            new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

        // StartupMessage: no type byte, just the length and the body
        byte[] startup = new byte[in.readInt() - 4];
        in.readFully(startup);

        sendSaslRequest(out);
        String clientNonce = readClientNonce(readMessage(in, 'p'));

        if (repeat == Repeat.SASL_AFTER_INITIAL_RESPONSE) {
          sendSaslRequest(out);
        } else {
          byte[] serverFirst = serverFirstMessage(clientNonce);
          sendSaslContinue(out, serverFirst);
          readMessage(in, 'p'); // client-final-message
          if (repeat == Repeat.SASL_AFTER_CLIENT_FINAL) {
            sendSaslRequest(out);
          } else {
            sendSaslContinue(out, serverFirst);
          }
        }

        // A driver that refuses the repeat closes the connection, one that goes along with it
        // answers with another SASL message
        answerToRepeat = readAnswer(in);
      } catch (Throwable t) {
        failure = t;
      }
    }

    private static int readAnswer(InputStream in) throws IOException {
      try {
        return in.read();
      } catch (SocketException e) {
        // The driver may close the connection before it reads the rest of the repeated message,
        // which resets the connection instead of ending it
        return -1;
      }
    }

    @Override
    public void close() throws Exception {
      try {
        server.close();
      } finally {
        try {
          Socket socket = accepted;
          if (socket != null) {
            socket.close();
          }
        } finally {
          thread.join(2L * TIMEOUT_MS);
        }
      }
    }

    private static void sendSaslRequest(DataOutputStream out) throws IOException {
      byte[] mechanism = MECHANISM.getBytes(StandardCharsets.UTF_8);
      out.writeByte('R');
      out.writeInt(4 + 4 + mechanism.length + 1 + 1);
      out.writeInt(AUTH_REQ_SASL);
      out.write(mechanism);
      out.writeByte(0);
      out.writeByte(0); // end of the mechanism list
      out.flush();
    }

    private static void sendSaslContinue(DataOutputStream out, byte[] data) throws IOException {
      out.writeByte('R');
      out.writeInt(4 + 4 + data.length);
      out.writeInt(AUTH_REQ_SASL_CONTINUE);
      out.write(data);
      out.flush();
    }

    /**
     * A well formed server-first-message: its nonce has to extend the client's, otherwise the
     * driver rejects it before deriving the salted password.
     */
    private static byte[] serverFirstMessage(String clientNonce) {
      String salt = Base64.getEncoder().encodeToString(
          "0123456789abcdef".getBytes(StandardCharsets.UTF_8));
      return ("r=" + clientNonce + "fakeServerNonce,s=" + salt + ",i=4096")
          .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] readMessage(DataInputStream in, char expectedType) throws IOException {
      int type = in.readUnsignedByte();
      if (type != expectedType) {
        throw new IOException("Expected message " + expectedType + ", got " + (char) type);
      }
      byte[] body = new byte[in.readInt() - 4];
      in.readFully(body);
      return body;
    }

    /**
     * Returns the client nonce out of a SASLInitialResponse: the mechanism, then the length and
     * the text of the client-first-message.
     */
    private static String readClientNonce(byte[] body) throws IOException {
      DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
      StringBuilder mechanism = new StringBuilder();
      for (int b = in.readUnsignedByte(); b != 0; b = in.readUnsignedByte()) {
        mechanism.append((char) b);
      }
      if (!MECHANISM.equals(mechanism.toString())) {
        throw new IOException("Unexpected SASL mechanism " + mechanism);
      }
      byte[] clientFirst = new byte[in.readInt()];
      in.readFully(clientFirst);
      String message = new String(clientFirst, StandardCharsets.UTF_8);
      int nonceAt = message.indexOf(",r=");
      if (nonceAt < 0) {
        throw new IOException("No client nonce in " + message);
      }
      return message.substring(nonceAt + 3);
    }
  }
}
