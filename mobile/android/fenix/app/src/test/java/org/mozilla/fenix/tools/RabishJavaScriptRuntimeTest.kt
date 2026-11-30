/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RabishJavaScriptRuntimeTest {
    @Test fun capturesConsoleOutputAndExpressionErrors() {
        val result = RabishJavaScriptRuntime.execute("console.log('hello', 2 + 3); console.warn('careful');")
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("hello 5"))
        assertTrue(result.stdout.contains("[WARN] careful"))
    }

    @Test fun stopsInfiniteLoopsAtDeadline() {
        val result = RabishJavaScriptRuntime.execute("while (true) {}", timeoutMillis = 150)
        assertTrue(result.timedOut)
        assertFalse(result.succeeded)
    }

    @Test fun scriptCannotCatchAndIgnoreExecutionDeadline() {
        val result = RabishJavaScriptRuntime.execute("try { while (true) {} } catch (error) { console.log('caught'); }", timeoutMillis = 150)
        assertTrue(result.timedOut)
        assertFalse(result.stdout.contains("caught"))
    }

    @Test fun doesNotExposeJavaRuntimeClasses() {
        val result = RabishJavaScriptRuntime.execute("console.log(typeof Packages, typeof Java, typeof java);")
        assertTrue(result.succeeded)
        assertTrue(result.stdout.contains("undefined undefined undefined"))
    }

    @Test fun rejectsOversizedSource() {
        val result = runCatching { RabishJavaScriptRuntime.execute(" ".repeat(256 * 1024 + 1)) }
        assertTrue(result.isFailure)
    }
}
