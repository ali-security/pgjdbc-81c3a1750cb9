/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.copy.CopyIn;
import org.postgresql.copy.CopyOperation;
import org.postgresql.core.PGStream;
import org.postgresql.util.HostSpec;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.util.Properties;

import javax.net.SocketFactory;

/**
 * A server, or anyone in the middle of an unverified connection, decides what the driver reads.
 * The driver must not spend unbounded memory or time on messages the server can repeat at will.
 *
 * <p>The server side is a loopback socket that is accepted on the test thread and gets its whole
 * script written before the driver reads it, so no thread is started.</p>
 */
class ServerMessageResourceTest {

  @Test
  void cancelCopyStopsAfterSecondFailure() throws Exception {
    Script script = startup("14.0").readyForQuery();
    script.copyInResponse();
    // A backend answers CopyFail with one ErrorResponse and ReadyForQuery. Every CopyData sent
    // during a COPY FROM STDIN fails one round of the cancel loop instead.
    for (int i = 0; i < 1000; i++) {
      script.copyData();
    }

    try (FakeServer server = new FakeServer(script)) {
      QueryExecutorImpl executor = server.connect();
      try {
        CopyOperation op = executor.startCopy("COPY t FROM STDIN", true);
        assertTrue(op instanceof CopyIn, () -> "COPY FROM STDIN must start a CopyIn, got " + op);

        SQLException e = assertThrows(SQLException.class, ((CopyIn) op)::cancelCopy);
        assertEquals(PSQLState.COMMUNICATION_ERROR.getState(), e.getSQLState(),
            () -> "The cancel must stop at the second failure, got " + e);
        assertTrue(e.getMessage().contains("2"),
            () -> "The cancel must stop at the second failure, got " + e);
        assertTrue(executor.isClosed(),
            "A connection whose CopyFail got more than one failure cannot be trusted any more");
      } finally {
        executor.close();
      }
    }
  }

  @Test
  void unknownServerVersionIsParsedOnce() throws Exception {
    // "00.0" parses to 0, the same value that used to mean "not parsed yet"
    try (FakeServer server = new FakeServer(startup("00.0").readyForQuery())) {
      QueryExecutorImpl executor = server.connect();
      try {
        assertEquals(0, executor.getServerVersionNum());
        // A cached value does not look at the version string again
        executor.setServerVersion("14.1");
        assertEquals(0, executor.getServerVersionNum(),
            "A server version that parses to 0 must be cached rather than parsed on every call");
      } finally {
        executor.close();
      }
    }
  }

  @Test
  void knownServerVersionIsParsedOnce() throws Exception {
    try (FakeServer server = new FakeServer(startup("14.1").readyForQuery())) {
      QueryExecutorImpl executor = server.connect();
      try {
        assertEquals(140001, executor.getServerVersionNum());
        executor.setServerVersion("15.2");
        assertEquals(140001, executor.getServerVersionNum());
      } finally {
        executor.close();
      }
    }
  }

  @Test
  void serverNoticeDoesNotRecordStackTrace() throws Exception {
    Script script = startup("14.0");
    script.notice("server notice");
    script.readyForQuery();

    try (FakeServer server = new FakeServer(script)) {
      QueryExecutorImpl executor = server.connect();
      try {
        SQLWarning warning = executor.getWarnings();
        assertNotNull(warning, "The notice sent during startup must be reported as a warning");
        assertEquals("server notice", warning.getMessage());
        assertEquals(0, warning.getStackTrace().length,
            "A server notice must not record the stack of the thread that read it");
      } finally {
        executor.close();
      }
    }
  }

  private static Script startup(String serverVersion) throws IOException {
    Script script = new Script();
    script.parameterStatus("server_version", serverVersion);
    script.parameterStatus("client_encoding", "UTF8");
    script.parameterStatus("DateStyle", "ISO, MDY");
    script.parameterStatus("integer_datetimes", "on");
    script.parameterStatus("standard_conforming_strings", "on");
    script.backendKeyData();
    return script;
  }

