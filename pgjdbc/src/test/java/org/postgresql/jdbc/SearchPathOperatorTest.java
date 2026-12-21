/*
 * Copyright (c) 2026, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.postgresql.PGResultSetMetaData;
import org.postgresql.core.BaseConnection;
import org.postgresql.core.ServerVersion;
import org.postgresql.test.TestUtil;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;

/**
 * The catalog queries of the driver must not resolve operators, functions or type names to
 * objects that another user placed in a schema of the search_path.
 */
public class SearchPathOperatorTest {
  private static final String OPERATOR_SCHEMA = "search_path_op_hijack";
  private static final String TYPE_SCHEMA = "search_path_type_hijack";

  private int hijackCount;

  /**
   * Creates a function that fails when it is called, so that any catalog query that resolves to it
   * fails.
   */
  private void createHijackFunction(Connection con, String name, String argTypes,
      String resultType) throws SQLException {
    TestUtil.execute(con, "CREATE FUNCTION " + OPERATOR_SCHEMA + "." + name + "(" + argTypes
        + ") RETURNS " + resultType
        + " AS 'BEGIN RAISE EXCEPTION ''search_path hijack: " + name + "(" + argTypes + ")''; END'"
        + " LANGUAGE plpgsql");
  }

  /**
   * Creates an operator, for argument types that pg_catalog has no exact match for, that fails when
   * it is called.
   */
  private void createHijackOperator(Connection con, String operator, String leftType,
      String rightType, String resultType) throws SQLException {
    String function = "hijack_op_" + (++hijackCount);
    createHijackFunction(con, function, leftType + ", " + rightType, resultType);
    TestUtil.execute(con, "CREATE OPERATOR " + OPERATOR_SCHEMA + "." + operator
        + " (LEFTARG = " + leftType + ", RIGHTARG = " + rightType
        + ", PROCEDURE = " + OPERATOR_SCHEMA + "." + function + ")");
  }

  private static int countRows(ResultSet rs) throws SQLException {
    int count = 0;
    try {
      while (rs.next()) {
        count++;
      }
    } finally {
      rs.close();
    }
    return count;
  }

  private static int queryInt(Connection con, String sql) throws SQLException {
    try (Statement stmt = con.createStatement();
         ResultSet rs = stmt.executeQuery(sql)) {
      assertTrue(rs.next());
      return rs.getInt(1);
    }
  }

