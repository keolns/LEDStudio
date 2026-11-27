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
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import java.util.UUID

class MainActivity : Activity() {
    private val serviceUuid = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    private val writeUuid = UUID.fromString("d44bc439-abfd-45a2-b575-925416129600")
    private val notifyUuid = UUID.fromString("d44bc439-abfd-45a2-b575-925416129601")
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private lateinit var status: TextView
    private lateinit var grid: PixelGrid
    private var selectedColor = 0xffff3030.toInt()
    private val palette = intArrayOf(0xffff3030.toInt(),0xffffb52e.toInt(),0xffffffff.toInt(),
        0xff32d76b.toInt(),0xff00cfe8.toInt(),0xff3878ff.toInt(),0xffc34dff.toInt(),0xff000000.toInt())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestBlePermissions()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18,18,18,18)
            setBackgroundColor(0xff11131a.toInt())
        }
        status = TextView(this).apply {
            text = "LED Studio • 10 × 30\nBLE: не подключено"
            setTextColor(0xffffffff.toInt()); textSize=18f
        }
        root.addView(status)
        val buttons = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        buttons.addView(btn("Найти гирлянду") { scan() }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(btn("Отключить") { gatt?.disconnect(); gatt?.close(); gatt=null; status.text="BLE: отключено" }, LinearLayout.LayoutParams(0,-2,1f))
        root.addView(buttons)
        val note = TextView(this).apply {
            text = "Рисуй по пикселям. Пока идёт проверка протокола ISP, изменения сохраняются локально и не отправляются в контроллер."
            setTextColor(0xffffd27a.toInt()); textSize=13f
        }
        root.addView(note)
        grid = PixelGrid(this)
        root.addView(grid, LinearLayout.LayoutParams(-1,0,1f))
        val colors = LinearLayout(this).apply { gravity=Gravity.CENTER; orientation=LinearLayout.HORIZONTAL }
        palette.forEach { color ->
            val v = View(this).apply { setBackgroundColor(color); setOnClickListener { selectedColor=color; grid.color=color } }
            colors.addView(v, LinearLayout.LayoutParams(0,42,1f).apply { setMargins(3,8,3,8) })
        }
        root.addView(colors)
        val actions = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        actions.addView(btn("Очистить") { grid.clear() }, LinearLayout.LayoutParams(0,-2,1f))
        actions.addView(btn("Залить") { grid.fill(selectedColor) }, LinearLayout.LayoutParams(0,-2,1f))
        actions.addView(btn("Сохранить") { savePixels() }, LinearLayout.LayoutParams(0,-2,1f))
        root.addView(actions)
        setContentView(root)
    }

    private fun btn(label:String, action:()->Unit) = Button(this).apply { text=label; setOnClickListener { action() } }

    private fun requestBlePermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            val p = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            requestPermissions(p, 7)
        } else if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),7)
    }

    private fun scan() {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter
        if (adapter == null || !adapter.isEnabled) { status.text="Включи Bluetooth"; return }
        scanner = adapter.bluetoothLeScanner
        status.text = "Поиск ISP-D0BA07…"
        val callback = object: ScanCallback() {
            override fun onScanResult(callbackType:Int, result:ScanResult) {
                val name = result.device.name ?: result.scanRecord?.deviceName ?: ""
                if (name.contains("ISP", true) || name.contains("D0BA07", true)) {
                    scanner?.stopScan(this)
                    status.text = "Найдено: ${name.ifBlank { "BLE-устройство" }} • подключение…"
                    gatt = result.device.connectGatt(this@MainActivity, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                }
            }
            override fun onScanFailed(errorCode:Int) { status.text="Ошибка сканирования: $errorCode" }
        }
        scanner?.startScan(callback)
        window.decorView.postDelayed({ try { scanner?.stopScan(callback) } catch (_:Exception) {} }, 12000)
    }

    private val gattCallback = object: BluetoothGattCallback() {
        override fun onConnectionStateChange(g:BluetoothGatt, statusCode:Int, newState:Int) {
            runOnUiThread {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    status.text="BLE подключено • поиск характеристик…"
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) status.text="BLE отключено"
            }
        }
        override fun onServicesDiscovered(g:BluetoothGatt, statusCode:Int) {
            val service = g.getService(serviceUuid)
            writeChar = service?.getCharacteristic(writeUuid)
            val notify = service?.getCharacteristic(notifyUuid)
            runOnUiThread {
                status.text = if (writeChar != null && notify != null)
                    "ISP найден • FFF0/9600 WRITE, 9601 NOTIFY\nПротокол команд пока не активирован"
                else "Подключено, но ожидаемые характеристики FFF0 не найдены"
            }
        }
    }

    private fun savePixels() {
        val data = grid.pixels.joinToString(",") { it.toUInt().toString(16) }
        getSharedPreferences("ledstudio",0).edit().putString("pixels",data).apply()
        Toast.makeText(this,"Рисунок сохранён на телефоне",Toast.LENGTH_SHORT).show()
    }

    inner class PixelGrid(context:Context): View(context) {
        val pixels = IntArray(300) { 0xff20232d.toInt() }
        var color = selectedColor
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gap = 3f
        override fun onDraw(c:Canvas) {
            super.onDraw(c)
            val cellW = width / 10f; val cellH = height / 30f
            for (row in 0 until 30) for (col in 0 until 10) {
                paint.color = pixels[row*10+col]
                val r=RectF(col*cellW+gap,row*cellH+gap,(col+1)*cellW-gap,(row+1)*cellH-gap)
                c.drawRoundRect(r, cellW*.18f, cellW*.18f, paint)
            }
        }
        override fun onTouchEvent(e:MotionEvent):Boolean {
            if (e.action==MotionEvent.ACTION_DOWN || e.action==MotionEvent.ACTION_MOVE) {
                val col=(e.x/(width/10f)).toInt().coerceIn(0,9)
                val row=(e.y/(height/30f)).toInt().coerceIn(0,29)
                pixels[row*10+col]=color; invalidate(); return true
            }
            return true
        }
        fun clear(){ pixels.fill(0xff20232d.toInt()); invalidate() }
        fun fill(c:Int){ pixels.fill(c); invalidate() }
    }
}