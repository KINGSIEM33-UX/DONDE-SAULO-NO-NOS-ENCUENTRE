package com.example.data

import android.net.Uri
import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.Source
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class PublicPostImageRepositoryTest : FirestoreEmulatorTestBase() {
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
        val proxyPort = ready.substringAfter('=').toInt()
        FirebaseStorage.getInstance().useEmulator("127.0.0.1", proxyPort)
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
    fun imageOnlyPostUploadsToItsOwnPathAndDeleteRemovesTheObject() = runBlocking {
        val ownerUid = signInTestUser("public-post-image-${UUID.randomUUID()}@adora.test")
        val repository = SocialRepository(firestore)
        val username = "photo${UUID.randomUUID().toString().replace("-", "").take(12)}"
        repository.saveUserProfile(UserProfile(username = username), ownerUid).getOrThrow()
        repository.setPublicProfileEnabled(true, ownerUid).getOrThrow()
        val payload = PublicPostImagePayload("image/png", byteArrayOf(0x01, 0x02, 0x03, 0x04))

        val createResult = repository.createPublicPost("", ownerUid, payload)
        createResult.exceptionOrNull()?.let { error ->
            val storageError = error as? StorageException
            throw AssertionError(
                "Image post upload failed (storage error ${storageError?.errorCode}, HTTP ${storageError?.httpResultCode})",
                error
            )
        }
        val postId = createResult.getOrThrow()
        val post = requireNotNull(
            firestore.collection(SocialRepository.PUBLIC_POSTS_COLLECTION)
                .document(postId)
                .get(Source.SERVER)
                .await()
                .toObject(PublicPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        )
        assertThat(post.text).isEmpty()
        assertThat(post.imagePath).isEqualTo(PublicPost.imageStoragePath(ownerUid, postId))
        assertThat(post.isValidPublicPost()).isTrue()

        val imageRef = FirebaseStorage.getInstance().reference.child(post.imagePath)
        assertThat(imageRef.getBytes(16).await().map { it.toInt() })
            .containsExactly(1, 2, 3, 4).inOrder()

        repository.deletePublicPost(postId, ownerUid).getOrThrow()
        assertThat(runCatching { imageRef.getBytes(16).await() }.isFailure).isTrue()
    }

    @Test
    fun videoOnlyPostUploadsToItsOwnPathAndDeleteRemovesTheObject() = runBlocking {
        val ownerUid = signInTestUser("public-post-video-${UUID.randomUUID()}@adora.test")
        val repository = SocialRepository(firestore)
        val username = "video${UUID.randomUUID().toString().replace("-", "").take(12)}"
        repository.saveUserProfile(UserProfile(username = username), ownerUid).getOrThrow()
        repository.setPublicProfileEnabled(true, ownerUid).getOrThrow()
        val file = File.createTempFile("adora-public-post-", ".mp4")
        try {
            val bytes = byteArrayOf(
                0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(),
                'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
            )
            file.writeBytes(bytes)
            val payload = PublicPostVideoPayload(
                uri = Uri.fromFile(file),
                contentType = PublicPost.PUBLIC_POST_VIDEO_CONTENT_TYPE,
                sizeBytes = bytes.size.toLong(),
                durationMillis = PublicPost.MIN_VIDEO_DURATION_MILLIS,
                width = 1920,
                height = 1080
            )

            val createResult = repository.createPublicPost("", ownerUid, video = payload)
            createResult.exceptionOrNull()?.let { error ->
                val storageError = error as? StorageException
                throw AssertionError(
                    "Video post upload failed (storage error ${storageError?.errorCode}, HTTP ${storageError?.httpResultCode})",
                    error
                )
            }
            val postId = createResult.getOrThrow()
            val post = requireNotNull(
                firestore.collection(SocialRepository.PUBLIC_POSTS_COLLECTION)
                    .document(postId)
                    .get(Source.SERVER)
                    .await()
                    .toObject(PublicPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            )
            assertThat(post.text).isEmpty()
            assertThat(post.imagePath).isEmpty()
            assertThat(post.videoPath).isEqualTo(PublicPost.videoStoragePath(ownerUid, postId))
            assertThat(post.videoDurationMillis).isEqualTo(PublicPost.MIN_VIDEO_DURATION_MILLIS)
            assertThat(post.isValidPublicPost()).isTrue()

            val videoRef = FirebaseStorage.getInstance().reference.child(post.videoPath)
            assertThat(videoRef.getBytes(32).await().map { it.toInt() })
                .containsExactly(*bytes.map { it.toInt() }.toTypedArray()).inOrder()

            repository.deletePublicPost(postId, ownerUid).getOrThrow()
            assertThat(runCatching { videoRef.getBytes(32).await() }.isFailure).isTrue()
        } finally {
            file.delete()
        }
    }
}
