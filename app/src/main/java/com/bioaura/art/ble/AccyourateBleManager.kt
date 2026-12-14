package com.bioaura.art.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.UUID

enum class BleConnectionState {
    DISCONNECTED,
    CONNECTING,
    RECONNECTING,
    CONNECTED_STREAMING
}

@SuppressLint("MissingPermission")
class AccyourateBleManager(private val context: Context) {

    companion object {
        private const val TAG = "BioAuraBle"

        val NUS_SERVICE_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val UART_TX_CHAR_UUID: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        val UART_RX_BIO_UUID: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        val UART_RX_STATUS_UUID: UUID = UUID.fromString("6e400004-b5a3-f393-e0a9-e50e24dcca9e")
        val UART_RX_IMU_UUID: UUID = UUID.fromString("6e400006-b5a3-f393-e0a9-e50e24dcca9e")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        val CMD_START_STREAM = byteArrayOf(0x01)
        val CMD_STOP_STREAM = byteArrayOf(0x05)
        const val DEFAULT_MAC = "C2:FE:40:19:A5:FE"
    }

    interface BleEventListener {
        fun onConnectionStateChanged(state: BleConnectionState, status: String)
        fun onBioDataReceived(data: ByteArray)
        fun onStatusDataReceived(data: ByteArray)
        fun onImuDataReceived(data: ByteArray)
        fun onError(message: String)
    }

    private var bluetoothGatt: BluetoothGatt? = null
    private var listener: BleEventListener? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val descriptorQueue = ArrayDeque<BluetoothGattDescriptor>()
    private var isScanning = false
    private var activeScanCallback: ScanCallback? = null

    private var autoReconnectEnabled = false
    private var targetMacAddress = DEFAULT_MAC

    private var _connectionState = BleConnectionState.DISCONNECTED
    val connectionState: BleConnectionState get() = _connectionState
    val isConnected: Boolean get() = _connectionState == BleConnectionState.CONNECTED_STREAMING

    private val reconnectRunnable = Runnable {
        if (autoReconnectEnabled && _connectionState != BleConnectionState.CONNECTED_STREAMING) {
            attemptConnectInternal(isAutoRetry = true)
        }
    }

    fun setListener(listener: BleEventListener?) {
        this.listener = listener
    }

    private fun getAdapter(): BluetoothAdapter? {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return bm?.adapter
    }

    fun connect(macAddress: String, enableAutoReconnect: Boolean = true) {
        targetMacAddress = macAddress.trim().uppercase().ifEmpty { DEFAULT_MAC }
        autoReconnectEnabled = enableAutoReconnect
        mainHandler.removeCallbacks(reconnectRunnable)
        attemptConnectInternal(isAutoRetry = false)
    }

    private fun attemptConnectInternal(isAutoRetry: Boolean) {
        val adapter = getAdapter()
        if (adapter == null || !adapter.isEnabled) {
            if (autoReconnectEnabled) {
                _connectionState = BleConnectionState.RECONNECTING
                listener?.onConnectionStateChanged(BleConnectionState.RECONNECTING, "Attiva il Bluetooth...")
                scheduleNextReconnect(5000L)
            } else {
                _connectionState = BleConnectionState.DISCONNECTED
                listener?.onError("Bluetooth disattivato")
                listener?.onConnectionStateChanged(BleConnectionState.DISCONNECTED, "Bluetooth disattivato")
            }
            return
        }

        stopOngoingScan()

        _connectionState = if (isAutoRetry) BleConnectionState.RECONNECTING else BleConnectionState.CONNECTING
        val msg = if (isAutoRetry) "Riconnessione a YouCare..." else "Connessione a $targetMacAddress..."
        listener?.onConnectionStateChanged(_connectionState, msg)

        try {
            val device = adapter.getRemoteDevice(targetMacAddress)
            connectToDevice(device)
        } catch (_: Exception) {
            scanAndConnect(adapter, targetMacAddress, isAutoRetry)
        }
    }

    private fun scheduleNextReconnect(delayMs: Long = 4500L) {
        mainHandler.removeCallbacks(reconnectRunnable)
        if (autoReconnectEnabled) {
            mainHandler.postDelayed(reconnectRunnable, delayMs)
        }
    }

    private fun stopOngoingScan() {
        if (isScanning) {
            try {
                activeScanCallback?.let { getAdapter()?.bluetoothLeScanner?.stopScan(it) }
            } catch (_: Exception) {}
            isScanning = false
            activeScanCallback = null
        }
    }

    private fun scanAndConnect(adapter: BluetoothAdapter, targetMac: String, isAutoRetry: Boolean) {
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            if (autoReconnectEnabled) {
                scheduleNextReconnect(5000L)
            } else {
                _connectionState = BleConnectionState.DISCONNECTED
                listener?.onConnectionStateChanged(BleConnectionState.DISCONNECTED, "Scanner BLE non disponibile")
            }
            return
        }