  @Test
  public void metadataIgnoresOperatorsAndFunctionsOnSearchPath() throws SQLException {
    try (Connection con = TestUtil.openDB()) {
      TestUtil.createSchema(con, OPERATOR_SCHEMA);
      try {
        TestUtil.createTable(con, OPERATOR_SCHEMA + ".tbl",
            "id int4 PRIMARY KEY, addr inet NOT NULL");
        TestUtil.execute(con, "COMMENT ON TABLE " + OPERATOR_SCHEMA + ".tbl IS 'hijack target'");
        TestUtil.execute(con, "CREATE DOMAIN " + OPERATOR_SCHEMA + ".posint AS int4");
        TestUtil.execute(con, "CREATE FUNCTION " + OPERATOR_SCHEMA + ".get_tbl() RETURNS SETOF "
            + OPERATOR_SCHEMA + ".tbl AS 'SELECT * FROM " + OPERATOR_SCHEMA + ".tbl' LANGUAGE sql");

        // LIKE, ~ and !~ on a name column with a string literal or a varchar parameter
        createHijackOperator(con, "~~", "name", "name", "boolean");
        createHijackOperator(con, "~~", "name", "character varying", "boolean");
        createHijackOperator(con, "~", "name", "name", "boolean");
        createHijackOperator(con, "!~", "name", "name", "boolean");
        // proname || '_' || oid
        createHijackOperator(con, "||", "name", "name", "text");
        // name = varchar parameters of the TypeInfoCache lookups
        createHijackOperator(con, "=", "name", "character varying", "boolean");
        // oid compared with int4 / int8 literals and parameters, and with regclass
        createHijackOperator(con, "=", "oid", "integer", "boolean");
        createHijackOperator(con, "=", "oid", "bigint", "boolean");
        createHijackOperator(con, "=", "oid", "regclass", "boolean");
        // typinput = 'pg_catalog.array_in'::regproc
        createHijackOperator(con, "=", "regproc", "regproc", "boolean");
        // unqualified function calls with an unknown-typed argument
        createHijackFunction(con, "format_type", "oid, text", "text");
        createHijackFunction(con, "replace", "name, text, text", "text");

        TestUtil.execute(con, "SET search_path TO " + OPERATOR_SCHEMA + ", public");

        DatabaseMetaData dbmd = con.getMetaData();

        try (ResultSet rs = dbmd.getTables(null, OPERATOR_SCHEMA, "tbl", new String[]{"TABLE"})) {
          assertTrue(rs.next(), "getTables must find the table");
          assertEquals("tbl", rs.getString("TABLE_NAME"));
          assertEquals("TABLE", rs.getString("TABLE_TYPE"));
          assertEquals("hijack target", rs.getString("REMARKS"));
          assertFalse(rs.next());
        }
        countRows(dbmd.getTables(null, null, "pg_class", null));

        try (ResultSet rs = dbmd.getColumns(null, OPERATOR_SCHEMA, "tbl", "%")) {
          assertTrue(rs.next());
          assertEquals("id", rs.getString("COLUMN_NAME"));
          assertEquals(Types.INTEGER, rs.getInt("DATA_TYPE"));
          assertTrue(rs.next());
          assertEquals("addr", rs.getString("COLUMN_NAME"));
          assertEquals("inet", rs.getString("TYPE_NAME"));
          assertEquals(Types.OTHER, rs.getInt("DATA_TYPE"));
          assertFalse(rs.next());
        }

        assertEquals(1, countRows(dbmd.getSchemas(null, OPERATOR_SCHEMA)));
        assertTrue(countRows(dbmd.getColumnPrivileges(null, OPERATOR_SCHEMA, "tbl", "%")) > 0,
            "getColumnPrivileges");
        assertTrue(countRows(dbmd.getTablePrivileges(null, OPERATOR_SCHEMA, "tbl")) > 0,
            "getTablePrivileges");
        assertEquals(1, countRows(dbmd.getPrimaryKeys(null, OPERATOR_SCHEMA, "tbl")));

        try (ResultSet rs = dbmd.getFunctions(null, OPERATOR_SCHEMA, "get_tbl")) {
          assertTrue(rs.next(), "getFunctions must find the function");
          assertEquals("get_tbl", rs.getString("FUNCTION_NAME"));
          assertTrue(rs.getString("SPECIFIC_NAME").startsWith("get_tbl_"));
          assertFalse(rs.next());
        }
        countRows(dbmd.getProcedures(null, OPERATOR_SCHEMA, "%"));
        // get_tbl returns a composite type, so its columns are read from pg_attribute
        assertTrue(countRows(dbmd.getFunctionColumns(null, OPERATOR_SCHEMA, "get_tbl", null)) > 0,
            "getFunctionColumns");
        assertTrue(countRows(dbmd.getProcedureColumns(null, OPERATOR_SCHEMA, "get_tbl", null)) > 0,
            "getProcedureColumns");

        // Before PostgreSQL 14 the server's own obj_description() compares relnamespace with an
        // int4 literal using the session's search_path, which the driver cannot qualify.
        if (TestUtil.haveMinimumServerVersion(con, ServerVersion.v14)) {
          try (ResultSet rs = dbmd.getUDTs(null, OPERATOR_SCHEMA, "posint", null)) {
            assertTrue(rs.next(), "getUDTs must find the domain");
            assertEquals("posint", rs.getString("TYPE_NAME"));
            assertEquals(Types.INTEGER, rs.getInt("BASE_TYPE"));
            assertFalse(rs.next());
          }
        }

        assertTrue(countRows(dbmd.getTypeInfo()) > 0, "getTypeInfo");

        try (Statement stmt = con.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT id, addr FROM " + OPERATOR_SCHEMA + ".tbl")) {
          ResultSetMetaData md = rs.getMetaData();
          assertEquals(ResultSetMetaData.columnNoNulls, md.isNullable(2));
          assertEquals("addr", ((PGResultSetMetaData) md).getBaseColumnName(2));
          assertEquals("inet", md.getColumnTypeName(2));
        }
      } finally {
        TestUtil.dropSchema(con, OPERATOR_SCHEMA);
      }
    }
  }

