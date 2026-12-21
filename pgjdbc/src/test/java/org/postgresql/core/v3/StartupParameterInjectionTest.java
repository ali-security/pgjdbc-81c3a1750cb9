/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.postgresql.Driver;
import org.postgresql.PGProperty;
import org.postgresql.test.TestUtil;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;

/**
 * A NUL inside a startup parameter value ends that value early in the startup packet, and the
 * bytes after it are read by the server as further {@code name=value} pairs. Since the server keeps
 * the last assignment of a name, a crafted value can inject or override arbitrary parameters. The
 * driver must refuse such values before the startup packet is sent.
 */
class StartupParameterInjectionTest {

  private static final String INJECTED_NAME = "statement_timeout";
  private static final String INJECTED_VALUE = "4321";
  private static final String INJECTION = "\0" + INJECTED_NAME + "\0" + INJECTED_VALUE;

  @Test
  void nulInUserIsRejectedBeforeStartupPacket() throws Exception {
    Properties props = new Properties();
    PGProperty.USER.set(props, "test" + INJECTION);
    assertRejectedBeforeStartupPacket("test", props);
  }

  @Test
  void nulInDatabaseIsRejectedBeforeStartupPacket() throws Exception {
    assertRejectedBeforeStartupPacket(
        "test%00" + INJECTED_NAME + "%00" + INJECTED_VALUE, new Properties());
  }

  @Test
  void nulInCurrentSchemaIsRejectedBeforeStartupPacket() throws Exception {
    Properties props = new Properties();
    PGProperty.CURRENT_SCHEMA.set(props, "public" + INJECTION);
    assertRejectedBeforeStartupPacket("test", props);
  }

  @Test
  void nulInOptionsIsRejectedBeforeStartupPacket() throws Exception {
    Properties props = new Properties();
    PGProperty.OPTIONS.set(props, "-c search_path=public" + INJECTION);
    assertRejectedBeforeStartupPacket("test", props);
  }

  @Test
  void nulInApplicationNameIsRejectedBeforeStartupPacket() throws Exception {
    Properties props = new Properties();
    // application_name is only sent in the startup packet for an assumed 9.0+ server
    PGProperty.ASSUME_MIN_SERVER_VERSION.set(props, "9.0");
    PGProperty.APPLICATION_NAME.set(props, "app" + INJECTION);
    assertRejectedBeforeStartupPacket("test", props);
  }

  @Test
  void nulInReplicationIsRejectedBeforeStartupPacket() throws Exception {
    Properties props = new Properties();
    // replication is only sent in the startup packet for an assumed 9.4+ server
    PGProperty.ASSUME_MIN_SERVER_VERSION.set(props, "9.4");
    PGProperty.REPLICATION.set(props, "database" + INJECTION);
    assertRejectedBeforeStartupPacket("test", props);
  }

  /**
   * Connects to a loopback socket that is never served: the kernel completes the TCP handshake
   * from the listen backlog, so whatever the driver writes stays queued until the test accepts the
   * connection after the attempt is over. No thread is started.
   */
  private static void assertRejectedBeforeStartupPacket(String database, Properties extra)
      throws IOException {
    InetAddress loopback = InetAddress.getByName("127.0.0.1");
    try (ServerSocket server = new ServerSocket(0, 1, loopback)) {
      server.setSoTimeout(10000);

      Properties props = new Properties();
      PGProperty.USER.set(props, "test");
      PGProperty.PASSWORD.set(props, "test");
      PGProperty.SSL_MODE.set(props, "disable");
      PGProperty.GSS_ENC_MODE.set(props, "disable");
      PGProperty.CONNECT_TIMEOUT.set(props, 5);
      PGProperty.SOCKET_TIMEOUT.set(props, 2);
      PGProperty.LOGIN_TIMEOUT.set(props, 0);
      props.putAll(extra);
      String url = "jdbc:postgresql://127.0.0.1:" + server.getLocalPort() + "/" + database;

      SQLException e = assertThrows(SQLException.class, () -> {
        Connection con = new Driver().connect(url, props);
        if (con != null) {
          con.close();
        }
      });

      byte[] wire;
      try (Socket accepted = server.accept()) {
        accepted.setSoTimeout(5000);
        wire = readAll(accepted.getInputStream());
      }
      String sent = new String(wire, StandardCharsets.UTF_8);

      assertFalse(sent.contains(INJECTED_NAME),
          () -> "The injected " + INJECTED_NAME + " must not reach the server, sent: "
              + sent.replace('\0', '|'));
      assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), e.getSQLState(),
          () -> "A NUL in a startup parameter must be rejected, got: " + e);
      assertEquals(0, wire.length,
          () -> "No startup packet may be sent, sent: " + sent.replace('\0', '|'));
    }
  }

  private static byte[] readAll(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[1024];
    int n;
    while ((n = in.read(buf)) != -1) {
      out.write(buf, 0, n);
    }
    return out.toByteArray();
  }

  @Test
  void nulInCurrentSchemaCannotOverrideServerParameter() throws SQLException {
    Properties props = new Properties();
    PGProperty.CURRENT_SCHEMA.set(props, "public" + INJECTION);

    String applied = null;
    SQLException rejected = null;
    try (Connection con = TestUtil.openDB(props)) {
      applied = TestUtil.queryForString(con, "SHOW " + INJECTED_NAME);
    } catch (SQLException e) {
      rejected = e;
    }
    assertNull(applied, "The server must not receive the injected " + INJECTED_NAME);
    assertNotNull(rejected, "The connection attempt must be rejected");
    assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), rejected.getSQLState(),
        "A NUL in currentSchema must be rejected");
  }

  @Test
  void startupParametersWithoutNulStillConnect() throws SQLException {
    Properties props = new Properties();
    PGProperty.CURRENT_SCHEMA.set(props, "public");
    try (Connection con = TestUtil.openDB(props)) {
      assertEquals("public", TestUtil.queryForString(con, "SHOW search_path"));
    }
  }
}