        isScanning = true
        val settings = ScanSettings.Builder()
            .setScanMode(if (isAutoRetry) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                val dev = result?.device ?: return
                val addr = dev.address ?: ""
                val name = dev.name ?: ""
                if (addr.equals(targetMac, ignoreCase = true) ||
                    name.contains("acy", ignoreCase = true) ||
                    name.contains("youcare", ignoreCase = true)
                ) {
                    if (isScanning) {
                        stopOngoingScan()
                        mainHandler.post { connectToDevice(dev) }
                    }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                stopOngoingScan()
                mainHandler.post {
                    if (autoReconnectEnabled) {
                        scheduleNextReconnect(5000L)
                    } else {
                        _connectionState = BleConnectionState.DISCONNECTED
                        listener?.onConnectionStateChanged(BleConnectionState.DISCONNECTED, "Scansione fallita ($errorCode)")
                    }
                }
            }
        }
        activeScanCallback = cb
        scanner.startScan(null, settings, cb)

        mainHandler.postDelayed({
            if (isScanning && activeScanCallback === cb) {
                stopOngoingScan()
                if (_connectionState != BleConnectionState.CONNECTED_STREAMING) {
                    if (autoReconnectEnabled) {
                        _connectionState = BleConnectionState.RECONNECTING
                        listener?.onConnectionStateChanged(BleConnectionState.RECONNECTING, "Ricerca fascia YouCare...")
                        scheduleNextReconnect(4500L)
                    } else {
                        _connectionState = BleConnectionState.DISCONNECTED
                        listener?.onConnectionStateChanged(BleConnectionState.DISCONNECTED, "Non connesso")
                    }
                }
            }
        }, 6500L)
    }

    private fun connectToDevice(device: BluetoothDevice) {
        try { bluetoothGatt?.close() } catch (_: Exception) {}
        bluetoothGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, gattCallback)
        }
    }

    fun disconnect() {
        autoReconnectEnabled = false
        mainHandler.removeCallbacks(reconnectRunnable)
        stopOngoingScan()
        try {
            sendTxCommand(CMD_STOP_STREAM)
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
            bluetoothGatt = null
        } catch (e: Exception) {
            Log.e(TAG, "Error disconnecting", e)
        }
        descriptorQueue.clear()
        _connectionState = BleConnectionState.DISCONNECTED
        listener?.onConnectionStateChanged(BleConnectionState.DISCONNECTED, "Non connesso")
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                mainHandler.removeCallbacks(reconnectRunnable)
                mainHandler.post {
                    listener?.onConnectionStateChanged(BleConnectionState.CONNECTING, "Connesso, avvio stream 250 Hz...")
                }
                gatt.requestMtu(247)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                try { gatt.close() } catch (_: Exception) {}
                if (bluetoothGatt === gatt) bluetoothGatt = null
                descriptorQueue.clear()

                mainHandler.post {
                    if (autoReconnectEnabled) {
                        _connectionState = BleConnectionState.RECONNECTING
                        listener?.onConnectionStateChanged(BleConnectionState.RECONNECTING, "Segnale perso · Riconnessione...")
                        val adapter = getAdapter()
                        if (adapter != null && adapter.isEnabled) {
                            scanAndConnect(adapter, targetMacAddress, isAutoRetry = true)
                        } else {
                            scheduleNextReconnect(4500L)
                        }
                    } else {
                        _connectionState = BleConnectionState.DISCONNECTED
                        listener?.onConnectionStateChanged(BleConnectionState.DISCONNECTED, "Non connesso")
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                if (autoReconnectEnabled) scheduleNextReconnect(4000L)
                return
            }
            val service = gatt.getService(NUS_SERVICE_UUID)
            if (service == null) {
                if (autoReconnectEnabled) scheduleNextReconnect(4000L)
                return
            }

            descriptorQueue.clear()
            for (uuid in listOf(UART_RX_BIO_UUID, UART_RX_STATUS_UUID, UART_RX_IMU_UUID)) {
                val ch = service.getCharacteristic(uuid) ?: continue
                gatt.setCharacteristicNotification(ch, true)
                ch.getDescriptor(CCCD_UUID)?.let { descriptorQueue.add(it) }
            }
            processNextDescriptor()
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptorQueue.isNotEmpty()) {
                processNextDescriptor()
            } else {
                _connectionState = BleConnectionState.CONNECTED_STREAMING
                mainHandler.post {
                    listener?.onConnectionStateChanged(BleConnectionState.CONNECTED_STREAMING, "Fascia live · 250 Hz")
                }
                sendTxCommand(CMD_START_STREAM)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val data = characteristic.value ?: return
            handleData(characteristic.uuid, data)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleData(characteristic.uuid, value)
        }
    }

    private fun handleData(uuid: UUID, data: ByteArray) {
        when (uuid) {
            UART_RX_BIO_UUID -> listener?.onBioDataReceived(data)
            UART_RX_STATUS_UUID -> listener?.onStatusDataReceived(data)
            UART_RX_IMU_UUID -> listener?.onImuDataReceived(data)
        }
    }

    private fun processNextDescriptor() {
        val gatt = bluetoothGatt ?: return
        val descriptor = descriptorQueue.removeFirstOrNull() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
    }

    fun sendTxCommand(cmd: ByteArray) {
        val gatt = bluetoothGatt ?: return
        val service = gatt.getService(NUS_SERVICE_UUID) ?: return
        val txChar = service.getCharacteristic(UART_TX_CHAR_UUID) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(txChar, cmd, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        } else {
            @Suppress("DEPRECATION")
            txChar.value = cmd
            @Suppress("DEPRECATION")
            txChar.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(txChar)
        }
    }
}
