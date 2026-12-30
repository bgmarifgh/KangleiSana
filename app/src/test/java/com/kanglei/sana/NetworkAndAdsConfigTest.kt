package com.kanglei.sana

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.security.KeystoreCryptoManager
import com.kanglei.sana.core.security.SessionTokenStore
import com.kanglei.sana.core.security.StoredSession
import com.kanglei.sana.core.security.WrappedKey
import com.kanglei.sana.data.remote.NetworkClientFactory
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NetworkAndAdsConfigTest {

    private class JceTestCryptoManager : KeystoreCryptoManager("test_alias") {
        private val masterKey = SecretKeySpec(ByteArray(32) { (it + 11).toByte() }, "AES")

        override fun wrapKey(rawDek: ByteArray, associatedData: ByteArray?): WrappedKey {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            if (associatedData != null) cipher.updateAAD(associatedData)
            val encrypted = cipher.doFinal(rawDek)
            return WrappedKey(
                Base64.getEncoder().encodeToString(encrypted),
                Base64.getEncoder().encodeToString(cipher.iv)
            )
        }

        override fun unwrapKey(wrapped: WrappedKey, associatedData: ByteArray?): ByteArray {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            val iv = Base64.getDecoder().decode(wrapped.ivBase64)
            val ct = Base64.getDecoder().decode(wrapped.ciphertextBase64)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            if (associatedData != null) cipher.updateAAD(associatedData)
            return cipher.doFinal(ct)
        }
    }

    @Test
    fun mediaClientNeverAttachesAuthorizationOrJsonAcceptAndPreservesRange206() {
        var capturedRequest: Request? = null
        val baseClient = NetworkClientFactory.createMediaOkHttpClient(enableDebugLogging = false)
        val interceptedClient = baseClient.newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedRequest = req
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Type", "video/mp4")
                    .header("Content-Range", "bytes 0-1023/4096")
                    .header("Accept-Ranges", "bytes")
                    .body(ByteArray(1024).toResponseBody("video/mp4".toMediaType()))
                    .build()
            }
            .build()

        val req = Request.Builder()
            .url("https://storage.ap-southeast-1.neon.tech/telegram-archive/123?X-Amz-Signature=sig")
            .header("Range", "bytes=0-1023")
            .build()

        interceptedClient.newCall(req).execute().use { res ->
            assertEquals(206, res.code)
            assertEquals("bytes 0-1023/4096", res.header("Content-Range"))
            assertEquals("bytes", res.header("Accept-Ranges"))
        }
        assertNull(capturedRequest?.header("Authorization"))
        assertNull(capturedRequest?.header("Accept"))
        assertNull(capturedRequest?.header("X-Client-App"))
        assertEquals("bytes=0-1023", capturedRequest?.header("Range"))
    }

    @Test
    fun apiClientNeverLeaksBearerTokenToExternalStorageHosts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SessionTokenStore(context, JceTestCryptoManager())
        store.save(
            StoredSession(
                sessionId = "sess-1",
                accessToken = "super-secret-bearer-token",
                refreshToken = "refresh-1",
                userId = "u1",
                username = "viewer",
                role = "USER",
                isActive = true,
                expiresAtEpochMs = System.currentTimeMillis() + 3600_000L
            )
        )

        var capturedAuth: String? = null
        var capturedAccept: String? = null
        val apiClient = NetworkClientFactory.createOkHttpClient(store, enableDebugLogging = false)
            .newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedAuth = req.header("Authorization")
                capturedAccept = req.header("Accept")
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("ok".toResponseBody("video/mp4".toMediaType()))
                    .build()
            }
            .build()

        val s3Req = Request.Builder()
            .url("https://storage.ap-southeast-1.neon.tech/telegram-archive/clip.mp4?X-Amz-Signature=sig")
            .build()
        apiClient.newCall(s3Req).execute().close()
        assertNull(capturedAuth)
        assertNull(capturedAccept)
        store.clear()
    }

    @Test
    fun unconfiguredBuildEnvReportsMissingBackendAndProductionUnityRequirements() {
        val readiness = BackendConfig.readiness()
        if (!BackendConfig.isBackendConfigured()) {
            assertFalse(readiness.backendApiConfigured)
        }
        if (!BackendConfig.isUnityGameIdConfigured()) {
            assertFalse(readiness.unityGameIdConfigured)
            assertFalse(readiness.unityProductionReady)
        }
    }
}
