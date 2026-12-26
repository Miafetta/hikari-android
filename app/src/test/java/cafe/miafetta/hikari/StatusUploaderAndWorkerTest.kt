package cafe.miafetta.hikari

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestWorkerBuilder
import androidx.work.workDataOf
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class StatusUploaderAndWorkerTest {

    private lateinit var context: Context
    private val servers = mutableListOf<MockWebServer>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettings.resetForTesting(context)
    }

    @After
    fun tearDown() {
        servers.forEach { server ->
            runCatching { server.shutdown() }
        }
        servers.clear()
        StatusUploader.resetForTesting()
        ShizukuShell.resetForTesting()
        DeviceStatusCollector.resetForTesting()
    }

    @Test
    fun upload_blocksCrossHostRedirect_andDoesNotForwardPayload() {
        val trustedServer = startServer()
        val untrustedServer = startServer(InetAddress.getByName("127.0.0.1"))

        val redirectTarget = "http://127.0.0.1:${untrustedServer.port}/collect"
        trustedServer.enqueue(
            MockResponse()
                .setResponseCode(307)
                .addHeader("Location", redirectTarget)
        )
        untrustedServer.enqueue(MockResponse().setResponseCode(200))

        AppSettings.saveConnection(
            context = context,
            serverUrl = trustedServer.url("/hikari/upload").toString(),
            uploadToken = "example-token"
        )
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val result = StatusUploader.upload(context)

        assertFalse(result.success)
        assertFalse(result.retryable)
        assertEquals(UploadFailureCategory.REDIRECT_BLOCKED, result.category)
        assertFalse(result.message.contains("127.0.0.1"))
        assertEquals(0, untrustedServer.requestCount)
    }

    @Test
    fun upload_http401And404_arePermanentNonRetryableFailures() {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(404))

        AppSettings.saveConnection(
            context = context,
            serverUrl = server.url("/hikari/upload").toString(),
            uploadToken = "example-token"
        )
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val unauthorizedResult = StatusUploader.upload(context)
        assertFalse(unauthorizedResult.success)
        assertFalse(unauthorizedResult.retryable)
        assertEquals(UploadFailureCategory.AUTH_ERROR, unauthorizedResult.category)

        val notFoundResult = StatusUploader.upload(context)
        assertFalse(notFoundResult.success)
        assertFalse(notFoundResult.retryable)
        assertEquals(UploadFailureCategory.CLIENT_ERROR, notFoundResult.category)
    }

    @Test
    fun statusWorker_boundsRetryAttempts_afterMaxRetries() {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(500))

        AppSettings.saveConnection(
            context = context,
            serverUrl = server.url("/hikari/upload").toString(),
            uploadToken = "example-token"
        )
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val executor = Executors.newSingleThreadExecutor()
        try {
            val worker = TestWorkerBuilder<StatusWorker>(context, executor)
                .setInputData(currentConnection())
                .setRunAttemptCount(3)
                .build()

            val workResult = worker.doWork()
            assertTrue(
                "Expected permanent Failure after max retries, but got: $workResult",
                workResult is ListenableWorker.Result.Failure
            )
            assertEquals(0, server.requestCount)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun upload_inPrivateMode_skipsShizukuShellCollection_andStillPostsSevenNoneFields() {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(200))

        AppSettings.saveConnection(
            context = context,
            serverUrl = server.url("/hikari/upload").toString(),
            uploadToken = "example-token"
        )
        AppSettings.savePrivateMode(context, true)
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }

        val shellCallCount = AtomicInteger(0)
        ShizukuShell.commandExecutor = { _, _, _ ->
            shellCallCount.incrementAndGet()
            "EXAMPLE_SHELL_OUTPUT"
        }

        val result = StatusUploader.upload(context)

        assertTrue(result.success)
        assertEquals(0, shellCallCount.get())

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(recorded)
        val payload = JSONObject(recorded!!.body.readUtf8())
        assertEquals(SEVEN_KEYS, payload.keys().asSequence().toSet())
        for (key in SEVEN_KEYS) {
            assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, payload.getString(key))
        }
    }

    @Test
    fun upload_postsToCustomPathVerbatim_withOptionalBearerHeader() {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(200))
        server.enqueue(MockResponse().setResponseCode(204))

        val customUrl = server.url("/custom/endpoint?v=1").toString()
        AppSettings.saveConnection(context, customUrl, "example-token")
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val firstResult = StatusUploader.upload(context)
        assertTrue(firstResult.success)
        val firstRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(firstRequest)
        assertEquals("POST", firstRequest!!.method)
        assertEquals("/custom/endpoint?v=1", firstRequest.path)
        assertEquals("Bearer example-token", firstRequest.getHeader("Authorization"))

        AppSettings.saveConnection(context, customUrl, "")
        val secondResult = StatusUploader.upload(context)
        assertTrue(secondResult.success)
        val secondRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(secondRequest)
        assertEquals("/custom/endpoint?v=1", secondRequest!!.path)
        assertNull(secondRequest.getHeader("Authorization"))
    }

    @Test
    fun upload_blocksAllRedirectCodes_301_302_307_308() {
        val trustedServer = startServer()
        val untrustedServer = startServer(InetAddress.getByName("127.0.0.1"))
        val targetUrl = "http://127.0.0.1:${untrustedServer.port}/leak"

        val redirectCodes = listOf(301, 302, 307, 308)
        for (code in redirectCodes) {
            trustedServer.enqueue(
                MockResponse()
                    .setResponseCode(code)
                    .addHeader("Location", targetUrl)
            )
        }

        AppSettings.saveConnection(
            context,
            trustedServer.url("/hikari/upload").toString(),
            "example-token"
        )
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        for (code in redirectCodes) {
            val result = StatusUploader.upload(context)
            assertFalse("Redirect $code must fail", result.success)
            assertFalse("Redirect $code must not retry", result.retryable)
            assertEquals(UploadFailureCategory.REDIRECT_BLOCKED, result.category)
            assertFalse("Redirect message must not leak target", result.message.contains("127.0.0.1"))
        }
        assertEquals(0, untrustedServer.requestCount)
    }

    @Test
    fun upload_classifiesHttpStatusesAccurately() {
        val server = startServer()
        val cases = listOf(
            Triple(200, true, UploadFailureCategory.NONE to false),
            Triple(204, true, UploadFailureCategory.NONE to false),
            Triple(401, false, UploadFailureCategory.AUTH_ERROR to false),
            Triple(403, false, UploadFailureCategory.AUTH_ERROR to false),
            Triple(400, false, UploadFailureCategory.CLIENT_ERROR to false),
            Triple(404, false, UploadFailureCategory.CLIENT_ERROR to false),
            Triple(405, false, UploadFailureCategory.CLIENT_ERROR to false),
            Triple(422, false, UploadFailureCategory.CLIENT_ERROR to false),
            Triple(408, false, UploadFailureCategory.NETWORK_ERROR to true),
            Triple(429, false, UploadFailureCategory.RATE_LIMITED to true),
            Triple(500, false, UploadFailureCategory.SERVER_ERROR to true),
            Triple(503, false, UploadFailureCategory.SERVER_ERROR to true)
        )

        cases.forEach { (code, _, _) ->
            server.enqueue(MockResponse().setResponseCode(code))
        }

        AppSettings.saveConnection(context, server.url("/hikari/upload").toString(), "example-token")
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        for ((code, expectedSuccess, expectedPair) in cases) {
            val (expectedCategory, expectedRetryable) = expectedPair
            val result = StatusUploader.upload(context)
            assertEquals("HTTP $code success mismatch", expectedSuccess, result.success)
            assertEquals("HTTP $code retryable mismatch", expectedRetryable, result.retryable)
            assertEquals("HTTP $code category mismatch", expectedCategory, result.category)
        }
    }

    @Test
    fun callTimeout_retriesButNeverReplaysPostWithinOneAttempt() {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setResponseCode(200).setHeadersDelay(2, TimeUnit.SECONDS))
        AppSettings.saveConnection(context, server.url("/").toString(), "test-token")
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }
        StatusUploader.clientOverride = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .callTimeout(500, TimeUnit.MILLISECONDS)
            .build()
        val executor = Executors.newSingleThreadExecutor()
        try {
            repeat(2) { attempt ->
                val result = TestWorkerBuilder<StatusWorker>(context, executor)
                    .setInputData(currentConnection())
                    .setRunAttemptCount(attempt)
                    .build().doWork()
                assertTrue(result is ListenableWorker.Result.Retry)
                assertEquals(attempt + 1, server.requestCount)
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun networkReady_rejectsChangesAfterSerializationBeforeSendingHeaders() {
        val server = startServer()
        val other = startServer()
        val url = server.url("/").toString()
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }
        val changes = listOf<() -> Unit>(
            { AppSettings.saveForegroundFilter(context, AppSettings.FOREGROUND_FILTER_WHITELIST, setOf("allowed.example")) },
            { AppSettings.saveConnection(context, url, "replacement") },
            { AppSettings.saveConnection(context, other.url("/").toString(), "other") },
            { AppSettings.savePrivateMode(context, true) },
            { AppSettings.savePrivateMode(failingPrivacyContext(), false) }
        )
        for (change in changes) {
            server.enqueue(MockResponse().setResponseCode(200))
            AppSettings.saveConnection(context, url, "test-token")
            AppSettings.savePrivateMode(context, false)
            StatusUploader.clientOverride = OkHttpClient.Builder()
                .addNetworkInterceptor { chain ->
                    change()
                    chain.proceed(chain.request())
                }.build()
            val result = StatusUploader.upload(context)
            assertEquals(UploadFailureCategory.SUPERSEDED, result.category)
            assertFalse(result.retryable)
        }
        assertEquals(0, server.requestCount)
        assertEquals(0, other.requestCount)
    }

    @Test
    fun upload_handlesReadTimeoutAndMidFlightCancellation() {
        val timeoutServer = startServer()
        timeoutServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(2, TimeUnit.SECONDS)
        )
        StatusUploader.clientOverride = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .build()
        AppSettings.saveConnection(
            context,
            timeoutServer.url("/hikari/upload").toString(),
            "example-token"
        )
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val timeoutResult = StatusUploader.upload(context)
        assertFalse(timeoutResult.success)
        assertTrue(timeoutResult.retryable)
        assertEquals(UploadFailureCategory.NETWORK_ERROR, timeoutResult.category)

        val cancelServer = startServer()
        cancelServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
        )
        val token = UploadCancellationToken()
        StatusUploader.clientOverride = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .eventListener(object : EventListener() {
                override fun requestBodyEnd(call: Call, byteCount: Long) {
                    token.cancel()
                }
            })
            .build()
        AppSettings.saveConnection(
            context,
            cancelServer.url("/hikari/upload").toString(),
            "example-token"
        )

        val cancelResult = StatusUploader.upload(context, cancellationToken = token)
        assertFalse(cancelResult.success)
        assertFalse(cancelResult.retryable)
        assertEquals(UploadFailureCategory.CANCELLED, cancelResult.category)
    }

    @Test
    fun upload_midFlightSettingsRaces_applyPrivateModeAndAbortOnConnectionChange() {
        val serverA = startServer()
        val serverB = startServer(InetAddress.getByName("127.0.0.1"))
        serverA.enqueue(MockResponse().setResponseCode(200))
        serverB.enqueue(MockResponse().setResponseCode(200))

        AppSettings.saveConnection(context, serverA.url("/hikari/upload").toString(), "token-a")
        AppSettings.savePrivateMode(context, false)
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }

        DeviceStatusCollector.collectOverride = { _, _ ->
            AppSettings.savePrivateMode(context, true)
            sampleSnapshot()
        }

        val privateRaceResult = StatusUploader.upload(context)
        assertTrue(privateRaceResult.success)
        val recordedPrivate = serverA.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(recordedPrivate)
        val privateJson = JSONObject(recordedPrivate!!.body.readUtf8())
        assertEquals(SEVEN_KEYS, privateJson.keys().asSequence().toSet())
        for (key in SEVEN_KEYS) {
            assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, privateJson.getString(key))
        }

        AppSettings.savePrivateMode(context, false)
        DeviceStatusCollector.collectOverride = { _, _ ->
            AppSettings.saveConnection(context, serverB.url("/hikari/upload").toString(), "token-b")
            sampleSnapshot()
        }

        val connectionRaceResult = StatusUploader.upload(context)
        assertFalse(connectionRaceResult.success)
        assertFalse(connectionRaceResult.retryable)
        assertEquals(UploadFailureCategory.SUPERSEDED, connectionRaceResult.category)
        assertEquals(1, serverA.requestCount)
        assertEquals(0, serverB.requestCount)
    }

    @Test
    fun statusWorker_handlesStaleVersion_legacyJobs_retryBounds_andOnStoppedCancellation() {
        val serverA = startServer()
        val serverB = startServer(InetAddress.getByName("127.0.0.1"))
        serverB.enqueue(MockResponse().setResponseCode(500))
        serverB.enqueue(MockResponse().setResponseCode(500))
        serverB.enqueue(MockResponse().setResponseCode(500))
        serverB.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
        )

        val snapA = checkNotNull(AppSettings.saveConnection(
            context,
            serverA.url("/hikari/upload").toString(),
            "token-a"
        ))
        AppSettings.saveConnection(
            context,
            serverB.url("/hikari/upload").toString(),
            "token-b"
        )
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val executor = Executors.newSingleThreadExecutor()
        try {
            val staleWorker = TestWorkerBuilder<StatusWorker>(context, executor)
                .setInputData(
                    workDataOf(StatusWorker.KEY_ENQUEUED_CONNECTION_VERSION to snapA.connectionVersion)
                )
                .build()
            val staleResult = staleWorker.doWork()
            assertTrue(staleResult is ListenableWorker.Result.Failure)
            assertEquals(
                UploadFailureCategory.SUPERSEDED.name,
                staleResult.outputData.getString(StatusWorker.KEY_RESULT_CATEGORY)
            )
            assertEquals(0, serverA.requestCount)
            assertEquals(0, serverB.requestCount)

            val legacyWorker = TestWorkerBuilder<StatusWorker>(context, executor).build()
            val legacyResult = legacyWorker.doWork()
            assertTrue(legacyResult is ListenableWorker.Result.Failure)
            assertEquals(UploadFailureCategory.SUPERSEDED.name,
                legacyResult.outputData.getString(StatusWorker.KEY_RESULT_CATEGORY))
            assertEquals(0, serverB.requestCount)

            val retryAttempt0 = TestWorkerBuilder<StatusWorker>(context, executor)
                .setInputData(currentConnection())
                .setRunAttemptCount(0)
                .build()
                .doWork()
            assertTrue(retryAttempt0 is ListenableWorker.Result.Retry)

            val retryAttempt1 = TestWorkerBuilder<StatusWorker>(context, executor)
                .setInputData(currentConnection())
                .setRunAttemptCount(1)
                .build()
                .doWork()
            assertTrue(retryAttempt1 is ListenableWorker.Result.Retry)

            val finalAttempt2 = TestWorkerBuilder<StatusWorker>(context, executor)
                .setInputData(currentConnection())
                .setRunAttemptCount(2)
                .build()
                .doWork()
            assertTrue(finalAttempt2 is ListenableWorker.Result.Failure)
            assertEquals(
                UploadFailureCategory.SERVER_ERROR.name,
                finalAttempt2.outputData.getString(StatusWorker.KEY_RESULT_CATEGORY)
            )

            val requestStarted = CountDownLatch(1)
            StatusUploader.clientOverride = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .eventListener(object : EventListener() {
                    override fun requestBodyEnd(call: Call, byteCount: Long) {
                        requestStarted.countDown()
                    }
                })
                .build()

            val cancellableWorker = TestWorkerBuilder<StatusWorker>(context, executor)
                .setInputData(currentConnection()).build()
            val workerResultRef = AtomicReference<ListenableWorker.Result?>()
            val doneLatch = CountDownLatch(1)
            val runner = Thread {
                workerResultRef.set(cancellableWorker.doWork())
                doneLatch.countDown()
            }
            runner.start()

            assertTrue(requestStarted.await(3, TimeUnit.SECONDS))
            cancellableWorker.onStopped()

            assertTrue(doneLatch.await(3, TimeUnit.SECONDS))
            val cancelWorkResult = workerResultRef.get()
            assertTrue(cancelWorkResult is ListenableWorker.Result.Failure)
            assertEquals(
                UploadFailureCategory.CANCELLED.name,
                cancelWorkResult!!.outputData.getString(StatusWorker.KEY_RESULT_CATEGORY)
            )
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun failedPrivateModeCommit_blocksQueuedUploadAfterRestart() {
        assertFailedPrivacyWriteBlocksUpload { AppSettings.savePrivateMode(it, true) }
    }

    @Test
    fun failedFilterCommit_blocksQueuedUploadAfterRestart() {
        assertFailedPrivacyWriteBlocksUpload {
            AppSettings.saveForegroundFilter(it, AppSettings.FOREGROUND_FILTER_BLACKLIST, setOf("com.example.demo"))
        }
    }

    private fun failingPrivacyContext(): Context {
        // Only this process sees the failed edit. The next process reads the original file.
        return object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                if (name != "hikari_preferences") return super.getSharedPreferences(name, mode)
                val memory = super.getSharedPreferences("failed_edit", mode)
                return object : SharedPreferences by memory {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = memory.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun commit(): Boolean {
                                editor.apply()
                                return false
                            }
                        }
                    }
                }
            }
        }
    }

    private fun assertFailedPrivacyWriteBlocksUpload(change: (Context) -> Unit) {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(200))
        AppSettings.saveConnection(context, server.url("/").toString(), "")
        val queued = currentConnection()
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        val collections = AtomicInteger()
        DeviceStatusCollector.collectOverride = { _, _ ->
            collections.incrementAndGet()
            sampleSnapshot()
        }

        val failing = failingPrivacyContext()
        change(failing)
        assertTrue(AppSettings.snapshot(failing).privacyPending)
        assertFalse(StatusUploader.upload(failing).success)
        AppSettings.resetForTesting()
        assertTrue(AppSettings.snapshot(context).privacyPending)
        assertEquals(DeviceStatusSnapshot.privateSnapshot(), sampleSnapshot().toUploadPreview(context))
        AppSettings.saveDisplayDelay(context, 5)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val worker = TestWorkerBuilder<StatusWorker>(context, executor).setInputData(queued).build()
            val result = worker.doWork()
            assertEquals(0, server.requestCount)
            assertTrue(result is ListenableWorker.Result.Failure)
            assertEquals(UploadFailureCategory.INVALID_CONFIG.name,
                result.outputData.getString(StatusWorker.KEY_RESULT_CATEGORY))
            assertFalse(StatusUploader.upload(context).success)
            assertEquals(0, collections.get())
            assertEquals(0, server.requestCount)
            val confirmed = AppSettings.confirmPrivacy(
                context, false, AppSettings.FOREGROUND_FILTER_BLACKLIST, setOf("com.example.demo")
            )
            assertFalse(confirmed.privacyPending)
            assertTrue(StatusUploader.upload(context).success)
            val json = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
            assertEquals("none", json.getString("current_app_package"))
            assertEquals("none", json.getString("current_app_name"))
        } finally {
            executor.shutdownNow()
        }
    }

    private fun currentConnection() = workDataOf(
        StatusWorker.KEY_ENQUEUED_CONNECTION_VERSION to AppSettings.snapshot(context).connectionVersion
    )

    private fun startServer(address: InetAddress? = null): MockWebServer {
        return MockWebServer().also { server ->
            if (address != null) {
                server.start(address, 0)
            } else {
                server.start()
            }
            servers.add(server)
        }
    }

    private fun sampleSnapshot(): DeviceStatusSnapshot {
        return DeviceStatusSnapshot(
            model = "EXAMPLE_MODEL",
            batteryRaw = "level: 85\nstatus: 2",
            windowRaw = "mCurrentFocus=Window{1234567 u0 com.example.demo/com.example.demo.MainActivity}",
            wifiRaw = "Wifi is connected to ExampleWiFi",
            networkRaw = "LTE,NR",
            locationRaw = "0.000000,0.000000"
        )
    }

    companion object {
        private const val PREFS_NAME = "hikari_settings"
        private val SEVEN_KEYS = setOf(
            "model",
            "battery_raw",
            "wifi_raw",
            "net_raw",
            "location_raw",
            "current_app_package",
            "current_app_name"
        )
    }
}
