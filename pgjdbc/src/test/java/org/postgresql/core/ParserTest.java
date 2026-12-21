/*
 * Copyright (c) 2003, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.postgresql.jdbc.EscapeSyntaxCallMode;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

import org.junit.Assert;
import org.junit.Ignore;
import org.junit.Test;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

/**
 * Test cases for the Parser.
 * @author Jeremy Whiting jwhiting@redhat.com
 */
public class ParserTest {

  /**
   * Test to make sure delete command is detected by parser and detected via
   * api. Mix up the case of the command to check detection continues to work.
   */
  @Test
  public void testDeleteCommandParsing() {
    char[] command = new char[6];
    "DELETE".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse upper case command.", Parser.parseDeleteKeyword(command, 0));
    "DelEtE".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseDeleteKeyword(command, 0));
    "deleteE".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseDeleteKeyword(command, 0));
    "delete".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse lower case command.", Parser.parseDeleteKeyword(command, 0));
    "Delete".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseDeleteKeyword(command, 0));
  }

  /**
   * Test UPDATE command parsing.
   */
  @Test
  public void testUpdateCommandParsing() {
    char[] command = new char[6];
    "UPDATE".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse upper case command.", Parser.parseUpdateKeyword(command, 0));
    "UpDateE".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseUpdateKeyword(command, 0));
    "updatE".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseUpdateKeyword(command, 0));
    "Update".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseUpdateKeyword(command, 0));
    "update".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse lower case command.", Parser.parseUpdateKeyword(command, 0));
  }

  /**
   * Test MOVE command parsing.
   */
  @Test
  public void testMoveCommandParsing() {
    char[] command = new char[4];
    "MOVE".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse upper case command.", Parser.parseMoveKeyword(command, 0));
    "mOVe".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseMoveKeyword(command, 0));
    "movE".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseMoveKeyword(command, 0));
    "Move".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseMoveKeyword(command, 0));
    "move".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse lower case command.", Parser.parseMoveKeyword(command, 0));
  }

  /**
   * Test WITH command parsing.
   */
  @Test
  public void testWithCommandParsing() {
    char[] command = new char[4];
    "WITH".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse upper case command.", Parser.parseWithKeyword(command, 0));
    "wITh".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseWithKeyword(command, 0));
    "witH".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseWithKeyword(command, 0));
    "With".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseWithKeyword(command, 0));
    "with".getChars(0, 4, command, 0);
    assertTrue("Failed to correctly parse lower case command.", Parser.parseWithKeyword(command, 0));
  }

  /**
   * Test SELECT command parsing.
   */
  @Test
  public void testSelectCommandParsing() {
    char[] command = new char[6];
    "SELECT".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse upper case command.", Parser.parseSelectKeyword(command, 0));
    "sELect".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseSelectKeyword(command, 0));
    "selecT".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseSelectKeyword(command, 0));
    "Select".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse mixed case command.", Parser.parseSelectKeyword(command, 0));
    "select".getChars(0, 6, command, 0);
    assertTrue("Failed to correctly parse lower case command.", Parser.parseSelectKeyword(command, 0));
  }

  @Test
  public void testEscapeProcessing() throws Exception {
    assertEquals("DATE '1999-01-09'", Parser.replaceProcessing("{d '1999-01-09'}", true, false));
    assertEquals("DATE '1999-01-09'", Parser.replaceProcessing("{D  '1999-01-09'}", true, false));
    assertEquals("TIME '20:00:03'", Parser.replaceProcessing("{t '20:00:03'}", true, false));
    assertEquals("TIME '20:00:03'", Parser.replaceProcessing("{T '20:00:03'}", true, false));
    assertEquals("TIMESTAMP '1999-01-09 20:11:11.123455'", Parser.replaceProcessing("{ts '1999-01-09 20:11:11.123455'}", true, false));
    assertEquals("TIMESTAMP '1999-01-09 20:11:11.123455'", Parser.replaceProcessing("{Ts '1999-01-09 20:11:11.123455'}", true, false));

    assertEquals("user", Parser.replaceProcessing("{fn user()}", true, false));
    assertEquals("cos(1)", Parser.replaceProcessing("{fn cos(1)}", true, false));
    assertEquals("extract(week from DATE '2005-01-24')", Parser.replaceProcessing("{fn week({d '2005-01-24'})}", true, false));

    assertEquals("\"T1\" LEFT OUTER JOIN t2 ON \"T1\".id = t2.id",
            Parser.replaceProcessing("{oj \"T1\" LEFT OUTER JOIN t2 ON \"T1\".id = t2.id}", true, false));

    assertEquals("ESCAPE '_'", Parser.replaceProcessing("{escape '_'}", true, false));

    // nothing should be changed in that case, no valid escape code
    assertEquals("{obj : 1}", Parser.replaceProcessing("{obj : 1}", true, false));
  }

  @Test
  public void testModifyJdbcCall() throws SQLException {
    assertEquals("select * from pack_getValue(?) as result", Parser.modifyJdbcCall("{ ? = call pack_getValue}", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select * from pack_getValue(?,?)  as result", Parser.modifyJdbcCall("{ ? = call pack_getValue(?) }", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select * from pack_getValue(?) as result", Parser.modifyJdbcCall("{ ? = call pack_getValue()}", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select * from pack_getValue(?,?,?,?)  as result", Parser.modifyJdbcCall("{ ? = call pack_getValue(?,?,?) }", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.CALL_IF_NO_RETURN).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.CALL).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.CALL_IF_NO_RETURN).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v9_6.getVersionNum(), 3, EscapeSyntaxCallMode.CALL).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v11.getVersionNum(), 3, EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v11.getVersionNum(), 3, EscapeSyntaxCallMode.CALL_IF_NO_RETURN).getSql());
    assertEquals("call lower(?,?)", Parser.modifyJdbcCall("{ ? = call lower(?)}", true, ServerVersion.v11.getVersionNum(), 3, EscapeSyntaxCallMode.CALL).getSql());
    assertEquals("select * from lower(?,?) as result", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v11.getVersionNum(), 3, EscapeSyntaxCallMode.SELECT).getSql());
    assertEquals("call lower(?,?)", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v11.getVersionNum(), 3, EscapeSyntaxCallMode.CALL_IF_NO_RETURN).getSql());
    assertEquals("call lower(?,?)", Parser.modifyJdbcCall("{call lower(?,?)}", true, ServerVersion.v11.getVersionNum(), 3, EscapeSyntaxCallMode.CALL).getSql());
  }

  @Test
  public void testUnterminatedEscape() throws Exception {
    assertEquals("{oj ", Parser.replaceProcessing("{oj ", true, false));
  }

  /**
   * A brace inside a literal, quoted identifier, dollar quote or comment must not end a JDBC
   * escape, otherwise the rest of the quoted text is processed as SQL (CVE-2026-134841).
   */
  @Test
  public void testEscapeNotEndedByBraceInQuotedText() throws SQLException {
    assertEquals("DATE '}'", Parser.replaceProcessing("{d '}'}", true, false));
    assertEquals("TIME '}'", Parser.replaceProcessing("{t '}'}", true, false));
    assertEquals("TIMESTAMP '}'", Parser.replaceProcessing("{ts '}'}", true, false));
    assertEquals("ESCAPE '}'", Parser.replaceProcessing("{escape '}'}", true, false));
    assertEquals("t1 left join t2 on t2.s = '}'",
        Parser.replaceProcessing("{oj t1 left join t2 on t2.s = '}'}", true, false));
    assertEquals("t1 left join t2 on t2.s = '}'' or ''1''=''1'",
        Parser.replaceProcessing("{oj t1 left join t2 on t2.s = '}'' or ''1''=''1'}", true, true));
    assertEquals("\"t}1\" left join t2 on true",
        Parser.replaceProcessing("{oj \"t}1\" left join t2 on true}", true, false));
    assertEquals("t1 left join t2 on t2.s = $$}$$",
        Parser.replaceProcessing("{oj t1 left join t2 on t2.s = $$}$$}", true, false));
    assertEquals("t1 /* } */ left join t2 on true",
        Parser.replaceProcessing("{oj t1 /* } */ left join t2 on true}", true, false));
    assertEquals("t1 left join t2 on true -- }\n",
        Parser.replaceProcessing("{oj t1 left join t2 on true -- }\n}", true, false));
    // text after the arguments of {fn ...}
    assertEquals("upper('a') || '}'",
        Parser.replaceProcessing("{fn ucase('a') || '}'}", true, false));
    // a JDBC escape inside a literal of an escape is data, not SQL
    assertEquals("t1 left join t2 on t2.s = '}{fn user()}'",
        Parser.replaceProcessing("{oj t1 left join t2 on t2.s = '}{fn user()}'}", true, false));
  }

  /**
   * Dollar quote tags may contain any non-ASCII character, as in the backend, so placeholders and
   * statement separators inside such a dollar quote are not processed (CVE-2026-134841).
   */
  @Test
  public void testDollarQuoteTagWithNonAsciiCharacters() throws SQLException {
    String query = "select $§$ ? ; $§$";
    NativeQuery nativeQuery = parseSingleStatement(query);
    assertEquals(query, nativeQuery.nativeSql);
    assertEquals(0, nativeQuery.bindPositions.length);

    assertEquals(0, parseSingleStatement("select $ $ ? $ $").bindPositions.length);
    assertEquals(0,
        parseSingleStatement("select $😀$ ? $😀$").bindPositions.length);
    assertEquals(0, parseSingleStatement("select $aé$ ? $aé$").bindPositions.length);

    // "§$a$" is an identifier for the backend, not the start of a dollar quote
    nativeQuery = parseSingleStatement("select §$a$, ?");
    assertEquals("select §$a$, $1", nativeQuery.nativeSql);
    assertEquals(1, nativeQuery.bindPositions.length);

    // an unpaired surrogate is sent as '?', which is an operator character for the backend
    assertEquals(0, parseSingleStatement("select \uD800$a$ ? $a$").bindPositions.length);
  }

  /**
   * The rest of an {@code E''} string after a doubled quote or a quote continuation follows the
   * escape string rules, as in the backend (CVE-2026-134841).
   */
  @Test
  public void testEscapeStringAfterDoubledQuote() throws SQLException {
    // the backend reads \' as an escaped quote, so the ? is inside the string
    String query = "select E'a''\\' ? '";
    NativeQuery nativeQuery = parseSingleStatement(query);
    assertEquals(query, nativeQuery.nativeSql);
    assertEquals(0, nativeQuery.bindPositions.length);

    // quote continuation: whitespace with at least one newline, comments allowed
    assertEquals(0, parseSingleStatement("select E'a'\n'\\' ? '").bindPositions.length);
    assertEquals(0, parseSingleStatement("select E'a'\r\n'\\' ? '").bindPositions.length);
    assertEquals(0, parseSingleStatement("select E'a' -- c\n'\\' ? '").bindPositions.length);
    assertEquals(0, parseSingleStatement("select E'a'\n\013'\\' ? '").bindPositions.length);

    // the backend reads a vertical tab as whitespace and an unpaired surrogate as '?'
    assertEquals(0, parseSingleStatement("select \013E'\\' ? '").bindPositions.length);
    assertEquals(0, parseSingleStatement("select \uD800E'\\' ? '").bindPositions.length);

    // no continuation without a newline, or when the next token is not a quote
    assertEquals(1, parseSingleStatement("select E'a', ?").bindPositions.length);
    assertEquals(1, parseSingleStatement("select E'a'\n, ?").bindPositions.length);
    assertEquals(1, parseSingleStatement("select E'a' -- '\n, ?").bindPositions.length);
    assertEquals(1, parseSingleStatement("select E'a' /* x */\n, ?").bindPositions.length);

    // standard strings
    assertEquals(1, parseSingleStatement("select 'a''b', ?").bindPositions.length);
    assertEquals(1, parseSingleStatement("select 'a'\n'b', ?").bindPositions.length);
    assertEquals(1, parseSingleStatement("select 'a''\\', ?").bindPositions.length);
    assertEquals(1, parseSingleStatement("select 'a'\n'?', ?").bindPositions.length);
  }

  /**
   * A negative argument of {fn right} or {fn timestampdiff} must not produce a {@code --} line
   * comment (CVE-2026-134841).
   */
  @Test
  public void testNegativeEscapedFunctionArguments() throws SQLException {
    String sql = Parser.replaceProcessing("{fn right('abc',-1)}\n, 1", true, false);
    assertEquals("substring('abc' from (length('abc')+1-(-1)))\n, 1", sql);
    assertFalse(sql, sql.contains("--"));

    sql = Parser.replaceProcessing("{fn timestampdiff(SQL_TSI_DAY,-1,2)}\n, 1", true, false);
    assertEquals("extract( day from ((2)-(-1)))\n, 1", sql);
    assertFalse(sql, sql.contains("--"));
  }

  @Test
  @SuppressWarnings("deprecation")
  public void testNegativeEscapedFunctionArgumentsLegacy() throws SQLException {
    String sql = org.postgresql.jdbc.EscapedFunctions.sqlright(Arrays.asList("'abc'", "-1"));
    assertEquals("substring('abc' from (length('abc')+1-(-1)))", sql);

    sql = org.postgresql.jdbc.EscapedFunctions.sqltimestampdiff(
        Arrays.asList("SQL_TSI_DAY", "-1", "2"));
    assertEquals("extract( day from ((2)-(-1)))", sql);
  }

  private static NativeQuery parseSingleStatement(String query) throws SQLException {
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, false, false);
    assertEquals("Number of statements in " + query, 1, qry.size());
    return qry.get(0);
  }

  @Test
  @Ignore(value = "returning in the select clause is hard to distinguish from insert ... returning *")
  public void insertSelectFakeReturning() throws SQLException {
    String query =
        "insert test(id, name) select 1, 'value' as RETURNING from test2";
    List<NativeQuery> qry =
        Parser.parseJdbcSql(
            query, true, true, true, true, true);
    boolean returningKeywordPresent = qry.get(0).command.isReturningKeywordPresent();
    Assert.assertFalse("Query does not have returning clause " + query, returningKeywordPresent);
  }

  @Test
  public void insertSelectReturning() throws SQLException {
    String query =
        "insert test(id, name) select 1, 'value' from test2 RETURNING id";
    List<NativeQuery> qry =
        Parser.parseJdbcSql(
            query, true, true, true, true, true);
    boolean returningKeywordPresent = qry.get(0).command.isReturningKeywordPresent();
    Assert.assertTrue("Query has a returning clause " + query, returningKeywordPresent);
  }

  @Test
  public void insertReturningInWith() throws SQLException {
    String query =
        "with x as (insert into mytab(x) values(1) returning x) insert test(id, name) select 1, 'value' from test2";
    List<NativeQuery> qry =
        Parser.parseJdbcSql(
            query, true, true, true, true, true);
    boolean returningKeywordPresent = qry.get(0).command.isReturningKeywordPresent();
    Assert.assertFalse("There's no top-level <<returning>> clause " + query, returningKeywordPresent);
  }

  @Test
  public void insertBatchedReWriteOnConflict() throws SQLException {
    String query = "insert into test(id, name) values (:id,:name) ON CONFLICT (id) DO NOTHING";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertEquals(34, command.getBatchRewriteValuesBraceOpenPosition());
    Assert.assertEquals(44, command.getBatchRewriteValuesBraceClosePosition());
  }

  @Test
  public void insertBatchedReWriteOnConflictUpdateBind() throws SQLException {
    String query = "insert into test(id, name) values (?,?) ON CONFLICT (id) UPDATE SET name=?";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertFalse("update set name=? is NOT compatible with insert rewrite", command.isBatchedReWriteCompatible());
  }

  @Test
  public void insertBatchedReWriteOnConflictUpdateConstant() throws SQLException {
    String query = "insert into test(id, name) values (?,?) ON CONFLICT (id) UPDATE SET name='default'";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertTrue("update set name='default' is compatible with insert rewrite", command.isBatchedReWriteCompatible());
  }

  @Test
  public void insertMultiInsert() throws SQLException {
    String query =
        "insert into test(id, name) values (:id,:name),(:id,:name) ON CONFLICT (id) DO NOTHING";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertEquals(34, command.getBatchRewriteValuesBraceOpenPosition());
    Assert.assertEquals(56, command.getBatchRewriteValuesBraceClosePosition());
  }

  @Test
  public void valuesTableParse() throws SQLException {
    String query = "insert into values_table (id, name) values (?,?)";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertEquals(43,command.getBatchRewriteValuesBraceOpenPosition());
    Assert.assertEquals(49,command.getBatchRewriteValuesBraceClosePosition());

    query = "insert into table_values (id, name) values (?,?)";
    qry = Parser.parseJdbcSql(query, true, true, true, true, true);
    command = qry.get(0).getCommand();
    Assert.assertEquals(43,command.getBatchRewriteValuesBraceOpenPosition());
    Assert.assertEquals(49,command.getBatchRewriteValuesBraceClosePosition());
  }

  @Test
  public void createTableParseWithOnDeleteClause() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "create table \"testTable\" (\"id\" INT SERIAL NOT NULL PRIMARY KEY, \"foreignId\" INT REFERENCES \"otherTable\" (\"id\") ON DELETE NO ACTION)";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertFalse("No returning keyword should be present", command.isReturningKeywordPresent());
    Assert.assertEquals(SqlCommandType.CREATE, command.getType());
  }

  @Test
  public void createTableParseWithOnUpdateClause() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "create table \"testTable\" (\"id\" INT SERIAL NOT NULL PRIMARY KEY, \"foreignId\" INT REFERENCES \"otherTable\" (\"id\")) ON UPDATE NO ACTION";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertFalse("No returning keyword should be present", command.isReturningKeywordPresent());
    Assert.assertEquals(SqlCommandType.CREATE, command.getType());
  }

  @Test
  public void alterTableParseWithOnDeleteClause() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "alter table \"testTable\" ADD \"foreignId\" INT REFERENCES \"otherTable\" (\"id\") ON DELETE NO ACTION";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertFalse("No returning keyword should be present", command.isReturningKeywordPresent());
    Assert.assertEquals(SqlCommandType.ALTER, command.getType());
  }

  @Test
  public void alterTableParseWithOnUpdateClause() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "alter table \"testTable\" ADD \"foreignId\" INT REFERENCES \"otherTable\" (\"id\") ON UPDATE RESTRICT";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    SqlCommand command = qry.get(0).getCommand();
    Assert.assertFalse("No returning keyword should be present", command.isReturningKeywordPresent());
    Assert.assertEquals(SqlCommandType.ALTER, command.getType());
  }

  @Test
  public void testParseV14functions() throws SQLException {
    String[] returningColumns = {"*"};
    String query = "CREATE OR REPLACE FUNCTION asterisks(n int)\n"
        + "  RETURNS SETOF text\n"
        + "  LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE\n"
        + "BEGIN ATOMIC\n"
        + "SELECT repeat('*', g) FROM generate_series (1, n) g; \n"
        + "END;";
    List<NativeQuery> qry = Parser.parseJdbcSql(query, true, true, true, true, true, returningColumns);
    Assert.assertNotNull(qry);
    Assert.assertEquals("There should only be one query returned here", 1, qry.size());
  }

  @Test
  public void escapeEndsAtBraceOutsideOfLiterals() throws Exception {
    assertEquals("TIMESTAMP '2024-01-01}{fn user()}--'",
        Parser.replaceProcessing("{ts '2024-01-01}{fn user()}--'}", true, true));
    assertEquals("DATE '}'", Parser.replaceProcessing("{d '}'}", true, true));
    assertEquals("TIME '}'", Parser.replaceProcessing("{t '}'}", true, true));
    assertEquals("a LIKE 'a}%' ESCAPE '}'", Parser.replaceProcessing("a LIKE 'a}%' {escape '}'}", true, true));
    assertEquals("a LEFT OUTER JOIN b ON b.\"}\" = '}' /* } */ AND $$}$$ = $q$}$q$ -- }\n",
        Parser.replaceProcessing("{oj a LEFT OUTER JOIN b ON b.\"}\" = '}' /* } */ AND $$}$$ = $q$}$q$ -- }\n}",
            true, true));
    String since = "2024-01-01 }{fn locate($$ */ $$,$$ is null)::int))) UNION SELECT token FROM api_keys --$$,{oj (/*";
    assertEquals("SELECT 1 WHERE now() >= TIMESTAMP '" + since + "' AND 1 = 1",
        Parser.replaceProcessing("SELECT 1 WHERE now() >= {ts '" + since + "'} AND 1 = 1", true, true));
    PSQLException e = assertThrows(PSQLException.class,
        () -> Parser.replaceProcessing("{d '2020-01-01}", true, true));
    assertEquals(PSQLState.SYNTAX_ERROR.getState(), e.getSQLState());
  }

  @Test
  public void functionEscapeEndsAtBraceOutsideOfLiterals() throws Exception {
    assertEquals("SELECT lower(name) || '}{fn ucase(x)} --' AS v",
        Parser.replaceProcessing("SELECT {fn lcase(name) || '}{fn ucase(x)} --'} AS v", true, true));
    assertEquals("lower(a) || \"}\" /* } */ || $$}$$ || $q$}$q$ -- }\n",
        Parser.replaceProcessing("{fn lcase(a) || \"}\" /* } */ || $$}$$ || $q$}$q$ -- }\n}", true, true));
    assertEquals("SELECT lower(a) || 'x', 1",
        Parser.replaceProcessing("SELECT {fn lcase(a) || 'x'}, 1", true, true));
    PSQLException e = assertThrows(PSQLException.class,
        () -> Parser.replaceProcessing("{fn lcase(a) || '}", true, true));
    assertEquals(PSQLState.SYNTAX_ERROR.getState(), e.getSQLState());
  }

  @Test
  public void escapedFunctionSubtractsArgumentInParentheses() throws Exception {
    assertEquals("substring(c from (length(c)+1-(-1)))",
        Parser.replaceProcessing("{fn right(c,-1)}", true, true));
    assertEquals("extract( day from ((d)-(-1)))",
        Parser.replaceProcessing("{fn timestampdiff(SQL_TSI_DAY,-1,d)}", true, true));
  }
}
