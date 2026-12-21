/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.gss;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.ietf.jgss.GSSContext;
import org.ietf.jgss.MessageProp;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Checks that {@link GSSInputStream} rejects GSS tokens that are replayed, reordered, missing or
 * not encrypted, that {@link GSSOutputStream} never sends a token without confidentiality, and
 * that the flags unwrap reports for incoming tokens do not leak into outgoing wrap calls.
 */
class GSSStreamsTest {

  private static final String OUT_OF_SEQUENCE = "Backend sent a GSS packet out of sequence.";
  private static final String NOT_ENCRYPTED = "Backend sent a GSS packet that is not encrypted.";
  private static final String NO_CONFIDENTIALITY =
      "Outgoing GSS message would not use confidentiality.";

  @Test
  void readReturnsEncryptedInSequenceToken() throws IOException {
    FakeGssContext gss = new FakeGssContext();
    GSSInputStream in = inputStream(gss, new MessageProp(0, true));

    byte[] buf = new byte[payload().length];
    assertEquals(buf.length, in.read(buf, 0, buf.length));
    assertArrayEquals(payload(), buf);
  }

  @Test
  void readRejectsDuplicateToken() {
    FakeGssContext gss = new FakeGssContext();
    gss.duplicate = true;
    assertReadFails(gss, OUT_OF_SEQUENCE);
  }

  @Test
  void readRejectsOldToken() {
    FakeGssContext gss = new FakeGssContext();
    gss.old = true;
    assertReadFails(gss, OUT_OF_SEQUENCE);
  }

  @Test
  void readRejectsUnsequencedToken() {
    FakeGssContext gss = new FakeGssContext();
    gss.unseq = true;
    assertReadFails(gss, OUT_OF_SEQUENCE);
  }

  @Test
  void readRejectsTokenAfterGap() {
    FakeGssContext gss = new FakeGssContext();
    gss.gap = true;
    assertReadFails(gss, OUT_OF_SEQUENCE);
  }

  @Test
  void readRejectsTokenWithoutConfidentiality() {
    FakeGssContext gss = new FakeGssContext();
    gss.unwrapPrivacy = false;
    assertReadFails(gss, NOT_ENCRYPTED);
  }

  @Test
  void flushWrapsWithConfidentiality() throws IOException {
    FakeGssContext gss = new FakeGssContext();
    ByteArrayOutputStream wire = new ByteArrayOutputStream();
    GSSOutputStream out = new GSSOutputStream(wire, gss.context(), new MessageProp(0, true), 16384);

    out.write(payload());
    out.flush();

    assertArrayEquals(frame(payload()), wire.toByteArray());
    assertEquals(Collections.singletonList(true), gss.wrapRequestedPrivacy);
  }

  @Test
  void flushRejectsWrapWithoutConfidentiality() throws IOException {
    FakeGssContext gss = new FakeGssContext();
    gss.wrapPrivacy = false;
    ByteArrayOutputStream wire = new ByteArrayOutputStream();
    GSSOutputStream out = new GSSOutputStream(wire, gss.context(), new MessageProp(0, true), 16384);

    out.write(payload());
    IOException e = assertThrows(IOException.class, out::flush);
    assertEquals(NO_CONFIDENTIALITY, e.getMessage());
    assertEquals(0, wire.size(), "a token without confidentiality must not be sent");
  }

  @Test
  void unwrapWithoutConfidentialityDoesNotDowngradeWrap() throws IOException {
    // PGStream passes the same MessageProp to both streams
    MessageProp shared = new MessageProp(0, true);
    FakeGssContext gss = new FakeGssContext();
    gss.unwrapPrivacy = false;
    GSSInputStream in = inputStream(gss, shared);
    ByteArrayOutputStream wire = new ByteArrayOutputStream();
    GSSOutputStream out = new GSSOutputStream(wire, gss.context(), shared, 16384);

    byte[] buf = new byte[payload().length];
    assertThrows(IOException.class, () -> in.read(buf, 0, buf.length));
    out.write(payload());
    out.flush();

    assertEquals(Collections.singletonList(true), gss.wrapRequestedPrivacy,
        "wrap must still request confidentiality");
    assertArrayEquals(frame(payload()), wire.toByteArray());
  }

