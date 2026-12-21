/*
 * Copyright (c) 2020, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * Tests unusual binary representations of numeric values.
 * @author Brett Okken
 */
public class UnusualBigDecimalByteConverterTest {

  /**
   * Typically a number < 1 would have sections of leading '0' values represented in weight
   * rather than including as short values.
   */
  @Test
  public void test_4_leading_0() {
    //len 2
    //weight -1
    //scale 5
    final byte[] data = new byte[] {0, 2, -1, -1, 0, 0, 0, 5, 0, 0, 23, 112};
    final BigDecimal actual = (BigDecimal) ByteConverter.numeric(data);
    assertEquals(new BigDecimal("0.00006"), actual);
  }

  /**
   * The binary format stores the scale in 14 bits. A larger scale used to be truncated to its low
   * 16 bits, so 1E-65538 was sent with scale 2, i.e. as 0.00.
   */
  @Test
  public void scaleAboveBinaryLimitIsRejected() {
    assertScaleRejected(new BigDecimal(BigInteger.ONE, 16384));
    assertScaleRejected(new BigDecimal(BigInteger.ONE, 65538));
    assertScaleRejected(new BigDecimal(BigInteger.valueOf(-42), 65536 + 3));
    assertScaleRejected(new BigDecimal(BigInteger.ONE, Integer.MAX_VALUE));
    // zero takes a shortcut path that also writes the scale
    assertScaleRejected(new BigDecimal(BigInteger.ZERO, 65536));
    // a value whose fraction is all zeros is still sent with its scale
    assertScaleRejected(BigDecimal.ONE.setScale(65536 + 3));
  }

  @Test
  public void largestBinaryScaleRoundTrips() {
    assertRoundTrip(new BigDecimal(BigInteger.ONE, 16383));
    assertRoundTrip(new BigDecimal(BigInteger.valueOf(-123456789), 16383));
    assertRoundTrip(new BigDecimal(BigInteger.ZERO, 16383));
  }

  /**
   * The binary format stores the weight in a signed short. A larger weight used to be truncated
   * to its low 16 bits, so 42E+262144 (weight 65536) was sent with weight 0, i.e. as 42.
   */
  @Test
  public void weightAboveBinaryLimitIsRejected() {
    assertWeightRejected(new BigDecimal(BigInteger.valueOf(42), -262144));
    assertWeightRejected(new BigDecimal(BigInteger.valueOf(-42), -262144));
    assertWeightRejected(new BigDecimal(BigInteger.ONE, -131072));
    assertWeightRejected(new BigDecimal(BigInteger.ONE, Integer.MIN_VALUE));
  }

  @Test
  public void largestBinaryWeightRoundTrips() {
    final BigDecimal value = new BigDecimal(BigInteger.ONE, -131071);
    final byte[] bytes = ByteConverter.numeric(value);
    assertEquals("weight", Short.MAX_VALUE, ByteConverter.int2(bytes, 2));
    final BigDecimal actual = (BigDecimal) ByteConverter.numeric(bytes);
    assertEquals(value + " round trip", 0, value.compareTo(actual));
  }

  private static void assertScaleRejected(final BigDecimal value) {
    IllegalArgumentException e = assertThrows(value.toString(), IllegalArgumentException.class,
        () -> ByteConverter.numeric(value));
    assertEquals("invalid scale for binary \"numeric\" value", e.getMessage());
  }

  private static void assertWeightRejected(final BigDecimal value) {
    IllegalArgumentException e = assertThrows(value.toString(), IllegalArgumentException.class,
        () -> ByteConverter.numeric(value));
    assertEquals("invalid weight for binary \"numeric\" value", e.getMessage());
  }

  private static void assertRoundTrip(BigDecimal value) {
    final byte[] bytes = ByteConverter.numeric(value);
    assertEquals("scale", value.scale(), ByteConverter.int2(bytes, 6));
    final BigDecimal actual = (BigDecimal) ByteConverter.numeric(bytes);
    assertEquals(value + " round trip", value, actual);
  }
}
