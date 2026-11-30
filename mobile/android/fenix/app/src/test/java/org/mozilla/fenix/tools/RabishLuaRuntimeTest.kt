/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RabishLuaRuntimeTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun executesLuaAndCapturesPrint() {
        val result = RabishLuaRuntime.execute("local total = 2 + 3; print('sum', total)", temporaryFolder.newFolder())
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("sum\t5"))
    }

    @Test fun doesNotExposeDebugFilesystemOrJavaBridge() {
        val result = RabishLuaRuntime.execute(
            "print(debug == nil, io == nil, os == nil, package == nil, luajava == nil)",
            temporaryFolder.newFolder(),
        )
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("true\ttrue\ttrue\ttrue\ttrue"))
    }

    @Test fun stopsInfiniteLuaLoopsAtDeadline() {
        val result = RabishLuaRuntime.execute("while true do end", temporaryFolder.newFolder(), timeoutMillis = 150)
        assertTrue(result.timedOut)
        assertFalse(result.succeeded)
    }

    @Test fun scriptCannotCatchExecutionDeadline() {
        val result = RabishLuaRuntime.execute(
            "pcall(function() while true do end end); print('caught')",
            temporaryFolder.newFolder(), timeoutMillis = 150,
        )
        assertTrue(result.timedOut)
        assertFalse(result.stdout.contains("caught"))
    }

    @Test fun downloadApiRejectsHttp() {
        val result = RabishLuaRuntime.execute("download('http://example.com/file.bin')", temporaryFolder.newFolder())
        assertFalse(result.succeeded)
        assertTrue(result.stderr.isNotBlank())
    }
}
