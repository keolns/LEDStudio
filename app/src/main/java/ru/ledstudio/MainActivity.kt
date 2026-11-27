package ru.ledstudio

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.util.ArrayDeque
import java.util.UUID

class MainActivity : Activity() {
    private val serviceUuid = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    private val writeUuid = UUID.fromString("d44bc439-abfd-45a2-b575-925416129600")
    private val notifyUuid = UUID.fromString("d44bc439-abfd-45a2-b575-925416129601")
    private val colorDataUuid = UUID.fromString("d44bc439-abfd-45a2-b575-92541612960a")
    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val aesKey = byteArrayOf(
        0x34, 0x52, 0x2A, 0x5B, 0x7A, 0x6E, 0x49, 0x2C,
        0x08, 0x09, 0x0A, 0x9D.toByte(), 0x8D.toByte(), 0x2A, 0x23, 0xF8.toByte()
    )

    private data class PendingWrite(
        val characteristic: BluetoothGattCharacteristic,
        val value: ByteArray,
        val delayAfterMs: Long = 0
    )

    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var colorDataChar: BluetoothGattCharacteristic? = null
    private lateinit var status: TextView
    private lateinit var grid: PixelGrid
    private val handler = Handler(Looper.getMainLooper())
    private val writeQueue = ArrayDeque<PendingWrite>()
    private var ready = false
    private var bleConnected = false
    private var deviceOn = false
    private var negotiatedMtu = 23
    private var writeInFlight = false
    private var activeWriteDelay = 0L
    private var selectedColor = 0xffff3030.toInt()
    private var activeAction = ""
    private var finishedWrites = 0
    private var totalWrites = 0
    private val palette = intArrayOf(
        0xffff3030.toInt(), 0xffffb52e.toInt(), 0xffffffff.toInt(),
        0xff32d76b.toInt(), 0xff00cfe8.toInt(), 0xff3878ff.toInt(),
        0xffc34dff.toInt(), 0xff000000.toInt()
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestBlePermissions()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 18)
            setBackgroundColor(0xff11131a.toInt())
        }
        status = TextView(this).apply {
            text = "LED Studio • 10 × 30\nBLE: не подключено"
            setTextColor(0xffffffff.toInt())
            textSize = 18f
        }
        root.addView(status)

        val connectionButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        connectionButtons.addView(
            btn("Найти гирлянду") { scan() },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        connectionButtons.addView(
            btn("Отключить") { disconnect() },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        root.addView(connectionButtons)

        val note = TextView(this).apply {
            text = "Выбери цвет и сначала проверь две тестовые команды. Они используют стандартный TYPE2-протокол iDeal LED; совместимость именно с ISP-D0BA07 ещё нужно подтвердить."
            setTextColor(0xffffd27a.toInt())
            textSize = 13f
        }
        root.addView(note)

        grid = PixelGrid(this)
        root.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))

        val colors = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
        }
        palette.forEach { color ->
            val swatch = View(this).apply {
                setBackgroundColor(color)
                setOnClickListener {
                    selectedColor = color
                    grid.color = color
                }
            }
            colors.addView(
                swatch,
                LinearLayout.LayoutParams(0, 42, 1f).apply { setMargins(3, 8, 3, 8) }
            )
        }
        root.addView(colors)

        val testButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        testButtons.addView(
            btn("Тест: вся гирлянда") { sendSolidColorTest(selectedColor) },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        testButtons.addView(
            btn("Тест: точка 0") { sendSinglePixelTest(0, selectedColor) },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        root.addView(testButtons)

        root.addView(
            btn("Передать рисунок • 300 LED") { sendFullDrawing() },
            LinearLayout.LayoutParams(-1, -2)
        )

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(btn("Очистить") { grid.clear() }, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(btn("Залить") { grid.fill(selectedColor) }, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(btn("Сохранить") { savePixels() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)
        setContentView(root)
    }

    private fun btn(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun requestBlePermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            requestPermissions(
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT),
                7
            )
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 7)
        }
    }

    private fun disconnect() {
        ready = false
        bleConnected = false
        deviceOn = false
        negotiatedMtu = 23
        writeQueue.clear()
        writeInFlight = false
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        writeChar = null
        notifyChar = null
        colorDataChar = null
        status.text = "BLE: отключено"
    }

    private fun scan() {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter
        if (adapter == null || !adapter.isEnabled) {
            status.text = "Включи Bluetooth"
            return
        }
        ready = false
        scanner = adapter.bluetoothLeScanner
        status.text = "Поиск ISP-D0BA07…"
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device.name ?: result.scanRecord?.deviceName ?: ""
                if (name.contains("ISP", true) || name.contains("D0BA07", true)) {
                    scanner?.stopScan(this)
                    status.text = "Найдено: ${name.ifBlank { "BLE-устройство" }} • подключение…"
                    gatt = result.device.connectGatt(
                        this@MainActivity, false, gattCallback, BluetoothDevice.TRANSPORT_LE
                    )
                }
            }
            override fun onScanFailed(errorCode: Int) {
                status.text = "Ошибка сканирования: $errorCode"
            }
        }
        scanner?.startScan(callback)
        handler.postDelayed({
            try { scanner?.stopScan(callback) } catch (_: Exception) {}
        }, 12000)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, statusCode: Int, newState: Int) {
            runOnUiThread {
                if (newState == BluetoothProfile.STATE_CONNECTED && statusCode == BluetoothGatt.GATT_SUCCESS) {
                    bleConnected = true
                    deviceOn = false
                    status.text = "BLE подключено • запрос MTU…"
                    if (!g.requestMtu(247)) {
                        g.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    bleConnected = false
                    ready = false
                    status.text = "BLE отключено (код $statusCode)"
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, statusCode: Int) {
            negotiatedMtu = if (statusCode == BluetoothGatt.GATT_SUCCESS) mtu else 23
            runOnUiThread {
                status.text = "BLE MTU: $negotiatedMtu • поиск характеристик…"
                g.discoverServices()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, statusCode: Int) {
            if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                runOnUiThread { status.text = "Ошибка поиска GATT-сервисов: $statusCode" }
                return
            }
            val service = g.getService(serviceUuid)
            writeChar = service?.getCharacteristic(writeUuid)
            notifyChar = service?.getCharacteristic(notifyUuid)
            colorDataChar = service?.getCharacteristic(colorDataUuid)
            runOnUiThread {
                if (writeChar == null) {
                    status.text = "Подключено, но характеристика FFF0/9600 не найдена"
                } else {
                    status.text = "ISP найден • FFF0/9600 WRITE"
                    if (colorDataChar != null) status.append("\nFFF0/960A WRITE найден")
                    enableNotifications(g)
                }
            }
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            statusCode: Int
        ) {
            if (descriptor.uuid == cccdUuid) {
                scheduleReady(g, statusCode == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            statusCode: Int
        ) {
            runOnUiThread {
                if (!writeInFlight) return@runOnUiThread
                writeInFlight = false
                if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                    writeQueue.clear()
                    status.text = "BLE-ошибка записи: $statusCode. Команда не подтверждена."
                    return@runOnUiThread
                }
                finishedWrites++
                    val delay = activeWriteDelay
                activeWriteDelay = 0
                if (writeQueue.isEmpty()) {
                    if (activeAction.startsWith("Тест") || activeAction.startsWith("Передача рисунка")) {
                        deviceOn = true
                    }
                }
                handler.postDelayed({ writeNext() }, delay)
            }
        }
    }

    private fun enableNotifications(g: BluetoothGatt) {
        val characteristic = notifyChar
        if (characteristic == null) {
            scheduleReady(g, false)
            return
        }
        val enabled = g.setCharacteristicNotification(characteristic, true)
        val descriptor = characteristic.getDescriptor(cccdUuid)
        if (!enabled || descriptor == null) {
            scheduleReady(g, false)
            return
        }
        val result = if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            if (g.writeDescriptor(descriptor)) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
        }
        if (Build.VERSION.SDK_INT >= 33 && result != BluetoothStatusCodes.SUCCESS) {
            scheduleReady(g, false)
        }
    }

    private fun scheduleReady(g: BluetoothGatt, notificationsEnabled: Boolean) {
        handler.postDelayed({
            if (gatt === g && bleConnected) {
                ready = true
                status.text = "Подключено: ISP-D0BA07\nГотово к тестовой передаче" +
                    if (notificationsEnabled) " • Notify включён" else " • без Notify"
            }
        }, 3000)
    }

    private fun encryptType2(plain: ByteArray): ByteArray {
        require(plain.size == 16) { "TYPE2-команда должна содержать 16 байт" }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
        return cipher.doFinal(plain)
    }

    private fun sendSolidColorTest(color: Int) {
        val command = writeChar
        if (!ready || command == null) {
            status.text = "Сначала подключись к гирлянде и дождись готовности"
            return
        }
        val red = (color shr 16) and 0xff
        val green = (color shr 8) and 0xff
        val blue = color and 0xff
        val r5 = red shr 3
        val g5 = green shr 3
        val b5 = blue shr 3

        // TYPE2 SGLS packet from the reverse-engineered iDeal LED protocol.
        val sgls = bytes(
            0x0f, 0x53, 0x47, 0x4c, 0x53, 0x00, 0x00, 0x64, 0x50,
            r5, g5, b5, r5, g5, b5, 0x32
        )
        val writes = mutableListOf<PendingWrite>()
        if (!deviceOn) {
            writes.add(PendingWrite(command, encryptType2(
                bytes(0x05, 0x54, 0x55, 0x52, 0x4e, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            ), 1800))
        }
        writes.add(PendingWrite(command, encryptType2(sgls)))
        enqueueWrites("Тест цвета всей гирлянды", writes)
    }

    private fun sendSinglePixelTest(index: Int, color: Int) {
        val command = writeChar
        if (!ready || command == null) {
            status.text = "Сначала подключись к гирлянде и дождись готовности"
            return
        }
        val red = (color shr 16) and 0xff
        val green = (color shr 8) and 0xff
        val blue = color and 0xff
        // TYPE2 graffiti packet: one indexed point, solid mode, 8-bit RGB, brightness 100.
        val graffiti = bytes(
            0x0d, 0x44, 0x4f, 0x4f, 0x44, 0x01, 0x00, index,
            0x02, 0x32, red, green, blue, 0x64, 0x00, 0x00
        )
        val writes = mutableListOf<PendingWrite>()
        if (!deviceOn) {
            writes.add(PendingWrite(command, encryptType2(
                bytes(0x05, 0x54, 0x55, 0x52, 0x4e, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            ), 1800))
        }
        writes.add(PendingWrite(command, encryptType2(graffiti)))
        enqueueWrites("Тест точки $index", writes)
    }

    private fun sendFullDrawing() {
        val command = writeChar
        val colourData = colorDataChar
        if (!ready || command == null || colourData == null) {
            status.text = "Нужны подключение и характеристики FFF0/9600 + FFF0/960A"
            return
        }
        if (negotiatedMtu < 103) {
            status.text = "MTU=$negotiatedMtu. Для пакетной отправки требуется MTU не меньше 103; рисунок не отправлен."
            return
        }

        // TYPE2 bulk-paint protocol: compress consecutive equal pixels into
        // 7-byte run instructions, then place at most 14 instructions in each
        // unencrypted data packet (maximum payload 100 bytes).
        // The editor is 10 columns x 30 rows, while the physical curtain
        // is wired as 10 vertical strings of 30 LEDs. Serialize column-first:
        // all 30 LEDs of string 0, then all 30 of string 1, and so on.
        val physicalOrder = IntArray(300)
        var writeIndex = 0
        for (column in 0 until 10) {
            for (row in 0 until 30) {
                physicalOrder[writeIndex++] = grid.pixels[row * 10 + column]
            }
        }

        val runs = mutableListOf<ByteArray>()
        var i = 0
        while (i < physicalOrder.size) {
            val color = physicalOrder[i]
            var run = 1
            while (i + run < physicalOrder.size && physicalOrder[i + run] == color && run < 255) {
                run++
            }
            val red = (color shr 16) and 0xff
            val green = (color shr 8) and 0xff
            val blue = color and 0xff
            // TYPE2 bulk paint records carry 8-bit RGB values.
            runs.add(bytes(0x00, run, red, green, blue, 0x02, 0x32))
            i += run
        }

        val chunks = runs.chunked(14)
        if (chunks.size > 255) {
            status.text = "Слишком много цветовых сегментов для одного сеанса"
            return
        }

        val writes = mutableListOf<PendingWrite>()
        if (!deviceOn) {
            writes.add(PendingWrite(command, encryptType2(
                bytes(0x05, 0x54, 0x55, 0x52, 0x4e, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
            ), 1800))
        }

        // Configure the physical controller for the requested 300-pixel matrix.
        val countPacket = bytes(
            0x09, 0x4c, 0x41, 0x4d, 0x50, 0x4e,
            0x01, 0x2c, 0x01, 0x2c, 0, 0, 0, 0, 0, 0
        )
        writes.add(PendingWrite(command, encryptType2(countPacket), 250))

        val doot = bytes(0x04, 0x44, 0x4f, 0x4f, 0x54, chunks.size, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        writes.add(PendingWrite(command, encryptType2(doot), 100))

        chunks.forEachIndexed { sequence, chunk ->
            val payload = ByteArray(2 + chunk.size * 7)
            payload[0] = (payload.size - 1).toByte()
            payload[1] = sequence.toByte()
            chunk.forEachIndexed { index, instruction ->
                System.arraycopy(instruction, 0, payload, 2 + index * 7, 7)
            }
            writes.add(PendingWrite(colourData, payload, 35))
        }

        val dootcp = bytes(0x06, 0x44, 0x4f, 0x4f, 0x54, 0x43, 0x50, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val dtartcy = bytes(0x08, 0x44, 0x54, 0x41, 0x52, 0x54, 0x43, 0x59, 0x01, 0, 0, 0, 0, 0, 0, 0)
        writes.add(PendingWrite(command, encryptType2(dootcp), 100))
        writes.add(PendingWrite(command, encryptType2(dtartcy)))
        enqueueWrites("Передача рисунка 300 LED", writes)
    }

    private fun enqueueWrites(action: String, writes: List<PendingWrite>) {
        if (writeInFlight || writeQueue.isNotEmpty()) {
            status.text = "Дождись завершения предыдущей передачи"
            return
        }
        activeAction = action
        finishedWrites = 0
        totalWrites = writes.size
        writeQueue.addAll(writes)
        status.text = "$action: отправка 0/$totalWrites…"
        writeNext()
    }

    @Suppress("DEPRECATION")
    private fun writeNext() {
        if (writeInFlight) return
        val next = writeQueue.pollFirst()
        if (next == null) {
            status.text = "$activeAction: BLE-запись завершена ($finishedWrites/$totalWrites). Проверь гирлянду."
            return
        }
        val currentGatt = gatt
        if (currentGatt == null || !bleConnected) {
            writeQueue.clear()
            status.text = "BLE отключено во время передачи"
            return
        }
        val characteristic = next.characteristic
        val writeType = when {
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 ->
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 ->
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else -> {
                writeQueue.clear()
                status.text = "Характеристика не поддерживает запись"
                return
            }
        }
        activeWriteDelay = next.delayAfterMs
        writeInFlight = true
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            currentGatt.writeCharacteristic(characteristic, next.value, writeType) == BluetoothStatusCodes.SUCCESS
        } else {
            characteristic.writeType = writeType
            characteristic.value = next.value
            currentGatt.writeCharacteristic(characteristic)
        }
        if (!accepted) {
            writeInFlight = false
            writeQueue.clear()
            status.text = "Android отклонил BLE-запись до отправки"
        } else {
            status.text = "$activeAction: отправка ${finishedWrites + 1}/$totalWrites…"
        }
    }

    private fun savePixels() {
        val data = grid.pixels.joinToString(",") { it.toUInt().toString(16) }
        getSharedPreferences("ledstudio", 0).edit().putString("pixels", data).apply()
        Toast.makeText(this, "Рисунок сохранён на телефоне", Toast.LENGTH_SHORT).show()
    }

    inner class PixelGrid(context: Context) : View(context) {
        val pixels = IntArray(300) { 0xff000000.toInt() }
        var color = selectedColor
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gap = 3f

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val cellW = width / 10f
            val cellH = height / 30f
            for (row in 0 until 30) for (col in 0 until 10) {
                paint.color = pixels[row * 10 + col]
                val rect = RectF(
                    col * cellW + gap, row * cellH + gap,
                    (col + 1) * cellW - gap, (row + 1) * cellH - gap
                )
                c.drawRoundRect(rect, cellW * .18f, cellW * .18f, paint)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE) {
                val col = (e.x / (width / 10f)).toInt().coerceIn(0, 9)
                val row = (e.y / (height / 30f)).toInt().coerceIn(0, 29)
                pixels[row * 10 + col] = color
                invalidate()
                return true
            }
            return true
        }

        fun clear() {
            pixels.fill(0xff000000.toInt())
            invalidate()
        }

        fun fill(c: Int) {
            pixels.fill(c)
            invalidate()
        }
    }
}
