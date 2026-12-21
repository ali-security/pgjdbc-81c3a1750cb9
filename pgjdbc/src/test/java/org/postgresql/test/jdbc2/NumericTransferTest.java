/*
 * Copyright (c) 2020, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.postgresql.PGProperty;
import org.postgresql.core.Oid;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Properties;

@RunWith(Parameterized.class)
public class NumericTransferTest extends BaseTest4 {
  public NumericTransferTest(BinaryMode binaryMode) {
    setBinaryMode(binaryMode);
  }

  @Override
  protected void updateProperties(Properties props) {
    super.updateProperties(props);
    PGProperty.BINARY_TRANSFER_ENABLE.set(props, Oid.NUMERIC);
  }

  @Parameterized.Parameters(name = "binary = {0}")
  public static Iterable<Object[]> data() {
    Collection<Object[]> ids = new ArrayList<Object[]>();
    for (BinaryMode binaryMode : BinaryMode.values()) {
      ids.add(new Object[]{binaryMode});
    }
    return ids;
  }

  @Test
  public void receive100000() throws SQLException {
    Statement statement = con.createStatement();
    for (String sign : new String[]{"", "-"}) {
      for (int i = 0; i < 100; i++) {
        final String sql = "SELECT " + sign + "1E+" + i + "::numeric";
        ResultSet rs = statement.executeQuery(sql);
        rs.next();
        if (i == 0) {
          final String expected = sign + "1";
          assertEquals("getString for " + sql, expected, rs.getString(1));
          assertEquals("getBigDecimal for " + sql, expected, rs.getBigDecimal(1).toString());
        } else {
          final String expected = sign + String.format("1%0" + i + "d", 0);
          assertEquals("getString for " + sql, expected, rs.getString(1));
          assertEquals("getBigDecimal for " + sql, expected, rs.getBigDecimal(1).toString());
        }
        rs.close();
      }
    }
    statement.close();
  }

  @Test
  public void sendReceive100000() throws SQLException {
    PreparedStatement statement = con.prepareStatement("select ?::numeric");
    for (String sign : new String[]{"", "-"}) {
      for (int i = 0; i < 100; i++) {
        final String expected = sign + (i == 0 ? 1 : String.format("1%0" + i + "d", 0));
        statement.setBigDecimal(1, new BigDecimal(expected));
        ResultSet rs = statement.executeQuery();
        rs.next();
        assertEquals("getString for " + expected, expected, rs.getString(1));
        assertEquals("getBigDecimal for " + expected, expected, rs.getBigDecimal(1).toString());
        rs.close();
      }
    }
    statement.close();
  }

  /**
   * The binary numeric format holds the scale in 14 bits and the weight in a signed short. Values
   * outside that range used to be sent with the scale or weight truncated to 16 bits, so the server
   * silently received a different number: 42E+262144 arrived as 42 and 1E-65538 as 0.00. Such a
   * value must reach the server unchanged, or the server must reject it.
   */
  @Test
  public void sendValueOutsideBinaryRange() throws SQLException {
    BigDecimal[] values = {
        new BigDecimal(BigInteger.valueOf(42), -262144),
        new BigDecimal(BigInteger.valueOf(-42), -262144),
        new BigDecimal(BigInteger.ONE, -131072),
        new BigDecimal(BigInteger.ONE, 65538),
        new BigDecimal(BigInteger.valueOf(42), 65536),
        new BigDecimal(BigInteger.ONE, 16384),
    };
    try (PreparedStatement ps = con.prepareStatement("select ?::numeric")) {
      for (BigDecimal value : values) {
        ps.setBigDecimal(1, value);
        BigDecimal actual;
        try (ResultSet rs = ps.executeQuery()) {
          assertTrue(rs.next());
          actual = rs.getBigDecimal(1);
        } catch (SQLException e) {
          // numeric cannot hold the value, so the server reports a data exception
          assertNotNull("SQLState for " + value, e.getSQLState());
          assertEquals("SQLState class for " + value + ": " + e, "22",
              e.getSQLState().substring(0, 2));
          continue;
        }
        assertEquals("server received " + actual + " instead of " + value, 0,
            value.compareTo(actual));
      }
    }
  }

  @Test
  public void sendReceiveLargestBinaryScaleAndWeight() throws SQLException {
    // Simple mode sends the value as text, e.g. 1E-16383, and older servers reject such exponents
    assumeNotSimpleQueryMode();
    BigDecimal[] values = {
        new BigDecimal(BigInteger.ONE, 16383),
        new BigDecimal(BigInteger.valueOf(-123456789), 16383),
        new BigDecimal(BigInteger.ONE, -131071),
    };
    try (PreparedStatement ps = con.prepareStatement("select ?::numeric")) {
      for (BigDecimal value : values) {
        ps.setBigDecimal(1, value);
        try (ResultSet rs = ps.executeQuery()) {
          assertTrue(rs.next());
          BigDecimal actual = rs.getBigDecimal(1);
          assertEquals("server received " + actual + " instead of " + value, 0,
              value.compareTo(actual));
        }
      }
    }
  }
}
