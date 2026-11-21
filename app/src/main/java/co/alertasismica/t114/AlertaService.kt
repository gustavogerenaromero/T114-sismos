package co.alertasismica.t114

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.net.wifi.WifiManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * Servicio en primer plano: mantiene la conexion con el cerebro central
 * (Bluetooth o Wi-Fi) aunque la pantalla este apagada, y hace sonar la alarma.
 */
@SuppressLint("MissingPermission")
class AlertaService : Service() {

    companion object {
        val SERVICIO: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dc5114")
        val ALERTA: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dc5114")
        val RESPUESTA: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dc5114")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val ACCION_BT = "co.alertasismica.t114.BT"
        const val ACCION_WIFI = "co.alertasismica.t114.WIFI"
        const val ACCION_DETENER = "co.alertasismica.t114.DETENER"
        const val ACCION_BIEN = "co.alertasismica.t114.BIEN"
        const val ACCION_AYUDA = "co.alertasismica.t114.AYUDA"
        const val ACCION_SILENCIAR = "co.alertasismica.t114.SILENCIAR"
        const val EXTRA_NOMBRE = "nombre"
        const val EXTRA_IP = "ip"

        private const val CANAL_SERVICIO = "servicio"
        private const val CANAL_ALERTAS = "alertas"
        private const val NOTIF_SERVICIO = 1
        private const val NOTIF_ALERTA = 2
        private const val NOTIF_MENSAJE = 3
    }

    interface Oyente {
        fun alCambiar()
    }

    inner class Enlace : Binder() {
        val servicio: AlertaService get() = this@AlertaService
    }

    // ---------------- estado visible ----------------
    var oyente: Oyente? = null
    var modo: String? = null          // "bt" | "wifi" | null
        private set
    var conectado = false
        private set
    var estadoTexto = "Sin conectar"
        private set
    var alertaActiva: JSONObject? = null
        private set
    var respuestaEnviada: String? = null
        private set
    val alarmaSonando: Boolean get() = alarma.sonando

    private var nombre = "Android"
    var aviso: String? = null          // confirmacion o mensaje recibido del cerebro central
        private set
    var avisoHora: String? = null
        private set
    var ubicacionEnviada: String? = null
        private set
    private var ultimoN = -1
    private lateinit var ubicacion: Ubicacion

    private val main = Handler(Looper.getMainLooper())
    private lateinit var alarma: Alarma
    private var wakeLock: PowerManager.WakeLock? = null

    // ---------------- Bluetooth ----------------
    private var gatt: BluetoothGatt? = null
    private var dispositivo: BluetoothDevice? = null
    private var caracAlerta: BluetoothGattCharacteristic? = null
    private var caracResp: BluetoothGattCharacteristic? = null
    private var escaneando = false
    private var lecturaInicial = true

    // Las operaciones GATT deben ir de a una
    private val cola = ArrayDeque<() -> Boolean>()
    private var opEnCurso = false
    private val vigilante = Runnable { opEnCurso = false; siguienteOp() }

    // ---------------- Wi-Fi ----------------
    @Volatile private var hiloWifi: Thread? = null
    private var ipPc = ""
    // Mantienen despiertos el procesador y el Wi-Fi con la pantalla apagada
    private var candadoCpu: PowerManager.WakeLock? = null
    private var candadoWifi: WifiManager.WifiLock? = null

