package com.example.base

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
abstract class FirestoreEmulatorTestBase {

    protected lateinit var firestore: FirebaseFirestore
    protected lateinit var auth: FirebaseAuth
    protected lateinit var databaseId: String

    @Before
    open fun setUpFirebase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // The Firestore Emulator implicitly creates unknown named databases with open Rules.
        // Keep integration tests on the configured default database, which loads firestore.rules.
        databaseId = "(default)"
        val (firestoreHost, firestorePort) = parseEmulatorEndpoint(
            "FIRESTORE_EMULATOR_HOST",
            "127.0.0.1:8086"
        )
        val (authHost, authPort) = parseEmulatorEndpoint(
            "FIREBASE_AUTH_EMULATOR_HOST",
            "127.0.0.1:9098"
        )
        val (storageHost, storagePort) = parseEmulatorEndpoint(
            "FIREBASE_STORAGE_EMULATOR_HOST",
            "127.0.0.1:9296"
        )

        val app = if (FirebaseApp.getApps(context).isEmpty()) {
            val newApp = FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId("com.aistudio.dondesaulo.vuxmjr")
                    .setProjectId(PROJECT_ID)
                    .setApiKey("fake-api-key-for-emulator")
                    .setStorageBucket("demo-no-project.appspot.com")
                    .build()
            )
            val newFirestore = FirebaseFirestore.getInstance(newApp)
            newFirestore.useEmulator(firestoreHost, firestorePort)
            newFirestore.firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()

            val newAuth = FirebaseAuth.getInstance(newApp)
            newAuth.useEmulator(authHost, authPort)
            FirebaseStorage.getInstance(newApp).useEmulator(storageHost, storagePort)
            newApp
        } else {
            FirebaseApp.getInstance()
        }

        check(app.options.projectId == PROJECT_ID) {
            "Firestore integration tests must use the isolated emulator project $PROJECT_ID"
        }
        firestore = FirebaseFirestore.getInstance(app)
        auth = FirebaseAuth.getInstance(app)
    }

    @After
    open fun tearDownFirebase() {
        auth.signOut()
    }

    private fun parseEmulatorEndpoint(environmentName: String, defaultEndpoint: String): Pair<String, Int> {
        val endpoint = System.getenv(environmentName)?.takeIf { it.isNotBlank() } ?: defaultEndpoint
        val separator = endpoint.lastIndexOf(':')
        require(separator > 0 && separator < endpoint.lastIndex) {
            "$environmentName must use host:port format"
        }
        val host = endpoint.substring(0, separator).removeSurrounding("[", "]")
        val port = endpoint.substring(separator + 1).toIntOrNull()
        require(host.isNotBlank() && port != null && port in 1..65535) {
            "$environmentName must contain a valid host and port"
        }
        return host to port
    }

    protected suspend fun signInTestUser(email: String): String = withContext(Dispatchers.IO) {
        withTimeout(AUTH_TIMEOUT_MS) {
            val result = try {
                auth.signInWithEmailAndPassword(email, DEFAULT_PASSWORD).await()
            } catch (unused: FirebaseAuthInvalidUserException) {
                auth.createUserWithEmailAndPassword(email, DEFAULT_PASSWORD).await()
            }
            checkNotNull(result.user?.uid) { "User auth failed" }
        }
    }

    protected fun Throwable.unwrapFirestoreException(): FirebaseFirestoreException? {
        var current: Throwable? = this
        while (current != null) {
            if (current is FirebaseFirestoreException) return current
            current = current.cause
        }
        return null
    }

    private companion object {
        const val PROJECT_ID = "demo-no-project"
        const val DEFAULT_PASSWORD = "password123"
        const val AUTH_TIMEOUT_MS = 5000L
    }
}
