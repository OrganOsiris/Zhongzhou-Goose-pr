/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.webdav

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavClientTest {
    @Test
    fun uploadUsesObservedVersionAndSurfacesConcurrentChange() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(412).setBody("Precondition Failed"))
            val root = Files.createTempDirectory("webdav-upload-test").toFile()
            try {
                val source = File(root, "snapshot.txt").apply { writeText("local update") }
                val config = WebDavConfig(server.url("/dav/").toString(), "sync", "", "")
                val result = runCatching {
                    WebDavClient(config).upload(
                        source,
                        "device/snapshot.txt",
                        UploadPrecondition(expectedEtag = "\"observed\"")
                    )
                }
                assertTrue(result.isFailure)
                assertEquals(412, (result.exceptionOrNull() as? WebDavException)?.status)
                val request = server.takeRequest()
                assertNotNull(request)
                assertEquals("\"observed\"", request.getHeader("If-Match"))
                assertEquals(null, request.getHeader("If-None-Match"))
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun firstUploadRequiresRemotePathToRemainMissing() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(412).setBody("Precondition Failed"))
            val root = Files.createTempDirectory("webdav-upload-test").toFile()
            try {
                val source = File(root, "snapshot.txt").apply { writeText("local update") }
                val config = WebDavConfig(server.url("/dav/").toString(), "sync", "", "")
                runCatching {
                    WebDavClient(config).upload(
                        source,
                        "device/snapshot.txt",
                        UploadPrecondition(requireMissing = true)
                    )
                }
                assertEquals("*", server.takeRequest().getHeader("If-None-Match"))
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun interruptedDownloadPreservesExistingFile() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse()
                    .setBody("partial")
                    .setHeader("Content-Length", "100")
            )
            val root = Files.createTempDirectory("webdav-download-test").toFile()
            try {
                val target = File(root, "snapshot.txt").apply { writeText("previous snapshot") }
                val config = WebDavConfig(server.url("/dav/").toString(), "sync", "", "")
                val client = WebDavClient(
                    config,
                    OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).build()
                )

                val result = runCatching {
                    client.download("snapshot.txt", target, root)
                }

                assertTrue(result.isFailure)
                assertEquals("previous snapshot", target.readText())
                assertEquals(listOf("snapshot.txt"), root.listFiles()?.map { it.name })
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun completedDownloadAtomicallyReplacesExistingFile() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("complete snapshot"))
            val root = Files.createTempDirectory("webdav-download-test").toFile()
            try {
                val target = File(root, "snapshot.txt").apply { writeText("previous snapshot") }
                val config = WebDavConfig(server.url("/dav/").toString(), "sync", "", "")

                WebDavClient(config).download("snapshot.txt", target, root)

                assertEquals("complete snapshot", target.readText())
                assertEquals(listOf("snapshot.txt"), root.listFiles()?.map { it.name })
            } finally {
                root.deleteRecursively()
            }
        }
    }
}
