package com.tamrakar.relay.direct

import android.net.Uri
import android.provider.MediaStore.MediaColumns
import androidx.test.platform.app.InstrumentationRegistry
import com.tamrakar.relay.transfer.SharedStorage
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Received files on a real Android media store. Cleans up after itself. */
class SharedStorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val storage = SharedStorage(context, "Relay test")
    private val run = Random.nextInt(1_000_000)

    private fun place(location: String) = resolver.query(Uri.parse(location), arrayOf(MediaColumns.RELATIVE_PATH, MediaColumns.DISPLAY_NAME), null, null, null)!!
        .use { it.moveToFirst(); it.getString(0) + it.getString(1) }

    private suspend fun save(key: String, path: String, bytes: ByteArray) =
        storage.open(key, path, bytes.size.toLong()).use { it.write(0, bytes, 0, bytes.size); it.flush(); it.commit() }

    @Test
    fun resumesAndPublishes() = runBlocking {
        val data = Random(1).nextBytes(500_000)
        storage.open("k$run", "clip $run.mp4", 500_000).use { it.write(0, data, 0, 300_000); it.flush() }
        val at = storage.open("k$run", "clip $run.mp4", 500_000).use {
            assertEquals(300_000, it.length)
            it.write(300_000, data, 300_000, 200_000)
            it.flush()
            it.commit()
        }
        try {
            assertEquals("Movies/Relay test/clip $run.mp4", place(at))
            assertContentEquals(data, resolver.openInputStream(Uri.parse(at))!!.use { it.readBytes() })
        } finally {
            resolver.delete(Uri.parse(at), null, null)
        }
    }

    @Test
    fun keepsNamesAndNeverReplaces() = runBlocking {
        val saved = mutableListOf<String>()
        try {
            // Both open at once, so neither name is taken yet.
            val a = storage.open("a$run", "n $run.unknown", 1)
            val b = storage.open("b$run", "n $run.unknown", 1)
            for ((f, text) in listOf(a to "a", b to "b")) f.use { it.write(0, text.toByteArray(), 0, 1); saved += it.commit() }
            assertEquals(listOf("a", "b"), saved.map { l -> resolver.openInputStream(Uri.parse(l))!!.use { it.readBytes().decodeToString() } })
            assertEquals("Download/Relay test/n $run.unknown", place(saved[0]))
            assertTrue(place(saved[1]) != place(saved[0]), place(saved[1]))
            for ((path, want) in listOf(
                "Makefile$run" to "Download/Relay test/Makefile$run",
                "p$run.JPG" to "Pictures/Relay test/p$run.JPG",
                "s$run.mp3" to "Music/Relay test/s$run.mp3",
                "v$run.svg" to "Pictures/Relay test/v$run.svg",
                "trip$run/day 1/p.jpg" to "Download/Relay test/trip$run/day 1/p.jpg",
            )) {
                saved += save("c$run", path, byteArrayOf(1))
                assertEquals(want, place(saved.last()))
            }
            storage.open("d$run", "gone.txt", 1).discard()
            assertEquals(0, storage.open("d$run", "gone.txt", 1).run { length.also { discard() } })
        } finally {
            for (l in saved) resolver.delete(Uri.parse(l), null, null)
        }
    }
}
