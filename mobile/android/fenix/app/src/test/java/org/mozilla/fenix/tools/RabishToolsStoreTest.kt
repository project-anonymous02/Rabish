/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RabishToolsStoreTest {
    private lateinit var context: Context
    private lateinit var store: RabishToolsStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "rabish-tools").deleteRecursively()
        store = RabishToolsStore(context)
    }

    @After
    fun tearDown() {
        File(context.filesDir, "rabish-tools").deleteRecursively()
    }

    @Test
    fun createAndReadPersistsProjectFiles() {
        val created = store.create("Demo", "Example")
        val loaded = store.get(created.id)

        assertNotNull(loaded)
        assertEquals("Demo", loaded?.name)
        assertEquals(created.files, loaded?.files)
    }

    @Test
    fun saveRemovesFilesDeletedFromProject() {
        val created = store.create("Demo", "")
        assertNotNull(store.get(created.id)?.files?.get("main.js"))

        store.save(created.copy(files = created.files - "main.js"))
        val loaded = store.get(created.id)

        assertNotNull(loaded)
        assertNull(loaded?.files?.get("main.js"))
        assertEquals(setOf("index.html", "style.css"), loaded?.files?.keys)
    }

    @Test
    fun zipRoundTripCreatesIndependentProject() {
        val created = store.create("Archive", "Round trip")
        val output = ByteArrayOutputStream()
        store.exportZip(created.id, output)

        val imported = store.importZip(ByteArrayInputStream(output.toByteArray()))

        assertNotEquals(created.id, imported.id)
        assertEquals(created.name, imported.name)
        assertEquals(created.files, imported.files)
    }

    @Test
    fun saveRejectsPathTraversal() {
        val created = store.create("Unsafe", "")
        val unsafe = created.copy(files = created.files + ("../outside.txt" to "nope"))

        assertThrows(IllegalArgumentException::class.java) {
            store.save(unsafe)
        }
        assertFalse(File(context.filesDir, "outside.txt").exists())
    }
}
