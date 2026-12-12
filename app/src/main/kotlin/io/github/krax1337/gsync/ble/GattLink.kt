package io.github.krax1337.gsync.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import io.github.krax1337.gsync.protocol.ActivityRecord
import io.github.krax1337.gsync.protocol.Feature
import io.github.krax1337.gsync.protocol.ProtocolException
import io.github.krax1337.gsync.protocol.toHex
import io.github.krax1337.gsync.protocol.u
import io.github.krax1337.gsync.watch.MissingWriteAck
import io.github.krax1337.gsync.watch.SyncTrace
import io.github.krax1337.gsync.watch.WatchLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/** The link went away, or never came up. */
class LinkLostException(message: String, internal val disconnectStatus: Int? = null) : IOException(message)

/**
 * GATT connection to the watch's "all features" service.
 *
 * Three pairs of characteristics, each a request side and a data side:
 * - features: requests go to one characteristic, the answer is a notification on the other, which
 *   also takes the writes;
 * - clock blocks: the same arrangement for the large time tables, whose answers arrive in pieces.
 *   Only watches that keep their clock in blocks have this pair; the others are served without it;
 * - records: where a watch that counts steps hands out its activity record, again in pieces. A
 *   watch that counts nothing can have this pair as well (the GW-BX5600 does), so its
 *   notifications are not switched on with the others but when a record is first asked for: a
 *   watch that is never asked sees nothing of it.
 *
 * One operation is in flight at a time.
 */
@SuppressLint("MissingPermission") // The service only runs once Bluetooth permissions are granted.
class GattLink private constructor(internal val record: (String) -> Unit) : WatchLink, AutoCloseable {
    private lateinit var gatt: BluetoothGatt
    private lateinit var requestChar: BluetoothGattCharacteristic
    private lateinit var featureChar: BluetoothGattCharacteristic
    private var blockRequestChar: BluetoothGattCharacteristic? = null
    private var blockChar: BluetoothGattCharacteristic? = null
    private var recordRequestChar: BluetoothGattCharacteristic? = null
    private var recordChar: BluetoothGattCharacteristic? = null

    private val ready = CompletableDeferred<Unit>()
    private val lost = CompletableDeferred<String>()
    private val notifications = Channel<ByteArray>(Channel.UNLIMITED)
    private val blockPieces = Channel<ByteArray>(Channel.UNLIMITED)
    private val writeAcks = Channel<Int>(Channel.UNLIMITED)
    private val recordAnswers = Channel<ByteArray>(Channel.UNLIMITED)
    private val recordPieces = Channel<ByteArray>(Channel.UNLIMITED)
    private val subscriptions = Channel<Int>(Channel.UNLIMITED)
    private val operation = Mutex()

    @Volatile
    internal var syncTrace: SyncTrace? = null

    /** Characteristics still waiting to have their notifications switched on. */
    private val toSubscribe = ArrayDeque<BluetoothGattCharacteristic>()

    /** Whether the record pair has its notifications switched on. Only touched inside [operation]. */
    private var recordsSubscribed = false

