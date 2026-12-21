/*
 * Copyright (c) 2004, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.util;

import org.postgresql.core.ServerVersion;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

public class ServerVersionTest {
  @Test
  public void versionIncreases() {
    ServerVersion prev = null;
    for (ServerVersion serverVersion : ServerVersion.values()) {
      if (prev != null) {
        Assert.assertTrue(prev + " should be less than " + serverVersion,
            prev.getVersionNum() < serverVersion.getVersionNum());
      }
      prev = serverVersion;
    }
  }

  @Test
  public void testVersions() {
    Assert.assertEquals(ServerVersion.v12.getVersionNum(), ServerVersion.from("12.0").getVersionNum());
    Assert.assertEquals(120004, ServerVersion.from("12.4").getVersionNum());
    Assert.assertEquals(ServerVersion.v11.getVersionNum(), ServerVersion.from("11.0").getVersionNum());
    Assert.assertEquals(110006, ServerVersion.from("11.6").getVersionNum());
    Assert.assertEquals(ServerVersion.v10.getVersionNum(), ServerVersion.from("10.0").getVersionNum());
    Assert.assertTrue(ServerVersion.v9_6.getVersionNum() < ServerVersion.from("9.6.4").getVersionNum());
  }

  @Test
  public void longVersionStringIsParsedFromItsStart() {
    Assert.assertEquals(160001,
        ServerVersion.from("16.1 (Debian 16.1-1.pgdg120+1) on x86_64-pc-linux-gnu").getVersionNum());
    Assert.assertEquals(90401, ServerVersion.from("9.4.1-" + digits(1000000)).getVersionNum());
    Assert.assertEquals(90401, ServerVersion.from("90401").getVersionNum());
  }

  @Test
  public void longDigitRunIsNotParsedInFull() {
    // Loads NumberFormat before the clock starts
    Assert.assertEquals(90401, ServerVersion.from("9.4.1").getVersionNum());
    // The server sends the version string. NumberFormat takes time quadratic in the length of a
    // run of digits, so two million of them would keep the parser busy for many seconds.
    String version = "9.4." + digits(2000000);
    long start = System.nanoTime();
    try {
      ServerVersion.from(version);
      Assert.fail("A minor version part of two million digits must not fit an int");
    } catch (NumberFormatException expected) {
      // expected
    }
    long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    Assert.assertTrue("Parsing a long run of digits took " + millis + " ms", millis < 1000);
  }

  private static String digits(int count) {
    char[] chars = new char[count];
    Arrays.fill(chars, '1');
    return new String(chars);
  }
}
