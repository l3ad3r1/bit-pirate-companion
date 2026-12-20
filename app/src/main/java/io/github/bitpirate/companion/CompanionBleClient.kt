package io.github.bitpirate.companion

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.ArrayDeque

internal val companionService: UUID = UUID.fromString("b9710001-04b8-4e17-a1b9-9ce42d0d12af")
private val inputUuid = UUID.fromString("b9710002-04b8-4e17-a1b9-9ce42d0d12af")
private val outputUuid = UUID.fromString("b9710003-04b8-4e17-a1b9-9ce42d0d12af")
private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

internal fun blePermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

@SuppressLint("MissingPermission")
internal class CompanionBleClient(
    private val context: Context,
    private val onDevices: (List<BluetoothDevice>) -> Unit,
    private val onReady: () -> Unit,
    private val onText: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var scan: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var pending: BluetoothDevice? = null
    private var input: BluetoothGattCharacteristic? = null
    private val decoder = Utf8Chunks()
    private val writes = ArrayDeque<ByteArray>()
    private var writing = false
    private var receiverRegistered = false
    private val found = linkedMapOf<String, BluetoothDevice>()
    private fun allowed() = blePermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
            if (device.address != pending?.address) return
            when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                BluetoothDevice.BOND_BONDED -> { pending = null; unregisterBond(); open(device) }
                BluetoothDevice.BOND_NONE -> { pending = null; unregisterBond(); onError("Bluetooth pairing was cancelled") }
            }
        }
    }
    private fun unregisterBond() {
        if (receiverRegistered) { runCatching { context.unregisterReceiver(bondReceiver) }; receiverRegistered = false }
    }
    fun startScan() {
        if (!allowed()) { onError("Bluetooth permission required"); return }
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) { onError("Turn on Bluetooth first"); return }
        stopScan()
        found.clear(); onDevices(emptyList())
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                main.post {
                    if (scan === this) {
                        found[result.device.address] = result.device
                        onDevices(found.values.toList())
                    }
                }
            }
            override fun onScanFailed(errorCode: Int) {
                main.post { if (scan === this) { stopScan(); onError("BLE scan failed ($errorCode)") } }
            }
        }
        scan = cb
        runCatching {
            scanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(android.os.ParcelUuid(companionService)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        }.onFailure { scan = null; onError("BLE scan failed: ${it.message}") }
        main.postDelayed({ if (scan === cb) stopScan() }, 12000)
    }
    fun stopScan() {
        val cb = scan ?: return
        scan = null
        if (allowed()) runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) }
    }
    fun connect(device: BluetoothDevice) {
        if (!allowed()) { onError("Bluetooth permission required"); return }
        close()
        if (device.bondState == BluetoothDevice.BOND_BONDED) { open(device); return }
        pending = device
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(bondReceiver, filter, Context.RECEIVER_EXPORTED)
        else @Suppress("DEPRECATION") context.registerReceiver(bondReceiver, filter)
        receiverRegistered = true
        if (!device.createBond()) { pending = null; unregisterBond(); onError("Could not start pairing") }
    }
    private fun open(device: BluetoothDevice) {
        if (!allowed()) { onError("Bluetooth permission required"); return }
        gatt = device.connectGatt(context, false, callbacks, BluetoothDevice.TRANSPORT_LE)
    }
    private fun fail(g: BluetoothGatt, message: String) {
        if (g !== gatt) return
        close(); onError(message)
    }
    private val callbacks = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            main.post {
                if (g !== gatt) return@post
                if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
                    if (!g.discoverServices()) fail(g, "BLE service discovery failed")
                } else if (state == BluetoothProfile.STATE_DISCONNECTED || status != 0) fail(g, "BLE disconnected ($status)")
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                if (g !== gatt) return@post
                val svc = g.getService(companionService)
                input = svc?.getCharacteristic(inputUuid)
                val output = svc?.getCharacteristic(outputUuid)
                val descriptor = output?.getDescriptor(cccd)
                if (status != 0 || input == null || output == null || descriptor == null) {
                    fail(g, "Companion BLE service unavailable"); return@post
                }
                if (!g.setCharacteristicNotification(output, true)) { fail(g, "BLE notifications unavailable"); return@post }
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                if (!g.writeDescriptor(descriptor)) fail(g, "BLE subscription failed")
            }
        }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post { if (g === gatt) { if (status == 0) onReady() else fail(g, "BLE subscription failed ($status)") } }
        }
        @Deprecated("Legacy callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val value = c.value?.copyOf() ?: return
            main.post { if (g === gatt && c.uuid == outputUuid) onText(decoder.accept(value)) }
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            main.post {
                if (g !== gatt) return@post
                writing = false
                if (status != 0) fail(g, "BLE write failed ($status)") else pump()
            }
        }
    }
    fun send(text: String) {
        text.toByteArray(Charsets.UTF_8).asList().chunked(20).forEach { chunk ->
            writes.addLast(chunk.toByteArray())
        }
        pump()
    }
    private fun pump() {
        val g = gatt ?: return
        val c = input ?: return
        if (writing || writes.isEmpty()) return
        @Suppress("DEPRECATION")
        c.value = writes.removeFirst()
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        @Suppress("DEPRECATION")
        if (g.writeCharacteristic(c)) writing = true else fail(g, "BLE write could not start")
    }
    fun close() {
        stopScan(); pending = null; unregisterBond()
        val old = gatt; gatt = null; input = null; writes.clear(); writing = false; decoder.reset()
        if (allowed()) runCatching { old?.disconnect(); old?.close() }
        else runCatching { old?.close() }
    }
}