  @Test
  void unwrapDoesNotChangeMessagePropUsedForWrap() throws IOException {
    // PGStream passes the same MessageProp to both streams
    MessageProp shared = new MessageProp(0, true);
    FakeGssContext gss = new FakeGssContext();
    gss.unwrapQop = 1;
    GSSInputStream in = inputStream(gss, shared);
    ByteArrayOutputStream wire = new ByteArrayOutputStream();
    GSSOutputStream out = new GSSOutputStream(wire, gss.context(), shared, 16384);

    byte[] buf = new byte[payload().length];
    assertEquals(buf.length, in.read(buf, 0, buf.length));
    assertEquals(1, shared.getQOP(), "unwrap reports the QOP of the incoming token");
    out.write(payload());
    out.flush();

    assertEquals(Collections.singletonList(0), gss.wrapRequestedQop,
        "wrap must use the QOP the stream was created with");
    assertEquals(Collections.singletonList(true), gss.wrapRequestedPrivacy);
    assertNotSame(shared, gss.wrapProps.get(0),
        "wrap must not use the MessageProp that unwrap writes to");
  }

  private static void assertReadFails(FakeGssContext gss, String message) {
    GSSInputStream in = inputStream(gss, new MessageProp(0, true));

    byte[] buf = new byte[payload().length];
    IOException e = assertThrows(IOException.class, () -> in.read(buf, 0, buf.length));
    assertEquals(message, e.getMessage());
    assertArrayEquals(new byte[buf.length], buf, "a rejected token must not be returned");
    assertNull(in.unencrypted, "a rejected token must not be kept for later reads");
  }

  private static GSSInputStream inputStream(FakeGssContext gss, MessageProp messageProp) {
    return new GSSInputStream(new ByteArrayInputStream(frame(payload())), gss.context(),
        messageProp);
  }

  private static byte[] payload() {
    return new byte[]{'Q', 0, 0, 0, 13, 'S', 'E', 'L', 'E', 'C', 'T', ' ', '1', 0};
  }

  /**
   * Frames a token the way both streams put it on the wire: a 4-byte length, then the token.
   */
  private static byte[] frame(byte[] token) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(token.length >>> 24);
    out.write(token.length >>> 16);
    out.write(token.length >>> 8);
    out.write(token.length);
    out.write(token, 0, token.length);
    return out.toByteArray();
  }

  /**
   * A {@link GSSContext} whose wrap and unwrap pass the bytes through unchanged and report the
   * configured QOP, privacy and supplementary states in the {@link MessageProp}, as a GSS
   * mechanism does for each token.
   */
  private static final class FakeGssContext implements InvocationHandler {
    boolean wrapPrivacy = true;
    boolean unwrapPrivacy = true;
    int unwrapQop;
    boolean duplicate;
    boolean old;
    boolean unseq;
    boolean gap;
    final List<MessageProp> wrapProps = new ArrayList<>();
    final List<Boolean> wrapRequestedPrivacy = new ArrayList<>();
    final List<Integer> wrapRequestedQop = new ArrayList<>();

    GSSContext context() {
      return (GSSContext) Proxy.newProxyInstance(GSSStreamsTest.class.getClassLoader(),
          new Class<?>[]{GSSContext.class}, this);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      String name = method.getName();
      if (args != null && args.length == 4 && args[0] instanceof byte[]) {
        MessageProp messageProp = (MessageProp) args[3];
        if ("wrap".equals(name)) {
          wrapProps.add(messageProp);
          wrapRequestedPrivacy.add(messageProp.getPrivacy());
          wrapRequestedQop.add(messageProp.getQOP());
          messageProp.setPrivacy(messageProp.getPrivacy() && wrapPrivacy);
          return copy(args);
        }
        if ("unwrap".equals(name)) {
          messageProp.setQOP(unwrapQop);
          messageProp.setPrivacy(unwrapPrivacy);
          messageProp.setSupplementaryStates(duplicate, old, unseq, gap, 0, "");
          return copy(args);
        }
      }
      throw new UnsupportedOperationException(name);
    }

    private static byte[] copy(Object[] args) {
      int off = (Integer) args[1];
      int len = (Integer) args[2];
      return Arrays.copyOfRange((byte[]) args[0], off, off + len);
    }
  }
}
