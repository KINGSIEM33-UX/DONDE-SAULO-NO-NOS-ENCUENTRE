package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.firestore.Source
import android.net.Uri
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.UUID

class PublicStoryShareRepositoryTest : FirestoreEmulatorTestBase() {
    private var storageHeaderProxy: Process? = null
    private var storageHeaderProxyScript: File? = null

    @Before
    fun startStorageHeaderProxy() {
        val endpoint = System.getenv("FIREBASE_STORAGE_EMULATOR_HOST") ?: "127.0.0.1:9296"
        val separator = endpoint.lastIndexOf(':')
        require(separator > 0) { "FIREBASE_STORAGE_EMULATOR_HOST must use host:port format" }
        val host = endpoint.substring(0, separator).removeSurrounding("[", "]")
        val port = endpoint.substring(separator + 1).toIntOrNull()
            ?: error("FIREBASE_STORAGE_EMULATOR_HOST must use host:port format")
        val script = File.createTempFile("storage-emulator-header-proxy", ".py")
        storageHeaderProxyScript = script
        javaClass.getResourceAsStream("/storage-emulator-header-proxy.py")
            ?.use { input -> script.outputStream().use(input::copyTo) }
            ?: error("Storage emulator test proxy resource is missing")
        val process = ProcessBuilder(
            "python3", script.absolutePath, host, port.toString(), "0"
        ).redirectErrorStream(true).start()
        storageHeaderProxy = process
        val ready = process.inputStream.bufferedReader().readLine()
        check(ready?.startsWith("READY=") == true) {
            "Storage emulator test proxy failed to start: ${ready ?: "process exited"}"
        }
        FirebaseStorage.getInstance().useEmulator("127.0.0.1", ready.substringAfter('=').toInt())
    }

    @After
    fun stopStorageHeaderProxy() {
        storageHeaderProxy?.let { process ->
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        }
        storageHeaderProxyScript?.delete()
    }

    @Test
    fun deletingPublicPostRemovesOnlyTheStoryThatLinksToThatPost() = runBlocking {
        val uid = signInTestUser("public-story-${UUID.randomUUID()}@quedadas.test")
        val repository = SocialRepository(firestore)
        repository.saveUserProfile(UserProfile(username = username()), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        val linkedPostId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPost("Post enlazado a la historia", uid).getOrThrow()
        }
        val otherPostId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPost("Post distinto de la historia", uid).getOrThrow()
        }

