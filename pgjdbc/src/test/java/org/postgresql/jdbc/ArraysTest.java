/*
 * Copyright (c) 2018, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.jdbc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import org.postgresql.core.Oid;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.Test;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

public class ArraysTest {

  @Test(expected = PSQLException.class)
  public void testNonArrayNotSupported() throws Exception {
    ArrayEncoding.getArrayEncoder("asdflkj");
  }

  @Test(expected = PSQLException.class)
  public void testNoByteArray() throws Exception {
    ArrayEncoding.getArrayEncoder(new byte[] {});
  }

  @Test(expected = SQLFeatureNotSupportedException.class)
  public void testBinaryNotSupported() throws Exception {
    final ArrayEncoding.ArrayEncoder<BigDecimal[]> support = ArrayEncoding.getArrayEncoder(new BigDecimal[] {});

    assertFalse(support.supportBinaryRepresentation(Oid.FLOAT8_ARRAY));

    support.toBinaryRepresentation(null, new BigDecimal[] { BigDecimal.valueOf(3) }, Oid.FLOAT8_ARRAY);
  }

  @Test
  public void rectangularTextArrayIsDecoded() throws SQLException {
    assertArrayEquals(new String[][] {{"a", null}, {"", "d"}},
        readTextArray(1, 0, "{{a,NULL},{\"\",d}}"));
    assertArrayEquals(new String[][][] {{{"1", "2"}, {"3", "4"}}, {{"5", "6"}, {"7", "8"}}},
        readTextArray(1, 0, "{{{1,2},{3,4}},{{5,6},{7,8}}}"));
    assertArrayEquals(new String[][] {{"c", "d"}},
        readTextArray(2, 1, "{{a,b},{c,d}}"));
    assertArrayEquals(new String[][] {{}, {}},
        readTextArray(1, 0, "{{},{}}"));
  }

  @Test
  public void jaggedTextArrayIsRejected() {
    PSQLException e = assertThrows(PSQLException.class,
        () -> readTextArray(1, 0, "{{a,b,c,d,e,f,g,h,i,j},{}}"));
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState());
  }

  @Test
  public void sparseTextArrayCannotRequestHugeAllocation() {
    // Less than a megabyte of text whose first sub-array asks for a 100000 x 100000 array
    StringBuilder sb = new StringBuilder("{{");
    for (int i = 0; i < 100000; i++) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append('1');
    }
    sb.append('}');
    for (int i = 1; i < 100000; i++) {
      sb.append(",{}");
    }
    sb.append('}');
    String value = sb.toString();

    PSQLException e = assertThrows(PSQLException.class, () -> readTextArray(1, 0, value));
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState());
  }

  @Test
  public void deepSparseTextArrayCannotRequestHugeAllocation() {
    // Six levels of 40 entries where only the first sub-array of each level is filled: under a
    // kilobyte of text that would need 40^6 elements
    String value = "{1";
    for (int i = 1; i < 40; i++) {
      value += ",1";
    }
    value += "}";
    for (int level = 1; level < 6; level++) {
      StringBuilder sb = new StringBuilder("{").append(value);
      for (int i = 1; i < 40; i++) {
        sb.append(",{}");
      }
      value = sb.append('}').toString();
    }
    String array = value;

    PSQLException e = assertThrows(PSQLException.class, () -> readTextArray(1, 0, array));
    assertEquals(PSQLState.DATA_ERROR.getState(), e.getSQLState());
  }

  private static Object[] readTextArray(int index, int count, String value) throws SQLException {
    ArrayDecoding.PgArrayList list = ArrayDecoding.buildArrayList(value, ',');
    return (Object[]) ArrayDecoding.readStringArray(index, count, Oid.TEXT, list, null);
  }
}
