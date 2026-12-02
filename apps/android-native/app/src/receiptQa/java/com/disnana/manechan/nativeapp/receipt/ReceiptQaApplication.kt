package com.disnana.manechan.nativeapp.receipt

import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.AtomicFile
import com.disnana.manechan.nativeapp.credits.CreditWalletOwner
import com.disnana.manechan.nativeapp.proof.AndroidDeviceProof
import com.disnana.manechan.nativeapp.proof.DeviceChallenge
import com.disnana.manechan.nativeapp.proof.DeviceCommitment
import com.disnana.manechan.nativeapp.proof.DeviceProofMethod
import com.disnana.manechan.nativeapp.proof.deviceCommitment
import com.disnana.manechan.nativeapp.proof.verifyDeviceChallenge
import java.io.File
import java.io.FileNotFoundException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONException
import org.json.JSONObject

internal class ReceiptQaApplication : Application(), ReceiptConnectionOwner, CreditWalletOwner {
    override val receiptConnection by lazy {
        checkOfflinePackage()
        val result = AtomicFile(File(noBackupFilesDir, "synthetic-receipt-server-v1.json"))
        val issuer = creditWalletSource.issuerNodeId
        val session = ReceiptProofSession(qaAccountId, issuer, 1L)
        val endpoint = SyntheticReceiptProofEndpoint(ReceiptQaTransport(result))
        val transport = ProvedReceiptTransport({ session }, AndroidDeviceProof::sign, endpoint, SystemClock::elapsedRealtime)
        val preferences = getSharedPreferences("receipt-diagnostics-v1", MODE_PRIVATE)
        val probeAttempts = AtomicInteger()
        val diagnostics = ReceiptDiagnostics(
            enabled = preferences.getBoolean("enabled", false),
            nodeId = issuer,
            persistEnabled = { enabled -> preferences.edit().putBoolean("enabled", enabled).commit() },
            checkWithoutImage = {
                if (probeAttempts.incrementAndGet() % 2 == 1) checkSyntheticDeviceProof(issuer)
                else ReceiptProbeResult(ReceiptTraceOutcome.HttpError, 503)
            },
        )
        ReceiptConnection(ReceiptClient(transport, diagnostics), qaAccountId, diagnostics)
    }

    override val creditWalletSource by lazy {
        checkOfflinePackage()
        SyntheticCreditWallet(qaAccountId)
    }

    private fun checkOfflinePackage() {
        check(packageName == "com.disnana.mane_chan.native.receiptqa" &&
            applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        )
    }
}

private fun checkSyntheticDeviceProof(issuer: String): ReceiptProbeResult {
    val operation = deviceCommitment(
        DeviceProofMethod.POST, "/v1/ai/receipt-jobs/diagnostic-probe", ByteArray(0),
    )
    val challenge = DeviceChallenge(UUID.randomUUID().toString(), UUID.randomUUID().toString(), issuer, operation.windowMillis)
    val identity = AndroidDeviceProof.publicIdentity()
    val received = SystemClock.elapsedRealtime()
    challenge.validate(operation, issuer)
    val signature = AndroidDeviceProof.sign(challenge.value)
    if (challenge.remainingMillis(received, SystemClock.elapsedRealtime()) == 0L) {
        return ReceiptProbeResult(ReceiptTraceOutcome.Timeout)
    }
    return if (verifyDeviceChallenge(identity, challenge.value, signature)) ReceiptProbeResult()
    else ReceiptProbeResult(ReceiptTraceOutcome.InvalidResponse)
}

/** A local, one-use challenge issued for a single session and operation. */
private class SyntheticReceiptProofEndpoint(private val transport: ReceiptQaTransport) : ReceiptProofEndpoint {
    private data class Issued(val session: ReceiptProofSession, val commitment: DeviceCommitment, val proof: DeviceChallenge)
    private val identity by lazy(AndroidDeviceProof::publicIdentity)
    private var issued: Issued? = null

    override suspend fun acquire(session: ReceiptProofSession, commitment: DeviceCommitment): ReceivedReceiptChallenge {
        // Initialize the test key before stamping when the challenge was received.
        check(identity.fingerprint.isNotEmpty())
        val challenge = DeviceChallenge(UUID.randomUUID().toString(), UUID.randomUUID().toString(), session.issuer, commitment.windowMillis)
        issued = Issued(session, commitment, challenge)
        return ReceivedReceiptChallenge(challenge, SystemClock.elapsedRealtime())
    }

    override suspend fun dispatch(session: ReceiptProofSession, request: SignedReceiptRequest): ReceiptTransportResponse {
        val expected = issued
        issued = null
        val commitment = request.commitment
        val actual = deviceCommitment(commitment.method, commitment.path, request.body)
        if (expected != Issued(session, actual, request.challenge) || actual != commitment ||
            !verifyDeviceChallenge(identity, request.challenge.value, request.signature)
        ) return qaResponse(403, """{"error":"receipt_auth_failed"}""")
        val method = if (commitment.method == DeviceProofMethod.GET) ReceiptHttpMethod.GET else ReceiptHttpMethod.POST
        val expectedAccount = if (commitment.path == "/v1/ai/receipt-config") null else session.accountId
        return transport.execute(method, commitment.path, expectedAccount, request.body.toString(Charsets.UTF_8))
    }
}