        withTimeout(TEST_TIMEOUT_MS) {
            repository.sharePublicPostAsStory(linkedPostId, uid).getOrThrow()
        }
        val storyRef = firestore.collection(PublicStoryShare.COLLECTION).document(uid)

        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(otherPostId, uid).getOrThrow() }
        val afterDeletingOtherPost = withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await() }
        assertThat(afterDeletingOtherPost.exists()).isTrue()
        assertThat(afterDeletingOtherPost.getString("postId")).isEqualTo(linkedPostId)

        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(linkedPostId, uid).getOrThrow() }
        val afterDeletingLinkedPost = withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await() }
        assertThat(afterDeletingLinkedPost.exists()).isFalse()
    }

    @Test
    fun deletingPublicPostsDoesNotRemoveIndependentTextStory() = runBlocking {
        val uid = signInTestUser("public-text-story-${UUID.randomUUID()}@quedadas.test")
        val repository = SocialRepository(firestore)
        repository.saveUserProfile(UserProfile(username = username()), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        val firstPostId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPost("Post que no es la historia", uid).getOrThrow()
        }
        val secondPostId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPost("Otro post público", uid).getOrThrow()
        }
        withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicTextStory("Historia independiente", uid).getOrThrow()
        }
        val storyRef = firestore.collection(PublicStoryShare.COLLECTION).document(uid)

        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(firstPostId, uid).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(secondPostId, uid).getOrThrow() }

        val storedStory = withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await() }
        assertThat(storedStory.exists()).isTrue()
        assertThat(storedStory.getLong("schemaVersion")).isEqualTo(PublicStoryShare.TEXT_SCHEMA_VERSION)
        assertThat(storedStory.getString("text")).isEqualTo("Historia independiente")
        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicStoryShare(uid).getOrThrow() }
    }

    @Test
    fun mediaStoryUploadsToOwnerPathAndReplacingItWithTextRemovesTheOldObject() = runBlocking {
        val uid = signInTestUser("public-image-story-${UUID.randomUUID()}@quedadas.test")
        val repository = SocialRepository(firestore)
        repository.saveUserProfile(UserProfile(username = username()), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()

        val createResult = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicMediaStory(
                userId = uid,
                image = PublicPostImagePayload("image/png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
            )
        }
        createResult.exceptionOrNull()?.let { error ->
            val storageError = error as? StorageException
            throw AssertionError(
                "Story photo upload failed (storage error ${storageError?.errorCode}, HTTP ${storageError?.httpResultCode})",
                error
            )
        }
        createResult.getOrThrow()
        val storyRef = firestore.collection(PublicStoryShare.COLLECTION).document(uid)
        val imageStory = withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await() }
        assertThat(imageStory.getLong("schemaVersion")).isEqualTo(PublicStoryShare.MEDIA_SCHEMA_VERSION)
        assertThat(imageStory.getString("mediaType")).isEqualTo(PublicStoryShare.IMAGE_MEDIA_TYPE)
        val imagePath = checkNotNull(imageStory.getString("mediaPath"))
        assertThat(imagePath).startsWith("public-stories/$uid/public_story_")
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            FirebaseStorage.getInstance().reference.child(imagePath).metadata.await().contentType
        }).isEqualTo("image/png")

        withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicTextStory("Sustituye la foto", uid).getOrThrow()
        }
        assertThat(withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await().getString("text") })
            .isEqualTo("Sustituye la foto")
        assertStorageObjectMissing(imagePath)
    }

    @Test
    fun videoStoryIsOwnerBoundAndRemovingItDeletesItsStorageObject() = runBlocking {
        val uid = signInTestUser("public-video-story-${UUID.randomUUID()}@quedadas.test")
        val repository = SocialRepository(firestore)
        repository.saveUserProfile(UserProfile(username = username()), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        val videoFile = File.createTempFile("public-story-", ".mp4")
        try {
            videoFile.writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70))
            val video = PublicPostVideoPayload(
                uri = Uri.fromFile(videoFile),
                contentType = "video/mp4",
                sizeBytes = videoFile.length(),
                durationMillis = 5_000L,
                width = 640,
                height = 480
            )
            val createResult = withTimeout(TEST_TIMEOUT_MS) {
                repository.createPublicMediaStory(userId = uid, video = video)
            }
            createResult.exceptionOrNull()?.let { error ->
                val storageError = error as? StorageException
                throw AssertionError(
                    "Story video upload failed (storage error ${storageError?.errorCode}, HTTP ${storageError?.httpResultCode})",
                    error
                )
            }
            createResult.getOrThrow()
            val storyRef = firestore.collection(PublicStoryShare.COLLECTION).document(uid)
            val videoStory = withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await() }
            assertThat(videoStory.getString("mediaType")).isEqualTo(PublicStoryShare.VIDEO_MEDIA_TYPE)
            assertThat(videoStory.getLong("videoDurationMillis")).isEqualTo(5_000L)
            val videoPath = checkNotNull(videoStory.getString("mediaPath"))
            assertThat(withTimeout(TEST_TIMEOUT_MS) {
                FirebaseStorage.getInstance().reference.child(videoPath).metadata.await().contentType
            }).isEqualTo("video/mp4")

            withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicStoryShare(uid).getOrThrow() }
            assertThat(withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await().exists() }).isFalse()
            assertStorageObjectMissing(videoPath)
        } finally {
            videoFile.delete()
        }
    }

    private suspend fun assertStorageObjectMissing(path: String) {
        val endpoint = System.getenv("FIREBASE_STORAGE_EMULATOR_HOST") ?: "127.0.0.1:9296"
        val separator = endpoint.lastIndexOf(':')
        require(separator > 0) { "FIREBASE_STORAGE_EMULATOR_HOST must use host:port format" }
        val host = endpoint.substring(0, separator).removeSurrounding("[", "]")
        val port = endpoint.substring(separator + 1).toIntOrNull()
            ?: error("FIREBASE_STORAGE_EMULATOR_HOST must use host:port format")
        val urlHost = if (':' in host) "[$host]" else host
        val bucket = FirebaseStorage.getInstance().reference.bucket
        val encodedBucket = URLEncoder.encode(bucket, StandardCharsets.UTF_8.name())
        val encodedPath = URLEncoder.encode(path, StandardCharsets.UTF_8.name())
        val connection = URL(
            "http://$urlHost:$port/storage/v1/b/$encodedBucket/o/$encodedPath"
        ).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            assertThat(connection.responseCode).isEqualTo(HttpURLConnection.HTTP_NOT_FOUND)
        } finally {
            connection.disconnect()
        }
    }

    private fun username(prefix: String = "story"): String =
        prefix + UUID.randomUUID().toString().replace("-", "").take(16)

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
    }
}