    override suspend fun request(vararg request: Int): ByteArray = operation.withLock {
        notifications.drain() // Anything the watch sent unasked.
        val bytes = ByteArray(request.size) { request[it].toByte() }
        send(requestChar, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        withTimeoutOrNull(RESPONSE_TIMEOUT_MS) { awaitResponse(bytes) }
            ?: throw LinkLostException("No answer to request ${bytes.toHex()}")
    }

    override suspend fun write(frame: ByteArray) = operation.withLock {
        send(featureChar, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
    }

    override suspend fun requestBlock(request: ByteArray, size: Int): ByteArray = operation.withLock {
        val characteristic = blockRequestChar ?: throw ProtocolException(NO_BLOCKS)
        blockPieces.drain()
        send(characteristic, request, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        withTimeoutOrNull(BLOCK_TIMEOUT_MS) {
            var block = ByteArray(0)
            while (block.size < size) block += blockPieces.receive()
            block
        } ?: throw LinkLostException("Incomplete answer to block request ${request.toHex()}")
    }

    override suspend fun writeBlock(block: ByteArray) = operation.withLock {
        send(blockChar ?: throw ProtocolException(NO_BLOCKS), block, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
    }

    override suspend fun requestRecord(request: ByteArray): ByteArray = operation.withLock {
        val requestSide = recordRequestChar ?: throw ProtocolException(NO_RECORDS)
        val dataSide = recordChar ?: throw ProtocolException(NO_RECORDS)
        if (!recordsSubscribed) {
            subscribe(requestSide)
            subscribe(dataSide)
            recordsSubscribed = true
        }
        recordAnswers.drain()
        recordPieces.drain()
        send(requestSide, request, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        val size = withTimeoutOrNull(RESPONSE_TIMEOUT_MS) { awaitRecordSize(request) }
            ?: throw LinkLostException("No answer to record request ${request.toHex()}")
        withTimeoutOrNull(BLOCK_TIMEOUT_MS) {
            var record = ByteArray(0)
            while (record.size < size) record += recordPieces.receive()
            record
        } ?: throw LinkLostException("Incomplete answer to record request ${request.toHex()}")
    }

    /** Suspends until the connection ends and returns why. */
    suspend fun awaitLost(): String = lost.await()

    fun disconnect() {
        record("app requested disconnect")
        gatt.disconnect()
    }

    override fun close() {
        record("app closing GATT")
        fail("Closed")
        gatt.disconnect()
        gatt.close()
    }

    private suspend fun awaitResponse(request: ByteArray): ByteArray {
        while (true) {
            val frame = notifications.receive()
            if (frame.startsWith(request)) return frame
            if (frame.isNotEmpty() && frame.u(0) == Feature.ERROR) {
                throw ProtocolException("Watch rejected request ${request.toHex()}: ${frame.toHex()}")
            }
        }
    }

    private suspend fun awaitRecordSize(request: ByteArray): Int {
        while (true) {
            val size = ActivityRecord.announcedSize(request, recordAnswers.receive()) ?: continue
            // A length nobody could mean must not be waited for.
            if (size !in 1..MAX_RECORD) throw ProtocolException("Watch announced a record of $size bytes")
            return size
        }
    }

    private suspend fun send(characteristic: BluetoothGattCharacteristic, bytes: ByteArray, writeType: Int) {
        val trace = syncTrace
        val channel = characteristic.uuid.toString().substring(4, 8)
        val opcode = bytes.firstOrNull()?.toInt()?.and(255)
        val timeWrite = characteristic.uuid == FEATURE && opcode == Feature.TIME
        val summary = frameSummary(bytes, characteristic.uuid == REQUEST || characteristic.uuid == FEATURE)
        val message = "submit char=$channel $summary type=$writeType props=${characteristic.properties}"
        record(message)
        trace?.event(message)
        var started = gatt.writeCharacteristic(characteristic, bytes, writeType)
        // Android lets one write at a time through to a device, whichever app it comes from: with
        // another watch app on the phone talking to the same watch, ours has to wait its turn.
        var waitedMs = 0L
        while (started == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY && waitedMs < BUSY_TIMEOUT_MS) {
            delay(BUSY_RETRY_MS)
            waitedMs += BUSY_RETRY_MS
            started = gatt.writeCharacteristic(characteristic, bytes, writeType)
        }
        val result = "submit result=$started busy_wait_ms=$waitedMs"
        record(result)
        trace?.event(result)
        if (timeWrite && started != BluetoothStatusCodes.SUCCESS) record("0x09 outcome=local_submit_refused status=$started")
        if (started != BluetoothStatusCodes.SUCCESS) throw LinkLostException("Write refused by Bluetooth stack ($started)")
        val status = try {
            withTimeoutOrNull(BLOCK_TIMEOUT_MS) { writeAcks.receive() }
        } catch (e: LinkLostException) {
            record("link lost before write callback: ${e.message}")
            // A clean disconnect or a link supervision timeout can end the one-shot exchange.
            if (!timeWrite || (e.disconnectStatus != 0 && e.disconnectStatus != CONNECTION_TIMEOUT)) throw e
            null
        }
        if (timeWrite) {
            while (true) {
                val reply = notifications.tryReceive().getOrNull() ?: break
                if (reply.firstOrNull() == Feature.ERROR.toByte()) {
                    throw ProtocolException("Watch rejected the time: ${reply.toHex()}")
                }
            }
        }
        if (status == null) {
            val detail = "missing write callback char=$channel timeout_ms=$BLOCK_TIMEOUT_MS"
            record(detail)
            trace?.event(detail)
            val message = "Write of ${bytes.size} bytes was not acknowledged"
            if (timeWrite) throw MissingWriteAck(message)
            throw LinkLostException(message)
        }
        if (status != BluetoothGatt.GATT_SUCCESS) throw ProtocolException("Watch refused ${bytes.take(2).toByteArray().toHex()}… (status $status)")
    }

    /** Switches on the notifications of a characteristic that was left alone while the link came up. */
    private suspend fun subscribe(characteristic: BluetoothGattCharacteristic) {
        val config = characteristic.getDescriptor(CLIENT_CONFIG) ?: throw ProtocolException(NO_RECORDS)
        gatt.setCharacteristicNotification(characteristic, true)
        val started = gatt.writeDescriptor(config, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        if (started != BluetoothStatusCodes.SUCCESS) throw LinkLostException("Subscription refused by Bluetooth stack ($started)")
        val status = withTimeoutOrNull(BLOCK_TIMEOUT_MS) { subscriptions.receive() }
            ?: throw LinkLostException("Subscription was not acknowledged")
        if (status != BluetoothGatt.GATT_SUCCESS) throw ProtocolException("Watch refused a subscription (status $status)")
    }

    private fun fail(reason: String, disconnectStatus: Int? = null) {
        if (!lost.complete(reason)) return
        val cause = LinkLostException(reason, disconnectStatus)
        ready.completeExceptionally(cause)
        notifications.close(cause)
        blockPieces.close(cause)
        writeAcks.close(cause)
        recordAnswers.close(cause)
        recordPieces.close(cause)
        subscriptions.close(cause)
    }

    private fun subscribeNext(gatt: BluetoothGatt) {
        val characteristic = toSubscribe.removeFirstOrNull()
        if (characteristic == null) {
            // The clock blocks are up to 133 bytes: with the default 23-byte MTU every write of one
            // would take a dozen round trips.
            if (!gatt.requestMtu(MTU)) ready.complete(Unit)
            return
        }
        val config = characteristic.getDescriptor(CLIENT_CONFIG)
        gatt.setCharacteristicNotification(characteristic, true)
        val started = config?.let { gatt.writeDescriptor(it, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
        if (started != BluetoothStatusCodes.SUCCESS) fail("Could not subscribe to the watch ($started)")
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            record("connection state=$newState status=$status")
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                // Short connection interval: the whole exchange takes about a second, and the
                // time write lands within a few milliseconds of when it was issued.
                record("high connection priority requested=${gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)}")
                if (!gatt.discoverServices()) fail("Service discovery did not start")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                syncTrace?.event("disconnected status=$status")
                fail("Disconnected (status $status)", status)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            record("services discovered status=$status")
            val service = gatt.getService(SERVICE)
            val request = service?.getCharacteristic(REQUEST)
            val feature = service?.getCharacteristic(FEATURE)
            if (status != BluetoothGatt.GATT_SUCCESS || request == null || feature == null) {
                return fail("Not a supported Casio watch (status $status)")
            }
            record("features request_props=${request.properties} data_props=${feature.properties} " +
                "service_count=${gatt.services.size} casio_chars=" +
                service.characteristics.joinToString(",") { "${it.uuid.toString().substring(4, 8)}/${it.properties}" })
            requestChar = request
            featureChar = feature
            blockRequestChar = service.getCharacteristic(BLOCK_REQUEST)
            blockChar = service.getCharacteristic(BLOCK)
            recordRequestChar = service.getCharacteristic(RECORD_REQUEST)
            recordChar = service.getCharacteristic(RECORD)
            toSubscribe += feature
            blockChar?.let { toSubscribe += it }
            subscribeNext(gatt)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            record("descriptor write char=${descriptor.characteristic.uuid.toString().substring(4, 8)} status=$status")
            // Once the link is ready, the only subscriptions are those an operation is waiting for.
            if (ready.isCompleted) {
                subscriptions.trySend(status)
                return
            }
            if (status == BluetoothGatt.GATT_SUCCESS) subscribeNext(gatt) else fail("Could not subscribe to the watch (status $status)")
        }

        override fun onPhyUpdate(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
            record("PHY tx=$txPhy rx=$rxPhy status=$status")
        }

        override fun onServiceChanged(gatt: BluetoothGatt) {
            record("remote services changed")
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            record("MTU=$mtu status=$status")
            // A refused MTU is not fatal: Android then splits long writes itself.
            ready.complete(Unit)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == FEATURE) record("notification char=002d ${frameSummary(value)}")
            when (characteristic.uuid) {
                FEATURE -> notifications.trySend(value)
                BLOCK -> blockPieces.trySend(value)
                RECORD_REQUEST -> recordAnswers.trySend(value)
                RECORD -> recordPieces.trySend(value)
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            val message = "write callback char=${characteristic.uuid.toString().substring(4, 8)} status=$status"
            record(message)
            syncTrace?.event(message)
            writeAcks.trySend(status)
        }
    }

    companion object {
        private val SERVICE: UUID = UUID.fromString("26eb000d-b012-49a8-b1f8-394fb2032b0f")
        private val REQUEST: UUID = UUID.fromString("26eb002c-b012-49a8-b1f8-394fb2032b0f")
        private val FEATURE: UUID = UUID.fromString("26eb002d-b012-49a8-b1f8-394fb2032b0f")
        private val BLOCK_REQUEST: UUID = UUID.fromString("26eb002e-b012-49a8-b1f8-394fb2032b0f")
        private val BLOCK: UUID = UUID.fromString("26eb002f-b012-49a8-b1f8-394fb2032b0f")
        private val RECORD_REQUEST: UUID = UUID.fromString("26eb0023-b012-49a8-b1f8-394fb2032b0f")
        private val RECORD: UUID = UUID.fromString("26eb0024-b012-49a8-b1f8-394fb2032b0f")
        private val CLIENT_CONFIG: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val CONNECTION_TIMEOUT = 0x08
        private const val MTU = 256
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val RESPONSE_TIMEOUT_MS = 3_000L
        private const val BLOCK_TIMEOUT_MS = 5_000L
        private const val MAX_RECORD = 4096
        private const val BUSY_RETRY_MS = 50L
        private const val BUSY_TIMEOUT_MS = 3_000L
        private const val NO_BLOCKS = "This watch has no clock block characteristics"
        private const val NO_RECORDS = "This watch has no record characteristics"

        /** Connects to an advertising watch and returns once it is ready for requests. */
        suspend fun open(context: Context, device: BluetoothDevice, record: (String) -> Unit): GattLink {
            val link = GattLink(record)
            record("connectGatt start")
            // The replacement (BluetoothGattConnectionSettings) only exists from API 37.
            @Suppress("DEPRECATION")
            link.gatt = device.connectGatt(context, false, link.callback, BluetoothDevice.TRANSPORT_LE)
            try {
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) { link.ready.await() }
                    ?: throw LinkLostException("Connection timed out")
            } catch (e: Throwable) {
                link.close()
                throw e
            }
            return link
        }
    }
}

private fun Channel<ByteArray>.drain() {
    while (tryReceive().isSuccess) {
        // Discard.
    }
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

/** Limit raw frames to the clock exchange and device error replies. */
internal fun frameSummary(bytes: ByteArray, feature: Boolean = true): String {
    if (!feature) return "bytes=${bytes.size}"
    val opcode = bytes.firstOrNull()?.toInt()?.and(255)
    val raw = when (opcode) {
        Feature.TRIGGER -> if (bytes.size > 8) " reason=${bytes.u(8)}" else ""
        Feature.TIME, Feature.AUTO_SYNC, Feature.DST_STATE, Feature.ZONE, Feature.CITY_NAME, Feature.ERROR ->
            " frame=" + bytes.take(32).toByteArray().toHex()
        else -> ""
    }
    return "opcode=${opcode?.toString(16)?.padStart(2, '0') ?: "-"} bytes=${bytes.size}$raw"
}
