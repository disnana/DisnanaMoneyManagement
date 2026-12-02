package com.disnana.manechan.nativeapp.receipt

import com.disnana.manechan.nativeapp.proof.DeviceChallenge
import com.disnana.manechan.nativeapp.proof.DeviceCommitment
import com.disnana.manechan.nativeapp.proof.DeviceProofMethod
import com.disnana.manechan.nativeapp.proof.deviceCommitment
import com.disnana.manechan.nativeapp.proof.devicePublicIdentity
import com.disnana.manechan.nativeapp.proof.signDeviceChallenge
import com.disnana.manechan.nativeapp.proof.verifyDeviceChallenge
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking

fun main() = runBlocking {
    val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    val identity = devicePublicIdentity(key.public)
    val original = ReceiptProofSession("offline-account", "offline-node", 1)
    var session = original
    var now = 100L
    var onAcquire = {}
    var onSign = {}
    var onDispatch = {}
    var wrongIssuer = false
    var answer = ReceiptTransportResponse(200, ByteArray(0))
    val sent = mutableListOf<SignedReceiptRequest>()
    val endpoint = object : ReceiptProofEndpoint {
        override suspend fun acquire(session: ReceiptProofSession, commitment: DeviceCommitment): ReceivedReceiptChallenge {
            onAcquire()
            val issuer = if (wrongIssuer) "other-node" else session.issuer
            return ReceivedReceiptChallenge(DeviceChallenge("offline.challenge", "synthetic-id", issuer, commitment.windowMillis), now)
        }

        override suspend fun dispatch(session: ReceiptProofSession, request: SignedReceiptRequest): ReceiptTransportResponse {
            check(verifyDeviceChallenge(identity, request.challenge.value, request.signature))
            check(deviceCommitment(request.commitment.method, request.commitment.path, request.body) == request.commitment)
            sent += request
            onDispatch()
            return answer
        }
    }
    val transport = ProvedReceiptTransport({ session }, { challenge -> onSign(); signDeviceChallenge(key.private, challenge) }, endpoint, { now })
    val body = "{\"label\":\"合成レシート\",\"count\":2}\n"
    val upload = ReceiptTransportRequest(ReceiptHttpMethod.POST, "/v1/ai/receipt-jobs/qa-id", body, original.accountId, 60_000L, 80_000L, 1024)
    check(transport.execute(upload).status == 200)
    check(sent.single().body.contentEquals(body.toByteArray(Charsets.UTF_8)))
    check(sent.single().commitment.bodySha256 == "6cceab202af726a1be5a0af3f761a9634af3815fc8265cd9632b4c805128eb96")
    sent.clear()

    suspend fun failure(): ReceiptTransportFailure = runCatching { transport.execute(upload) }.exceptionOrNull() as ReceiptTransportFailure
    wrongIssuer = true
    check(!failure().mayHaveCommitted && sent.isEmpty())
    wrongIssuer = false
    onAcquire = { session = original.copy(generation = 2) }
    check(failure().code == "account_changed" && sent.isEmpty())
    session = original
    onAcquire = { now += 8_000L }
    check(failure().code == "receipt_timeout" && sent.isEmpty())
    onAcquire = {}
    onSign = { session = original.copy(generation = 2) }
    check(failure().code == "account_changed" && sent.isEmpty())
    session = original
    onSign = { throw CancellationException("synthetic cancellation") }
    check(runCatching { transport.execute(upload) }.exceptionOrNull() is CancellationException && sent.isEmpty())
    onSign = { now += 60_000L }
    check(failure().code == "receipt_timeout" && sent.isEmpty())
    onSign = {}
    onDispatch = { session = original.copy(generation = 2) }
    val accountChanged = failure()
    check(accountChanged.code == "account_changed" && accountChanged.mayHaveCommitted && sent.size == 1)
    session = original
    onDispatch = {}
    sent.clear()

    val store = object : ReceiptPendingStore {
        private var value: PendingReceipt? = null
        override fun read(accountId: String) = value
        override fun reserve(accountId: String, pending: PendingReceipt): Boolean {
            if (value != null) return false
            value = pending
            return true
        }
        override fun clear(accountId: String, pending: PendingReceipt): Boolean {
            if (value != pending) return false
            value = null
            return true
        }
    }
    val workflow = ReceiptWorkflow(ReceiptClient(transport), store, original.accountId, { 1L }, { "qa-id" })
    val config = ReceiptConfig("test", 1, ReceiptLimits(1, 1, 1, 1024, 1024, 1024, 2048), null, false,
        listOf(ReceiptTariff(ReceiptMode.Standard, "test", 1000, null)))
    val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1, 2, 3, 4, 5)
    val groups = listOf(ReceiptGroupInput("paper", listOf(ReceiptImageInput("image", ReceiptImageType.Jpeg, jpeg, 1, 1))))
    onDispatch = { throw IOException("synthetic reply lost after request was sent") }
    check(workflow.submit(config, config.quote(1), groups) is ReceiptProgress.Awaiting)
    check(store.read(original.accountId)?.id == "qa-id")
    check(sent.single().commitment.method == DeviceProofMethod.POST)
    onDispatch = {}
    answer = ReceiptTransportResponse(200,
        """{"id":"qa-id","state":"PROCESSING","accepted":true,"settled":false,"price_version":"test","maximum_credit":1,"final_credit":null,"groups":[]}""".toByteArray())
    check(workflow.poll() is ReceiptProgress.Observed)
    check(sent.map { it.commitment.method } == listOf(DeviceProofMethod.POST, DeviceProofMethod.GET))
    check(sent.all { it.commitment.path == "/v1/ai/receipt-jobs/qa-id" })
    check(sent.last().body.isEmpty())
    println("PASS signed bytes, wrong issuer and stale session fences, expiry, and lost-response GET without repeated POST")
}