private const val qaAccountId = "synthetic-receipt-qa"
private const val qaPriceVersion = "synthetic-receipt-qa-v1"
private const val qaMaximumImageBytes = 2_000_000L
private const val qaConfig =
    """{"price_version":"$qaPriceVersion","credits_per_image":1,"max_groups":4,"max_images_per_group":2,"max_total_images":4,"max_image_bytes":$qaMaximumImageBytes,"max_total_image_bytes":8000000,"max_image_pixels":4000000,"max_json_bytes":4194304}"""
private const val qaJobBase = "/v1/ai/receipt-jobs/"

/** Simulates the receipt protocol locally. Only the synthetic response is retained. */
private class ReceiptQaTransport(private val result: AtomicFile) {
    fun execute(method: ReceiptHttpMethod, path: String, accountId: String?, body: String): ReceiptTransportResponse = synchronized(result) {
        if (method == ReceiptHttpMethod.GET && path == "/v1/ai/receipt-config" &&
            accountId == null
        ) return@synchronized qaResponse(200, qaConfig)
        if (accountId != qaAccountId || !path.startsWith(qaJobBase)) {
            return@synchronized qaResponse(403, """{"error":"receipt_auth_failed"}""")
        }
        val id = path.removePrefix(qaJobBase)
        if (!receiptIdentifier.matches(id)) return@synchronized qaInvalidRequest()
        if (method == ReceiptHttpMethod.GET) {
            val stored = try {
                result.readFully().takeIf { ReceiptJson.parseJob(it, id).id == id }
            } catch (_: FileNotFoundException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: JSONException) {
                null
            }
            return@synchronized stored?.let { ReceiptTransportResponse(200, it) }
                ?: qaResponse(404, """{"error":"receipt_not_found"}""")
        }
        val job = try {
            createSyntheticJob(id, body)
        } catch (_: IllegalArgumentException) {
            return@synchronized qaInvalidRequest()
        } catch (_: IllegalStateException) {
            return@synchronized qaInvalidRequest()
        } catch (_: JSONException) {
            return@synchronized qaInvalidRequest()
        }
        val answer = receiptLocalResultJson(job).toString().toByteArray(Charsets.UTF_8)
        val stream = result.startWrite()
        try {
            stream.write(answer)
            result.finishWrite(stream)
        } catch (error: Exception) {
            result.failWrite(stream)
            throw error
        }
        ReceiptTransportResponse(200, answer)
    }
}

private fun createSyntheticJob(id: String, body: String): ReceiptJob {
    val raw = JSONObject(body)
    val mode = ReceiptMode.Standard
    require(raw.getString("price_version") == qaPriceVersion && raw.getString("mode") == mode.wireName)
    val groups = raw.getJSONObject("request").getJSONArray("groups")
    require(groups.length() in 1..4)
    var imageCount = 0L
    val results = List(groups.length()) { index ->
        val group = groups.getJSONObject(index)
        val groupId = group.getString("id")
        require(receiptIdentifier.matches(groupId))
        val images = group.getJSONArray("images")
        require(images.length() in 1..2)
        imageCount += images.length()
        val sourceIds = List(images.length()) { page ->
            val image = images.getJSONObject(page)
            val imageId = image.getString("id")
            require(receiptIdentifier.matches(imageId))
            val mimeType = image.getString("mime_type")
            val type = requireNotNull(ReceiptImageType.entries.firstOrNull { it.mimeType == mimeType })
            val bytes = Base64.getDecoder().decode(image.getString("data"))
            require(bytes.size.toLong() in 1..qaMaximumImageBytes && type.matches(bytes))
            imageId
        }
        val amount = (index + 1) * 120L
        val document = ReceiptDocument(
            sourceImageIds = sourceIds, documentType = "itemized_receipt", status = ReceiptDocumentStatus.Success,
            quality = null, merchant = "端末内QAの合成書類 ${index + 1}", date = "2026-11-24", currency = "JPY",
            subtotalMinor = amount, discountMinor = null, taxMinor = null, totalMinor = amount,
            items = listOf(ReceiptItem("合成の品目", amount)), payments = emptyList(),
        )
        ReceiptGroupResult(groupId, ReceiptJobState.COMPLETED, listOf(document), null)
    }
    require(imageCount in 1..4 && raw.getLong("maximum_credit") == imageCount)
    return ReceiptJob(
        id = id, state = ReceiptJobState.COMPLETED, accepted = true, settled = true,
        priceVersion = qaPriceVersion, maximumCredit = imageCount, finalCredit = imageCount, mode = mode,
        deadline = null, resultExpiresAt = null, resultExpired = false, groups = results,
    )
}

private fun qaInvalidRequest() = qaResponse(400, """{"error":"invalid_receipt_request"}""")

private fun qaResponse(status: Int, body: String) = ReceiptTransportResponse(status, body.toByteArray(Charsets.UTF_8))
