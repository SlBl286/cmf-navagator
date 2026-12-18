package com.cmfnavigator.companion.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

// Android BLE GATT link for CMF Watch Pro 2 (MIT, adapted from `fmctools/companion`).

class BleError(message: String) : Exception(message)

@SuppressLint("MissingPermission")
class BleLink(private val context: Context) : Link {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private var gatt: BluetoothGatt? = null
    private val chars = mutableMapOf<String, BluetoothGattCharacteristic>()
    private val handlers = CopyOnWriteArrayList<(String, ByteArray) -> Unit>()
    private val ops = Mutex()

    private class Step(val op: Op, val done: CompletableDeferred<Unit> = CompletableDeferred())
    private enum class Op { CONNECT, MTU, SERVICES, DESCRIPTOR, WRITE }

    @Volatile private var step: Step? = null
    @Volatile private var dropped = false
    @Volatile private var mtu = 23

    var watchId: String? = null
        private set
    var watchName: String? = null
        private set
    var onDisconnected: (() -> Unit)? = null

    suspend fun connect(scan: Boolean = true) {
        val adapter = manager?.adapter ?: throw BleError("Thiết bị không hỗ trợ Bluetooth")
        if (!adapter.isEnabled) throw BleError("Bluetooth đang tắt")

        fun isWatch(d: BluetoothDevice) = d.name?.startsWith(WATCH_NAME, ignoreCase = true) == true
        val device = manager.getConnectedDevices(BluetoothProfile.GATT).firstOrNull(::isWatch)
            ?: adapter.bondedDevices.firstOrNull { isWatch(it) && it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC }
            ?: (if (scan) scanForWatch() else null)
            ?: throw BleError("Không tìm thấy CMF Watch Pro 2 (hãy ghép đôi hoặc bật Nothing X trước)")

        watchId = sha256Hex(device.address).take(16)
        watchName = device.name ?: "CMF Watch"
        dropped = false

        gattStep(Op.CONNECT) {
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        }
        val g = gatt ?: throw BleError("Không thể mở kết nối GATT")
        gattStep(Op.MTU) { g.requestMtu(247) }
        gattStep(Op.SERVICES) { g.discoverServices() }
        chars.clear()
        for (s in g.services) {
            for (c in s.characteristics) {
                val name = c.uuid.toString().uppercase()
                if (name in REQUIRED) chars[name] = c
            }
        }
        if (REQUIRED.any { it !in chars }) {
            throw BleError("Thiếu GATT characteristic của FMC (kiểm tra wp2-stub trên đồng hồ)")
        }
        for (name in NOTIFIES) {
            val c = chars[name] ?: continue
            g.setCharacteristicNotification(c, true)
            val d = c.getDescriptor(CCCD) ?: continue
            gattStep(Op.DESCRIPTOR) { writeDescriptor(g, d) }
        }
    }

    fun disconnect() {
        dropped = true
        gatt?.run {
            runCatching { disconnect() }
            runCatching { close() }
        }
        gatt = null
        step?.done?.completeExceptionally(BleError("Đã ngắt kết nối BLE"))
    }

    override fun onNotify(handler: (String, ByteArray) -> Unit) {
        handlers += handler
    }

    override suspend fun write(uuid: String, data: ByteArray) = ops.withLock {
        val g = gatt?.takeUnless { dropped } ?: throw BleError("Kết nối BLE đã bị ngắt")
        val c = chars[uuid] ?: throw BleError("Thiếu characteristic $uuid")
        val noResponse = c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val type = if (data.size > mtu - 3 || !noResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        stepLocked(Op.WRITE) {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, data, type) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = type
                @Suppress("DEPRECATION")
                c.value = data
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }
    }

    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor): Boolean {
        val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, on) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            d.value = on
            @Suppress("DEPRECATION")
            g.writeDescriptor(d)
        }
    }

    private suspend fun gattStep(op: Op, start: () -> Any?) = ops.withLock { stepLocked(op, start) }

    private suspend fun stepLocked(op: Op, start: () -> Any?) {
        val s = Step(op)
        step = s
        if (start() == false) throw BleError("GATT từ chối thao tác $op")
        withTimeout(STEP_MS) { s.done.await() }
    }

    private suspend fun scanForWatch(): BluetoothDevice? {
        val scanner = manager?.adapter?.bluetoothLeScanner ?: return null
        val found = CompletableDeferred<BluetoothDevice>()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                val n = r.scanRecord?.deviceName ?: r.device.name
                if (n?.startsWith(WATCH_NAME, ignoreCase = true) == true) {
                    found.complete(r.device)
                }
            }
        }
        scanner.startScan(cb)
        return try {
            withTimeoutOrNull(10_000) { found.await() }
        } finally {
            runCatching { scanner.stopScan(cb) }
        }
    }

    private fun finish(op: Op, status: Int) {
        val s = step?.takeIf { it.op == op } ?: return
        if (status == BluetoothGatt.GATT_SUCCESS) {
            s.done.complete(Unit)
        } else {
            s.done.completeExceptionally(BleError("Lỗi GATT ($op, status=$status)"))
        }
    }

    private fun dispatch(c: BluetoothGattCharacteristic, value: ByteArray) {
        val name = c.uuid.toString().uppercase()
        handlers.forEach { it(name, value) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> finish(Op.CONNECT, BluetoothGatt.GATT_SUCCESS)
                BluetoothProfile.STATE_DISCONNECTED -> {
                    dropped = true
                    step?.done?.completeExceptionally(BleError("Mất kết nối BLE với đồng hồ"))
                    onDisconnected?.invoke()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this@BleLink.mtu = mtu
            finish(Op.MTU, BluetoothGatt.GATT_SUCCESS)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = finish(Op.SERVICES, status)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            finish(Op.DESCRIPTOR, status)
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            finish(Op.WRITE, status)

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            dispatch(c, value)

        @Deprecated("Android 12")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) dispatch(c, c.value.copyOf())
        }
    }

    private companion object {
        const val WATCH_NAME = "CMF Watch"
        const val STEP_MS = 15_000L
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
        val REQUIRED = listOf(Uuid.CMD_WRITE, Uuid.CMD_NOTIFY, Uuid.SHELL_WRITE, Uuid.SHELL_NOTIFY)
        val NOTIFIES = listOf(Uuid.CMD_NOTIFY, Uuid.SHELL_NOTIFY)
    }
}
