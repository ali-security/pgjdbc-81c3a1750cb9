/*
 * Copyright (c) 2023, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.jdbc;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.postgresql.PGProperty;
import org.postgresql.core.PGStream;
import org.postgresql.core.ServerVersion;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.test.TestUtil;
import org.postgresql.util.HostSpec;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Base64;
import java.util.Properties;

import javax.net.SocketFactory;

/**
 * Regression tests for the {@code scramMaxIterations} client-side guard.
 *
 * <p>A malicious or compromised server can advertise an arbitrarily large PBKDF2 iteration count in
 * the SCRAM server-first-message. Without a client-side ceiling the driver dutifully performs the
 * requested number of PBKDF2 rounds before it has authenticated anything, so a single connection
 * attempt burns an attacker-controlled amount of CPU.</p>
 *
 * <p>Two independent angles are covered:</p>
 * <ul>
 *   <li>a hand-rolled malicious SASL server that speaks just enough of the protocol to hand the
 *       driver an outrageous iteration count. This pins the defense to the exact point where the
 *       expensive computation would otherwise start and does not need any particular server
 *       version;</li>
 *   <li>an end-to-end connection against the real server, whose {@code scram_iterations} GUC is
 *       raised so that stored verifiers legitimately carry a high iteration count.</li>
 * </ul>
 */
class ScramIterationLimitTest {

  private static final String ROLE_NAME = "testscramiter";

  /**
   * Iteration count no honest server would ask for. Running PBKDF2 this many times takes minutes,
   * which is precisely the denial of service being defended against, so any test that lets the
   * driver reach the computation with this value will visibly hang instead of failing quietly.
   */
  private static final int ABSURD_ITERATIONS = 100_000_000;

  /** Ceiling the driver applies when the property is left alone. */
  private static final int DEFAULT_LIMIT = 100_000;

  private static Connection con;

  @BeforeAll
  static void setUp() throws Exception {
    con = TestUtil.openPrivilegedDB();
  }

  @AfterAll
  static void tearDown() throws Exception {
    if (con != null) {
      try (Statement stmt = con.createStatement()) {
        stmt.execute("DROP ROLE IF EXISTS " + ROLE_NAME);
      }
      TestUtil.closeDB(con);
    }
  }

  // ---------------------------------------------------------------------------
  // Property plumbing
  // ---------------------------------------------------------------------------

  @Test
  void testDefaultValue() {
    assertEquals(String.valueOf(DEFAULT_LIMIT),
        PGProperty.SCRAM_MAX_ITERATIONS.getDefaultValue(),
        "scramMaxIterations must default to a bounded value, otherwise the server picks the cost");
    assertEquals(DEFAULT_LIMIT, PGProperty.SCRAM_MAX_ITERATIONS.getIntNoCheck(new Properties()));
  }

  @Test
  void testDataSourceGetterAndSetter() {
    PGSimpleDataSource ds = new PGSimpleDataSource();
    assertEquals(DEFAULT_LIMIT, ds.getScramMaxIterations());
    ds.setScramMaxIterations(4096);
    assertEquals(4096, ds.getScramMaxIterations());
  }

  // ---------------------------------------------------------------------------
  // Malicious server, driven directly against ScramAuthenticator
  // ---------------------------------------------------------------------------

