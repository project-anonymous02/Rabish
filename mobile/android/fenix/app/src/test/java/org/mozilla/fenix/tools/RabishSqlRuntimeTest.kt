/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RabishSqlRuntimeTest {
    @Test fun executesDdlInsertAndSelect() {
        val result = RabishSqlRuntime.execute(
            "CREATE TABLE items(id INTEGER PRIMARY KEY, name TEXT);" +
                "INSERT INTO items(name) VALUES ('Rabish'), ('Tools');" +
                "SELECT name FROM items ORDER BY id;",
        )
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("Rabish"))
        assertTrue(result.stdout.contains("Tools"))
        assertTrue(result.statements == 3)
    }

    @Test fun supportsLeadingSqlComments() {
        val result = RabishSqlRuntime.execute("-- query follows\nSELECT 17 AS answer;")
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("17"))
    }

    @Test fun executesCommonTableExpressions() {
        val result = RabishSqlRuntime.execute("WITH nums AS (SELECT 4 AS n UNION ALL SELECT 9) SELECT n FROM nums ORDER BY n;")
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("4"))
        assertTrue(result.stdout.contains("9"))
    }

    @Test fun keepsSemicolonsInsideQuotedValues() {
        val result = RabishSqlRuntime.execute("SELECT 'one;two' AS value; SELECT 'three' AS value;")
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("one;two"))
        assertTrue(result.stdout.contains("three"))
        assertTrue(result.statements == 2)
    }

    @Test fun blocksExternalDatabaseAndPragmaAccess() {
        val attach = RabishSqlRuntime.execute("ATTACH DATABASE '/data/data/other.db' AS external;")
        val pragma = RabishSqlRuntime.execute("PRAGMA writable_schema=ON;")
        assertFalse(attach.succeeded)
        assertFalse(pragma.succeeded)
    }

    @Test fun blockedStatementsCannotBeHiddenBehindComments() {
        val result = RabishSqlRuntime.execute("-- harmless comment\nATTACH DATABASE '/tmp/external.db' AS external;")
        assertFalse(result.succeeded)
    }

    @Test fun reportsSqlErrorsInsteadOfPretendingSuccess() {
        val result = RabishSqlRuntime.execute("SELECT * FROM missing_table;")
        assertFalse(result.succeeded)
        assertTrue(result.stderr.contains("Statement 1"))
    }
}
