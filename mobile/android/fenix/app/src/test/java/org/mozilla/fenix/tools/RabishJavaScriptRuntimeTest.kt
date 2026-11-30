/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RabishJavaScriptRuntimeTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun capturesConsoleOutputAndExpressionErrors() {
        val result = RabishJavaScriptRuntime.execute("console.log('hello', 2 + 3); console.warn('careful');", temporaryFolder.newFolder())
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("hello 5"))
        assertTrue(result.stdout.contains("[WARN] careful"))
    }

    @Test fun stopsInfiniteLoopsAtDeadline() {
        val result = RabishJavaScriptRuntime.execute("while (true) {}", temporaryFolder.newFolder(), timeoutMillis = 150)
        assertTrue(result.timedOut)
        assertFalse(result.succeeded)
    }

    @Test fun scriptCannotCatchAndIgnoreExecutionDeadline() {
        val result = RabishJavaScriptRuntime.execute("try { while (true) {} } catch (error) { console.log('caught'); }", temporaryFolder.newFolder(), timeoutMillis = 150)
        assertTrue(result.timedOut)
        assertFalse(result.stdout.contains("caught"))
    }

    @Test fun doesNotExposeJavaRuntimeClasses() {
        val result = RabishJavaScriptRuntime.execute("console.log(typeof Packages, typeof Java, typeof java);", temporaryFolder.newFolder())
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("undefined undefined undefined"))
    }

    @Test fun downloadApiRejectsNonHttpsUrls() {
        val result = RabishJavaScriptRuntime.execute("download('http://example.com/file.bin');", temporaryFolder.newFolder())
        assertFalse(result.succeeded)
        assertTrue(result.stderr.isNotBlank())
    }

    @Test fun rejectsOversizedSource() {
        val result = runCatching { RabishJavaScriptRuntime.execute(" ".repeat(256 * 1024 + 1), temporaryFolder.newFolder()) }
        assertTrue(result.isFailure)
    }
}