  /**
   * The core exploit. A malicious server advertises {@link #ABSURD_ITERATIONS} PBKDF2 rounds; the
   * driver must refuse before spending any CPU on them.
   */
  @Test
  void testMaliciousServerIterationCountRejected() throws Exception {
    long start = System.nanoTime();
    PSQLException ex = assertThrows(PSQLException.class,
        () -> runFakeScramHandshake(ABSURD_ITERATIONS, DEFAULT_LIMIT),
        "an iteration count of " + ABSURD_ITERATIONS + " must be rejected");
    long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

    String message = ex.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("SCRAM PBKDF2 iterations"), "unexpected message: " + message);
    assertTrue(message.contains("exceeds the client-side limit"), "unexpected message: " + message);
    assertTrue(message.contains(PGProperty.SCRAM_MAX_ITERATIONS.getName()),
        "the message should name the property that relaxes the limit: " + message);
    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState());

    // The whole point of the guard is that the PBKDF2 rounds never run. Deriving a key
    // ABSURD_ITERATIONS times takes minutes, so completing promptly is the observable proof that
    // the client did not do the attacker's bidding.
    assertTrue(elapsedMs < 30_000,
        "rejection must happen before the PBKDF2 work, took " + elapsedMs + "ms");
  }

  /**
   * The rejection must fire off the default value too, not just when the property is set
   * explicitly: users who never heard of this CVE are the ones who need protecting.
   */
  @Test
  void testMaliciousServerRejectedWithDefaultLimit() {
    PSQLException ex = assertThrows(PSQLException.class,
        () -> runFakeScramHandshakeWithDefaultLimit(DEFAULT_LIMIT + 1));
    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState());
    // A malformed server-first-message is rejected with the same type and SQLState, so without
    // this the test could pass without the iteration guard ever running.
    String message = ex.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("exceeds the client-side limit"), "unexpected message: " + message);
  }

  /** An iteration count exactly on the limit is legitimate and must be honoured. */
  @Test
  void testIterationCountOnTheLimitIsAccepted() {
    assertDoesNotThrow(() -> runFakeScramHandshake(4096, 4096));
  }

  /** Ordinary iteration counts must not regress into a rejection. */
  @Test
  void testTypicalIterationCountIsAccepted() {
    assertDoesNotThrow(() -> runFakeScramHandshake(4096, DEFAULT_LIMIT));
  }

  /** Zero is the documented escape hatch and turns the check off entirely. */
  @Test
  void testZeroDisablesTheCheck() {
    assertDoesNotThrow(() -> runFakeScramHandshake(DEFAULT_LIMIT * 2, 0),
        "scramMaxIterations=0 must disable the ceiling");
  }

  // ---------------------------------------------------------------------------
  // End to end against the real server
  // ---------------------------------------------------------------------------

  /**
   * The same attack expressed through a real connection: the server stores a verifier with a high
   * iteration count and advertises it during authentication.
   */
  @Test
  void testHighServerIterationsRejectedEndToEnd() throws Exception {
    assumeTrue(TestUtil.haveMinimumServerVersion(con, ServerVersion.v16),
        "scram_iterations requires PostgreSQL 16 or later");
    createRoleWithIterations(250_000);

    Properties props = new Properties();
    PGProperty.USER.set(props, ROLE_NAME);
    PGProperty.PASSWORD.set(props, "s3cret");

    SQLException ex = assertThrows(SQLException.class,
        () -> DriverManager.getConnection(TestUtil.getURL(), props),
        "a verifier with 250000 iterations exceeds the default ceiling of " + DEFAULT_LIMIT);
    assertEquals(PSQLState.CONNECTION_REJECTED.getState(), ex.getSQLState());
    String message = ex.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("exceeds the client-side limit"), "unexpected message: " + message);
  }

  /** Raising the property lets a trusted server keep using its expensive verifier. */
  @Test
  void testHighServerIterationsAllowedWhenLimitRaisedEndToEnd() throws Exception {
    assumeTrue(TestUtil.haveMinimumServerVersion(con, ServerVersion.v16),
        "scram_iterations requires PostgreSQL 16 or later");
    createRoleWithIterations(250_000);

    Properties props = new Properties();
    PGProperty.USER.set(props, ROLE_NAME);
    PGProperty.PASSWORD.set(props, "s3cret");
    PGProperty.SCRAM_MAX_ITERATIONS.set(props, 250_000);

    try (Connection c = DriverManager.getConnection(TestUtil.getURL(), props);
        Statement stmt = c.createStatement();
        ResultSet rs = stmt.executeQuery("SELECT current_user")) {
      assertTrue(rs.next());
      assertEquals(ROLE_NAME, rs.getString(1));
    }
  }

  /** Zero disables the check on a real connection as well. */
  @Test
  void testZeroDisablesTheCheckEndToEnd() throws Exception {
    assumeTrue(TestUtil.haveMinimumServerVersion(con, ServerVersion.v16),
        "scram_iterations requires PostgreSQL 16 or later");
    createRoleWithIterations(250_000);

    Properties props = new Properties();
    PGProperty.USER.set(props, ROLE_NAME);
    PGProperty.PASSWORD.set(props, "s3cret");
    PGProperty.SCRAM_MAX_ITERATIONS.set(props, 0);

    try (Connection c = DriverManager.getConnection(TestUtil.getURL(), props)) {
      assertTrue(c.isValid(10));
    }
  }

  /** A server-default verifier must still authenticate with the property untouched. */
  @Test
  void testDefaultIterationsStillConnectEndToEnd() throws Exception {
    createRole();

    Properties props = new Properties();
    PGProperty.USER.set(props, ROLE_NAME);
    PGProperty.PASSWORD.set(props, "s3cret");

    try (Connection c = DriverManager.getConnection(TestUtil.getURL(), props);
        Statement stmt = c.createStatement();
        ResultSet rs = stmt.executeQuery("SELECT current_user")) {
      assertTrue(rs.next());
      assertEquals(ROLE_NAME, rs.getString(1));
    }
  }

  /** A negative ceiling is nonsense and must be reported rather than silently ignored. */
  @Test
  void testNegativeLimitIsRejected() throws Exception {
    createRole();

    Properties props = new Properties();
    PGProperty.USER.set(props, ROLE_NAME);
    PGProperty.PASSWORD.set(props, "s3cret");
    PGProperty.SCRAM_MAX_ITERATIONS.set(props, -1);

    SQLException ex = assertThrows(SQLException.class,
        () -> DriverManager.getConnection(TestUtil.getURL(), props));
    assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), ex.getSQLState());
    String message = ex.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("must be a non-negative integer"), "unexpected message: " + message);
  }

  /** A non-numeric value must surface as a parameter error, not a NumberFormatException. */
  @Test
  void testNonNumericLimitIsRejected() throws Exception {
    createRole();

    Properties props = new Properties();
    PGProperty.USER.set(props, ROLE_NAME);
    PGProperty.PASSWORD.set(props, "s3cret");
    props.setProperty(PGProperty.SCRAM_MAX_ITERATIONS.getName(), "lots");

    SQLException ex = assertThrows(SQLException.class,
        () -> DriverManager.getConnection(TestUtil.getURL(), props));
    assertEquals(PSQLState.INVALID_PARAMETER_VALUE.getState(), ex.getSQLState());
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  private void createRole() throws SQLException {
    assumeTrue(TestUtil.haveMinimumServerVersion(con, ServerVersion.v10),
        "SCRAM authentication requires PostgreSQL 10 or later");
    try (Statement stmt = con.createStatement()) {
      stmt.execute("SET password_encryption='scram-sha-256'");
      stmt.execute("DROP ROLE IF EXISTS " + ROLE_NAME);
      stmt.execute("CREATE ROLE " + ROLE_NAME + " WITH LOGIN PASSWORD 's3cret'");
    }
  }

  private void createRoleWithIterations(int iterations) throws SQLException {
    try (Statement stmt = con.createStatement()) {
      stmt.execute("SET password_encryption='scram-sha-256'");
      stmt.execute("SET scram_iterations=" + iterations);
      stmt.execute("DROP ROLE IF EXISTS " + ROLE_NAME);
      stmt.execute("CREATE ROLE " + ROLE_NAME + " WITH LOGIN PASSWORD 's3cret'");
      stmt.execute("RESET scram_iterations");
    }
    // Make sure the server really did store the inflated iteration count, otherwise the test
    // would pass for the wrong reason.
    try (Statement stmt = con.createStatement();
        ResultSet rs = stmt.executeQuery(
            "SELECT rolpassword FROM pg_authid WHERE rolname = '" + ROLE_NAME + "'")) {
      assertTrue(rs.next());
      String verifier = rs.getString(1);
      assertNotNull(verifier);
      assertTrue(verifier.startsWith("SCRAM-SHA-256$" + iterations + ":"),
          "server did not store the requested iteration count: " + verifier);
    }
  }

  /**
   * Drives {@link org.postgresql.jre7.sasl.ScramAuthenticator} against a socket on which this
   * method itself plays the server, using the constructor that takes an explicit ceiling.
   */
  private void runFakeScramHandshake(int advertisedIterations, int maxIterations) throws Exception {
    runFakeScramHandshake(advertisedIterations, maxIterations, false);
  }

  /** Same, but exercising the pre-fix three argument constructor, which must apply the default. */
  private void runFakeScramHandshakeWithDefaultLimit(int advertisedIterations) throws Exception {
    runFakeScramHandshake(advertisedIterations, -1, true);
  }

  private void runFakeScramHandshake(int advertisedIterations, int maxIterations,
      boolean useDeprecatedConstructor) throws Exception {
    InetAddress loopback = InetAddress.getByName("127.0.0.1");
    // A backlog of one lets the client connect before accept() is called, so the whole exchange
    // can run on this thread with no cross-thread handoff to get wrong.
    try (ServerSocket serverSocket = new ServerSocket(0, 1, loopback)) {
      serverSocket.setSoTimeout(30_000);
      HostSpec hostSpec = new HostSpec(loopback.getHostAddress(), serverSocket.getLocalPort());

      PGStream pgStream = new PGStream(new PlainSocketFactory(), hostSpec, 30_000);
      try (Socket server = serverSocket.accept()) {
        server.setSoTimeout(30_000);
        DataInputStream serverIn = new DataInputStream(server.getInputStream());
        DataOutputStream serverOut = new DataOutputStream(server.getOutputStream());

        // AuthenticationSASL body: the advertised mechanism list, terminated by an empty entry.
        serverOut.write("SCRAM-SHA-256".getBytes(StandardCharsets.UTF_8));
        serverOut.write(0);
        serverOut.write(0);
        serverOut.flush();

        org.postgresql.jre7.sasl.ScramAuthenticator authenticator = useDeprecatedConstructor
            ? new org.postgresql.jre7.sasl.ScramAuthenticator("nobody", "s3cret", pgStream)
            : new org.postgresql.jre7.sasl.ScramAuthenticator("nobody", "s3cret", pgStream,
                maxIterations);

        authenticator.processServerMechanismsAndInit();
        authenticator.sendScramClientFirstMessage();

        String clientNonce = readClientNonce(serverIn);

        // Forge a well formed server-first-message carrying the attacker's iteration count. The
        // nonce has to extend the client's, otherwise the SCRAM library rejects the message before
        // the iteration count is ever looked at and the test would prove nothing.
        String salt = Base64.getEncoder().encodeToString("0123456789abcdef".getBytes(
            StandardCharsets.UTF_8));
        String serverFirstMessage = "r=" + clientNonce + "evilServerNonce"
            + ",s=" + salt
            + ",i=" + advertisedIterations;
        byte[] serverFirstBytes = serverFirstMessage.getBytes(StandardCharsets.UTF_8);
        serverOut.write(serverFirstBytes);
        serverOut.flush();

        authenticator.processServerFirstMessage(serverFirstBytes.length);
      } finally {
        try {
          pgStream.close();
        } catch (IOException ignore) {
          // the fake server is going away anyway
        }
      }
    }
  }

  /**
   * Consumes the SASLInitialResponse the driver just sent and returns the client nonce out of the
   * client-first-message.
   */
  private static String readClientNonce(DataInputStream serverIn) throws IOException {
    int type = serverIn.readUnsignedByte();
    assertEquals('p', type, "expected a SASLInitialResponse message");
    serverIn.readInt(); // total message length, already implied by the fields below
    StringBuilder mechanism = new StringBuilder();
    for (int b = serverIn.readUnsignedByte(); b != 0; b = serverIn.readUnsignedByte()) {
      mechanism.append((char) b);
    }
    assertEquals("SCRAM-SHA-256", mechanism.toString());
    byte[] clientFirstMessage = new byte[serverIn.readInt()];
    serverIn.readFully(clientFirstMessage);

    String clientFirst = new String(clientFirstMessage, StandardCharsets.UTF_8);
    int nonceAt = clientFirst.indexOf(",r=");
    assertTrue(nonceAt >= 0, "no client nonce in " + clientFirst);
    return clientFirst.substring(nonceAt + 3);
  }

  /**
   * {@link PGStream} insists on a {@link SocketFactory}; the platform default would do except that
   * it is convenient to keep this explicit about creating plain, unconnected sockets.
   */
  private static class PlainSocketFactory extends SocketFactory {
    @Override
    public Socket createSocket() throws IOException {
      return new Socket();
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
      return new Socket(host, port);
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localAddress, int localPort)
        throws IOException {
      return new Socket(host, port, localAddress, localPort);
    }

    @Override
    public Socket createSocket(InetAddress address, int port) throws IOException {
      return new Socket(address, port);
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
        int localPort) throws IOException {
      return new Socket(address, port, localAddress, localPort);
    }
  }
}