  @Test
  public void typeLookupPrefersTheTypeTheServerResolves() throws SQLException {
    try (Connection con = TestUtil.openDB()) {
      TestUtil.createSchema(con, TYPE_SCHEMA);
      try {
        int inetOid = queryInt(con, "SELECT 'pg_catalog.inet'::pg_catalog.regtype::pg_catalog.oid");
        int inetArrayOid =
            queryInt(con, "SELECT 'pg_catalog._inet'::pg_catalog.regtype::pg_catalog.oid");
        TestUtil.execute(con, "CREATE DOMAIN " + TYPE_SCHEMA + ".inet AS int4");
        TestUtil.execute(con, "SET search_path TO " + TYPE_SCHEMA + ", public");

        // pg_catalog is searched first, so the server resolves "inet" to pg_catalog.inet
        TypeInfoCache typeInfo = (TypeInfoCache) ((BaseConnection) con).getTypeInfo();
        assertEquals(inetOid, typeInfo.getPGType("inet"));
        assertEquals(Types.OTHER, typeInfo.getSQLType("inet"));
        assertEquals(inetArrayOid, typeInfo.getPGType("inet[]"));
      } finally {
        TestUtil.dropSchema(con, TYPE_SCHEMA);
      }
    }
  }

  @Test
  public void maskedTypeIsNotNamedUnqualified() throws SQLException {
    try (Connection con = TestUtil.openDB()) {
      TestUtil.createSchema(con, TYPE_SCHEMA);
      try {
        int inetOid = queryInt(con, "SELECT 'pg_catalog.inet'::pg_catalog.regtype::pg_catalog.oid");
        TestUtil.execute(con, "CREATE DOMAIN " + TYPE_SCHEMA + ".inet AS int4");
        int hijackOid = queryInt(con,
            "SELECT '" + TYPE_SCHEMA + ".inet'::pg_catalog.regtype::pg_catalog.oid");
        TestUtil.execute(con, "SET search_path TO " + TYPE_SCHEMA + ", public");

        TypeInfoCache typeInfo = (TypeInfoCache) ((BaseConnection) con).getTypeInfo();
        // The domain is masked by pg_catalog.inet, so the unqualified name does not denote it
        assertEquals("\"" + TYPE_SCHEMA + "\".\"inet\"", typeInfo.getPGType(hijackOid));
        assertEquals(inetOid, typeInfo.getPGType("inet"));
      } finally {
        TestUtil.dropSchema(con, TYPE_SCHEMA);
      }
    }
  }

  @Test
  public void cachedTypesPreferTheTypeTheServerResolves() throws SQLException {
    try (Connection con = TestUtil.openDB()) {
      TestUtil.createSchema(con, TYPE_SCHEMA);
      try {
        TestUtil.execute(con, "CREATE DOMAIN " + TYPE_SCHEMA + ".inet AS int4");
        TestUtil.execute(con, "SET search_path TO " + TYPE_SCHEMA + ", public");

        TypeInfoCache typeInfo = (TypeInfoCache) ((BaseConnection) con).getTypeInfo();
        typeInfo.cacheSQLTypes();
        assertEquals(Types.OTHER, typeInfo.getSQLType("inet"));
      } finally {
        TestUtil.dropSchema(con, TYPE_SCHEMA);
      }
    }
  }
}
