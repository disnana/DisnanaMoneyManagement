package com.disnana.manechan.nativeapp.receipt

import com.disnana.manechan.nativeapp.proof.DeviceChallenge
import com.disnana.manechan.nativeapp.proof.DeviceCommitment
import com.disnana.manechan.nativeapp.proof.DeviceProofMethod
import com.disnana.manechan.nativeapp.proof.deviceCommitment
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** The authorized session owner must change the generation whenever authorization is replaced. */
internal data class ReceiptProofSession(val accountId: String, val issuer: String, val generation: Long)
internal data class ReceivedReceiptChallenge(val proof: DeviceChallenge, val receivedAtMillis: Long)

internal class SignedReceiptRequest(
    val commitment: DeviceCommitment,
    val challenge: DeviceChallenge,
    val signature: String,
    val body: ByteArray,
    val maxResponseBytes: Int,
)

/** This seam has no HTTP implementation. A real endpoint must enforce bounded reads and reject redirects. */
internal interface ReceiptProofEndpoint {
    suspend fun acquire(session: ReceiptProofSession, commitment: DeviceCommitment): ReceivedReceiptChallenge
    suspend fun dispatch(session: ReceiptProofSession, request: SignedReceiptRequest): ReceiptTransportResponse
}

/** Builds and dispatches one authorized receipt attempt. Callers recover an uncertain upload by polling its ID. */
internal class ProvedReceiptTransport(
    private val currentSession: () -> ReceiptProofSession?,
    private val sign: suspend (String) -> String,
    private val endpoint: ReceiptProofEndpoint,
    private val elapsedMillis: () -> Long,
) : ReceiptTransport {
    private val serial = Mutex()

    override suspend fun execute(request: ReceiptTransportRequest): ReceiptTransportResponse {
        val uploading = request.method == ReceiptHttpMethod.POST
        val session = currentSession() ?: throw ReceiptTransportFailure(401, "login_required", false)
        if (request.expectedAccountId != null && request.expectedAccountId != session.accountId) {
            throw ReceiptTransportFailure(401, "account_changed", false)
        }
        val job = request.path.startsWith("/v1/ai/receipt-jobs/") &&
            receiptIdentifier.matches(request.path.removePrefix("/v1/ai/receipt-jobs/"))
        val config = !uploading && request.path == "/v1/ai/receipt-config"
        if ((!config && !job) || (job && request.expectedAccountId == null) || uploading != (request.body != null)
        ) throw ReceiptTransportFailure(400, "invalid_receipt_request", false)
        val body = request.body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val commitment = try {
            deviceCommitment(if (uploading) DeviceProofMethod.POST else DeviceProofMethod.GET, request.path, body)
        } catch (_: IllegalArgumentException) {
            throw ReceiptTransportFailure(400, "invalid_receipt_request", false)
        }
        if (commitment.windowMillis != request.challengeWindowMillis) {
            throw ReceiptTransportFailure(400, "invalid_receipt_request", false)
        }
        var dispatched = false

        suspend fun checkSession() {
            currentCoroutineContext().ensureActive()
            if (currentSession() != session) {
                throw ReceiptTransportFailure(401, "account_changed", dispatched && uploading)
            }
        }
        fun timedOut(): Nothing = throw ReceiptTransportFailure(null, "receipt_timeout", dispatched && uploading)

        return try {
            withTimeoutOrNull(request.deadlineMillis) {
                serial.withLock {
                    checkSession()
                    val requestedAt = elapsedMillis()
                    val handshakeMillis = if (uploading) 8_000L else 4_000L
                    val received = withTimeoutOrNull(handshakeMillis) {
                        endpoint.acquire(session, commitment)
                    } ?: timedOut()
                    checkSession()
                    if (elapsedMillis() - requestedAt >= handshakeMillis) timedOut()
                    val proof = received.proof
                    try {
                        proof.validate(commitment, session.issuer)
                        require(received.receivedAtMillis in requestedAt..elapsedMillis())
                    } catch (_: IllegalArgumentException) {
                        throw ReceiptTransportFailure(null, "invalid_receipt_response", false)
                    }

                    val signature = try {
                        sign(proof.value)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: IllegalStateException) {
                        throw ReceiptTransportFailure(null, "invalid_receipt_response", false)
                    }
                    checkSession()
                    val left = proof.remainingMillis(received.receivedAtMillis, elapsedMillis())
                    if (left == 0L) timedOut()
                    val signed = SignedReceiptRequest(commitment, proof, signature, body, request.maxResponseBytes)
                    val answer = withTimeoutOrNull(left) {
                        checkSession()
                        dispatched = true
                        endpoint.dispatch(session, signed)
                    } ?: timedOut()
                    checkSession()
                    answer
                }
            } ?: timedOut()
        } catch (error: ReceiptTransportFailure) {
            if (!dispatched && error.mayHaveCommitted) throw ReceiptTransportFailure(error.status, error.code, false)
            throw error
        } catch (_: GeneralSecurityException) {
            throw ReceiptTransportFailure(null, "invalid_receipt_response", dispatched && uploading)
        } catch (_: ProviderException) {
            throw ReceiptTransportFailure(null, "invalid_receipt_response", dispatched && uploading)
        } catch (_: IOException) {
            throw ReceiptTransportFailure(null, "receipt_unavailable", dispatched && uploading)
        }
    }
}