  /**
   * Backend messages, written to the driver in one go.
   */
  private static final class Script {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final DataOutputStream out = new DataOutputStream(bytes);

    Script parameterStatus(String name, String value) throws IOException {
      byte[] n = name.getBytes(StandardCharsets.UTF_8);
      byte[] v = value.getBytes(StandardCharsets.UTF_8);
      out.writeByte('S');
      out.writeInt(4 + n.length + 1 + v.length + 1);
      out.write(n);
      out.writeByte(0);
      out.write(v);
      out.writeByte(0);
      return this;
    }

    Script backendKeyData() throws IOException {
      out.writeByte('K');
      out.writeInt(12);
      out.writeInt(4242);
      out.writeInt(2424);
      return this;
    }

    Script readyForQuery() throws IOException {
      out.writeByte('Z');
      out.writeInt(5);
      out.writeByte('I');
      return this;
    }

    Script notice(String message) throws IOException {
      byte[] fields = ("SWARNING\0VWARNING\0C01000\0M" + message + "\0\0")
          .getBytes(StandardCharsets.UTF_8);
      out.writeByte('N');
      out.writeInt(4 + fields.length);
      out.write(fields);
      return this;
    }

    Script copyInResponse() throws IOException {
      out.writeByte('G');
      out.writeInt(4 + 1 + 2 + 2);
      out.writeByte(0); // text format
      out.writeShort(1); // one column
      out.writeShort(0); // text column
      return this;
    }

    Script copyData() throws IOException {
      out.writeByte('d');
      out.writeInt(4 + 1);
      out.writeByte('x');
      return this;
    }

    byte[] toByteArray() throws IOException {
      out.flush();
      return bytes.toByteArray();
    }
  }

  /**
   * A loopback connection whose backend end gets the whole script before the driver reads it, and
   * then ends its output.
   */
  private static final class FakeServer implements AutoCloseable {
    private final ServerSocket server;
    private final Socket client;
    private final Socket backend;

    FakeServer(Script script) throws IOException {
      InetAddress loopback = InetAddress.getByName("127.0.0.1");
      ServerSocket server = new ServerSocket(0, 1, loopback);
      Socket client = new Socket();
      Socket backend = null;
      try {
        server.setSoTimeout(10000);
        client.connect(new InetSocketAddress(loopback, server.getLocalPort()), 10000);
        client.setSoTimeout(10000);
        backend = server.accept();
        OutputStream out = backend.getOutputStream();
        out.write(script.toByteArray());
        out.flush();
        backend.shutdownOutput();
      } catch (IOException | RuntimeException e) {
        closeQuietly(backend, e);
        closeQuietly(client, e);
        closeQuietly(server, e);
        throw e;
      }
      this.server = server;
      this.client = client;
      this.backend = backend;
    }

    QueryExecutorImpl connect() throws IOException, SQLException {
      final Socket socket = client;
      SocketFactory socketFactory = new SocketFactory() {
        @Override
        public Socket createSocket() {
          return socket;
        }

        @Override
        public Socket createSocket(String host, int port) {
          throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
          throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(InetAddress host, int port) {
          throw new UnsupportedOperationException();
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
            int localPort) {
          throw new UnsupportedOperationException();
        }
      };
      PGStream pgStream =
          new PGStream(socketFactory, new HostSpec("127.0.0.1", server.getLocalPort()), 10000);
      try {
        return new QueryExecutorImpl(pgStream, 0, new Properties());
      } catch (IOException | SQLException | RuntimeException e) {
        closeQuietly(pgStream, e);
        throw e;
      }
    }

    @Override
    public void close() throws IOException {
      try {
        backend.close();
      } finally {
        try {
          client.close();
        } finally {
          server.close();
        }
      }
    }

    private static void closeQuietly(AutoCloseable closeable, Exception e) {
      if (closeable == null) {
        return;
      }
      try {
        closeable.close();
      } catch (Exception suppressed) {
        e.addSuppressed(suppressed);
      }
    }
  }
}