    private val latido = object : Runnable {
        override fun run() {
            if (conectado) enviarJson(JSONObject().put("t", "ping"))
            main.postDelayed(this, 15_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        alarma = Alarma(this)
        ubicacion = Ubicacion(this)
        crearCanales()
    }

    override fun onBind(intent: Intent?): IBinder = Enlace()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACCION_BT -> {
                ponerEnPrimerPlano()
                nombre = intent.getStringExtra(EXTRA_NOMBRE) ?: nombre
                detenerConexiones()
                iniciarBluetooth()
            }
            ACCION_WIFI -> {
                ponerEnPrimerPlano()
                nombre = intent.getStringExtra(EXTRA_NOMBRE) ?: nombre
                ipPc = intent.getStringExtra(EXTRA_IP) ?: ipPc
                detenerConexiones()
                iniciarWifi()
            }
            ACCION_BIEN -> responder("bien")
            ACCION_AYUDA -> responder("ayuda")
            ACCION_SILENCIAR -> silenciar()
            ACCION_DETENER -> {
                detenerConexiones()
                alarma.detener()
                cambiarEstado("Desconectado")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        detenerConexiones()
        alarma.detener()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // =========================================================
    // Acciones publicas (desde la pantalla)
    // =========================================================

    fun responder(valor: String) {
        val alerta = alertaActiva ?: return
        respuestaEnviada = valor
        alarma.detener()
        liberarWakeLock()
        cancelarNotificacionAlerta()
        avisarCambio()
        if (alerta.optBoolean("local")) return
        val idAlerta = alerta.optString("id")
        val reporte = JSONObject()
            .put("t", "estado")
            .put("v", valor)
            .put("id", idAlerta)
            .put("nombre", nombre)
        // 1) Se envia ya, con la ultima ubicacion conocida (no hay que esperar al GPS)
        val ultima = ubicacion.ultimaConocida()
        if (ultima != null) {
            ponerUbicacion(reporte, ultima)
            reporte.put("edad", Ubicacion.edadSegundos(ultima))
            ubicacionEnviada = "±${ultima.accuracy.toInt()} m"
        } else {
            ubicacionEnviada = if (ubicacion.tienePermiso()) "buscando…" else "sin permiso de ubicación"
        }
        enviarJson(reporte)
        avisarCambio()
        // 2) Luego se manda una ubicacion fresca si llega en menos de 20 s
        ubicacion.pedirActual(20) { fresca ->
            if (fresca != null) {
                val actualizacion = JSONObject()
                    .put("t", "ubicacion")
                    .put("id", idAlerta)
                    .put("nombre", nombre)
                ponerUbicacion(actualizacion, fresca)
                enviarJson(actualizacion)
                ubicacionEnviada = "±${fresca.accuracy.toInt()} m"
            } else if (ultima == null) {
                ubicacionEnviada = "no disponible"
            }
            avisarCambio()
        }
    }

    private fun ponerUbicacion(json: JSONObject, loc: android.location.Location) {
        // 5 decimales = ~1 m; mantiene el mensaje corto para la radio
        json.put("lat", Math.round(loc.latitude * 100000) / 100000.0)
        json.put("lon", Math.round(loc.longitude * 100000) / 100000.0)
        json.put("prec", loc.accuracy.toInt())
    }

    fun silenciar() {
        alarma.detener()
        avisarCambio()
    }

    fun probarAlarmaLocal() {
        recibir(
            JSONObject()
                .put("t", "prueba")
                .put("n", "local-${System.currentTimeMillis()}")
                .put("id", "local")
                .put("mag", 5.8)
                .put("km", 120)
                .put("hora", horaActual())
                .put("local", true),
            inicial = false
        )
    }

    // =========================================================
    // Recepcion de alertas
    // =========================================================

    private fun recibir(msg: JSONObject?, inicial: Boolean) {
        if (msg == null) return
        main.post {
            if (!msg.optBoolean("local")) {
                val n = msg.optInt("n", -1)
                if (inicial) {
                    ultimoN = n                 // linea base al conectar (tambien si el PC se reinicio)
                    return@post
                }
                if (n <= ultimoN) return@post
                ultimoN = n
            }
            if (inicial) return@post            // no reaccionar a mensajes viejos al conectar
            val para = msg.optString("para")
            if (para.isNotEmpty() && !para.equals(nombre, ignoreCase = true)) return@post
            when (msg.optString("t")) {
                "sismo", "prueba" -> nuevaAlerta(msg)
                "recibido", "mensaje" -> nuevoAviso(msg)
            }
        }
    }

    private fun nuevoAviso(msg: JSONObject) {
        aviso = msg.optString("txt")
        avisoHora = horaActual()
        alarma.avisoCorto()
        if (msg.optString("t") == "mensaje") mostrarNotificacionMensaje(aviso ?: "")
        avisarCambio()
    }

    private fun nuevaAlerta(msg: JSONObject) {
        run {
            alertaActiva = msg
            respuestaEnviada = null
            aviso = null
            ubicacionEnviada = null
            tomarWakeLock()
            alarma.iniciar()
            mostrarNotificacionAlerta(msg)
            avisarCambio()
            // Abrir la pantalla encima del bloqueo
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } catch (_: Exception) {
                // Android puede bloquear abrir pantallas desde segundo plano;
                // la notificacion de pantalla completa cubre ese caso.
            }
        }
    }

    // =========================================================
    // Bluetooth
    // =========================================================

    private fun iniciarBluetooth() {
        modo = "bt"
        val adaptador = getSystemService(BluetoothManager::class.java)?.adapter
        if (adaptador == null || !adaptador.isEnabled) {
            cambiarEstado("Bluetooth apagado. Enciéndelo y vuelve a conectar.")
            return
        }
        val dev = dispositivo
        if (dev != null) {
            conectarGatt(dev)
            return
        }
        val escaner = adaptador.bluetoothLeScanner ?: run {
            cambiarEstado("Este celular no puede buscar aparatos Bluetooth LE.")
            return
        }
        cambiarEstado("Buscando T114-SIM…")
        val ajustes = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        escaneando = true
        escaner.startScan(null, ajustes, escaneo)
        main.postDelayed({
            if (escaneando) {
                detenerEscaneo()
                cambiarEstado("No encontré T114-SIM. ¿Está corriendo cerebro.py con Bluetooth?")
            }
        }, 20_000)
    }

    private val escaneo = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val registro = result.scanRecord
            val nombreDev = result.device.name ?: registro?.deviceName ?: ""
            val tieneServicio = registro?.serviceUuids?.contains(ParcelUuid(SERVICIO)) == true
            if (tieneServicio || nombreDev.startsWith("T114")) {
                detenerEscaneo()
                dispositivo = result.device
                main.post { conectarGatt(result.device) }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            escaneando = false
            cambiarEstado("Falló la búsqueda Bluetooth (código $errorCode).")
        }
    }

    private fun detenerEscaneo() {
        if (!escaneando) return
        escaneando = false
        try {
            getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(escaneo)
        } catch (_: Exception) {
        }
    }

    private fun conectarGatt(dev: BluetoothDevice) {
        cambiarEstado("Conectando con ${dev.name ?: "T114-SIM"}…")
        lecturaInicial = true
        gatt?.close()
        gatt = dev.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, nuevoEstado: Int) {
            main.post {
                if (nuevoEstado == BluetoothProfile.STATE_CONNECTED) {
                    cambiarEstado("Conectado, preparando…")
                    if (!g.requestMtu(247)) g.discoverServices()
                } else if (nuevoEstado == BluetoothProfile.STATE_DISCONNECTED) {
                    conectado = false
                    caracAlerta = null
                    caracResp = null
                    cola.clear()
                    opEnCurso = false
                    g.close()
                    if (gatt == g) gatt = null
                    if (modo == "bt") {
                        cambiarEstado("Se perdió la conexión Bluetooth. Reintentando…")
                        main.postDelayed({ if (modo == "bt" && gatt == null) iniciarBluetooth() }, 3_000)
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            main.post { g.discoverServices() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                val servicio = g.getService(SERVICIO)
                caracAlerta = servicio?.getCharacteristic(ALERTA)
                caracResp = servicio?.getCharacteristic(RESPUESTA)
                val ca = caracAlerta
                if (ca == null || caracResp == null) {
                    cambiarEstado("El aparato no tiene el servicio de alertas.")
                    g.disconnect()
                    return@post
                }
                g.setCharacteristicNotification(ca, true)
                encolar { escribirDescriptor(g, ca) }
                encolar { g.readCharacteristic(ca) }
                conectado = true
                cambiarEstado("Bluetooth: conectado a ${g.device.name ?: "T114-SIM"}")
                enviarJson(JSONObject().put("t", "hola").put("nombre", nombre))
                main.removeCallbacks(latido)
                main.postDelayed(latido, 15_000)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            opTerminada()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            opTerminada()
        }

        // Android 12 o anterior
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            leido(c.uuid, c.value, status)
        }

        // Android 13 o mas reciente
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            leido(c.uuid, value, status)
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            cambio(g, c, c.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            cambio(g, c, value)
        }
    }

    private fun leido(uuid: UUID, valor: ByteArray?, status: Int) {
        if (uuid == ALERTA && status == BluetoothGatt.GATT_SUCCESS) {
            val inicial = lecturaInicial
            lecturaInicial = false
            recibir(parsear(valor), inicial)
        }
        opTerminada()
    }

    private fun cambio(g: BluetoothGatt, c: BluetoothGattCharacteristic, valor: ByteArray?) {
        if (c.uuid != ALERTA) return
        val msg = parsear(valor)
        if (msg != null) {
            recibir(msg, inicial = false)
        } else {
            // Mensaje cortado: se lee completo
            encolar { g.readCharacteristic(c) }
        }
    }

    @Suppress("DEPRECATION")
    private fun escribirDescriptor(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        val d = c.getDescriptor(CCCD) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
        } else {
            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(d)
        }
    }

    @Suppress("DEPRECATION")
    private fun escribirRespuesta(datos: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = caracResp ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, datos, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        } else {
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            c.value = datos
            g.writeCharacteristic(c)
        }
    }

    private fun encolar(op: () -> Boolean) {
        main.post {
            cola.addLast(op)
            siguienteOp()
        }
    }

    private fun siguienteOp() {
        if (opEnCurso) return
        while (cola.isNotEmpty()) {
            val op = cola.removeFirst()
            val inicio = try {
                op()
            } catch (_: Exception) {
                false
            }
            if (inicio) {
                opEnCurso = true
                main.removeCallbacks(vigilante)
                main.postDelayed(vigilante, 5_000)
                return
            }
        }
    }

    private fun opTerminada() {
        main.post {
            main.removeCallbacks(vigilante)
            opEnCurso = false
            siguienteOp()
        }
    }

    // =========================================================
    // Wi-Fi (respaldo)
    // =========================================================

    private fun iniciarWifi() {
        modo = "wifi"
        if (ipPc.isBlank()) {
            cambiarEstado("Escribe la IP del PC para conectar por Wi-Fi.")
            return
        }
        cambiarEstado("Conectando por Wi-Fi con $ipPc…")
        tomarCandadosWifi()
        val hilo = Thread {
            var primera = true
            var fallos = 0
            while (hiloWifi === Thread.currentThread()) {
                try {
                    val nom = URLEncoder.encode(nombre, "UTF-8")
                    val desde = if (primera) 0 else ultimoN.coerceAtLeast(0)
                    val texto = http("GET", "http://$ipPc:8000/api/alerta?desde=$desde&nombre=$nom", null)
                    if (primera) {
                        http("POST", "http://$ipPc:8000/api/respuesta",
                            JSONObject().put("t", "hola").put("nombre", nombre).toString())
                    }
                    val resp = JSONObject(texto)
                    val ultimoPc = resp.optInt("ultimo", 0)
                    if (!primera && ultimoPc < ultimoN) {
                        // El PC se reinicio y su contador volvio a empezar
                        main.post { ultimoN = ultimoPc }
                    }
                    if (primera) {
                        // Linea base: no reaccionar a lo que ya estaba en la bandeja
                        recibir(JSONObject().put("t", "listo").put("n", resp.optInt("ultimo", 0)), true)
                    } else {
                        val lista = resp.optJSONArray("mensajes")
                        if (lista != null) for (i in 0 until lista.length()) recibir(lista.optJSONObject(i), false)
                    }
                    if (primera || !conectado) {
                        conectado = true
                        cambiarEstado("Wi-Fi: conectado al PC ($ipPc)")
                    }
                    primera = false
                    fallos = 0
                } catch (e: Exception) {
                    fallos++
                    if (fallos == 1 || fallos % 10 == 0) {
                        conectado = false
                        cambiarEstado("Wi-Fi: el PC no responde en $ipPc:8000")
                    }
                }
                try {
                    Thread.sleep(2_500)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        hiloWifi = hilo
        hilo.start()
    }

    private fun http(metodo: String, url: String, cuerpo: String?): String {
        val con = URL(url).openConnection() as HttpURLConnection
        try {
            con.requestMethod = metodo
            con.connectTimeout = 4_000
            con.readTimeout = 4_000
            con.useCaches = false
            if (cuerpo != null) {
                con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json")
                con.outputStream.use { it.write(cuerpo.toByteArray(Charsets.UTF_8)) }
            }
            if (con.responseCode !in 200..299) throw Exception("HTTP ${con.responseCode}")
            return con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            con.disconnect()
        }
    }

    // =========================================================
    // Envio comun
    // =========================================================

    private fun enviarJson(json: JSONObject) {
        when (modo) {
            "bt" -> {
                val datos = json.toString().toByteArray(Charsets.UTF_8)
                encolar { escribirRespuesta(datos) }
            }
            "wifi" -> Thread {
                try {
                    http("POST", "http://$ipPc:8000/api/respuesta", json.toString())
                } catch (_: Exception) {
                    cambiarEstado("Wi-Fi: no se pudo enviar al PC")
                }
            }.start()
        }
    }

    private fun detenerConexiones() {
        modo = null
        ultimoN = -1
        conectado = false
        detenerEscaneo()
        main.removeCallbacks(latido)
        cola.clear()
        opEnCurso = false
        gatt?.let {
            try {
                it.disconnect()
                it.close()
            } catch (_: Exception) {
            }
        }
        gatt = null
        caracAlerta = null
        caracResp = null
        hiloWifi?.interrupt()
        hiloWifi = null
        liberarCandadosWifi()
    }

    @Suppress("DEPRECATION")
    private fun tomarCandadosWifi() {
        liberarCandadosWifi()
        try {
            candadoCpu = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "t114:wifi")
                .also { it.acquire() }
            candadoWifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "t114:wifi")
                .also { it.acquire() }
        } catch (_: Exception) {
        }
    }

    private fun liberarCandadosWifi() {
        candadoCpu?.let { if (it.isHeld) it.release() }
        candadoCpu = null
        candadoWifi?.let { if (it.isHeld) it.release() }
        candadoWifi = null
    }

    // =========================================================
    // Notificaciones y utilidades
    // =========================================================

    private fun crearCanales() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CANAL_SERVICIO, "Escuchando alertas", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CANAL_ALERTAS, "Alertas de sismo", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)          // el sonido lo pone la alarma
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setBypassDnd(true)
            }
        )
    }

    private fun abrirApp(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun accion(accion: String, codigo: Int): PendingIntent = PendingIntent.getService(
        this, codigo,
        Intent(this, AlertaService::class.java).setAction(accion),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notificacionServicio(): Notification =
        Notification.Builder(this, CANAL_SERVICIO)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("T114 Alerta")
            .setContentText(estadoTexto)
            .setContentIntent(abrirApp())
            .setOngoing(true)
            .build()

    private fun ponerEnPrimerPlano() {
        val n = notificacionServicio()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                var tipos = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (ubicacion.tienePermiso()) tipos = tipos or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                startForeground(NOTIF_SERVICIO, n, tipos)
            } else {
                startForeground(NOTIF_SERVICIO, n)
            }
        } catch (e: Exception) {
            cambiarEstado("No pude quedar escuchando en segundo plano: ${e.message}")
        }
    }

    private fun mostrarNotificacionAlerta(msg: JSONObject) {
        val titulo = "SISMO M${msg.optString("mag")} a ${msg.optString("km")} km de Bogotá"
        val n = Notification.Builder(this, CANAL_ALERTAS)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(if (msg.optString("t") == "prueba") "SIMULACRO · $titulo" else titulo)
            .setContentText("Reporta cómo estás")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(abrirApp())
            .setFullScreenIntent(abrirApp(), true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(sinIcono, "Estoy bien", accion(ACCION_BIEN, 10)).build())
            .addAction(Notification.Action.Builder(sinIcono, "Necesito ayuda", accion(ACCION_AYUDA, 11)).build())
            .addAction(Notification.Action.Builder(sinIcono, "Silenciar", accion(ACCION_SILENCIAR, 12)).build())
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ALERTA, n)
        } catch (_: SecurityException) {
        }
    }

    private fun mostrarNotificacionMensaje(texto: String) {
        val n = Notification.Builder(this, CANAL_ALERTAS)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Mensaje del cerebro central")
            .setContentText(texto)
            .setStyle(Notification.BigTextStyle().bigText(texto))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(abrirApp())
            .setAutoCancel(true)
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_MENSAJE, n)
        } catch (_: SecurityException) {
        }
    }

    private fun cancelarNotificacionAlerta() {
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ALERTA)
    }

    private fun tomarWakeLock() {
        liberarWakeLock()
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "t114:alarma").also {
            it.acquire(10 * 60 * 1000L)
        }
    }

    private fun liberarWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun cambiarEstado(texto: String) {
        main.post {
            estadoTexto = texto
            try {
                if (modo != null) {
                    getSystemService(NotificationManager::class.java).notify(NOTIF_SERVICIO, notificacionServicio())
                }
            } catch (_: SecurityException) {
            }
            avisarCambio()
        }
    }

    private fun avisarCambio() {
        main.post { oyente?.alCambiar() }
    }

    private fun parsear(valor: ByteArray?): JSONObject? = try {
        if (valor == null) null else JSONObject(String(valor, Charsets.UTF_8))
    } catch (_: Exception) {
        null
    }

    fun horaActual(): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())

    private val sinIcono: android.graphics.drawable.Icon? = null
}
