package co.alertasismica.t114

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity(), AlertaService.Oyente {

    private var servicio: AlertaService? = null
    private val main = Handler(Looper.getMainLooper())
    private var accionPendiente: (() -> Unit)? = null
    private var parpadeoEncendido = false

    private lateinit var pantalla: LinearLayout
    private lateinit var tvBarra: TextView
    private lateinit var tvChica: TextView
    private lateinit var tvGrande: TextView
    private lateinit var tvMedia: TextView
    private lateinit var tvEstado: TextView
    private lateinit var btnBien: Button
    private lateinit var btnAyuda: Button
    private lateinit var btnSilenciar: Button
    private lateinit var etNombre: EditText
    private lateinit var etIp: EditText

    private val conexion = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            servicio = (binder as AlertaService.Enlace).servicio
            servicio?.oyente = this@MainActivity
            pintar()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            servicio = null
            pintar()
        }
    }

    private val parpadeo = object : Runnable {
        override fun run() {
            val s = servicio
            val alarma = s?.alertaActiva != null && s.respuestaEnviada == null
            if (alarma) {
                parpadeoEncendido = !parpadeoEncendido
                pantalla.setBackgroundColor(
                    getColor(if (parpadeoEncendido) R.color.tft_alarma else R.color.tft)
                )
            } else {
                pantalla.setBackgroundResource(R.drawable.marco_tft)
            }
            main.postDelayed(this, if (alarma) 500 else 15_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        pantalla = findViewById(R.id.pantalla)
        tvBarra = findViewById(R.id.tvBarra)
        tvChica = findViewById(R.id.tvChica)
        tvGrande = findViewById(R.id.tvGrande)
        tvMedia = findViewById(R.id.tvMedia)
        tvEstado = findViewById(R.id.tvEstado)
        btnBien = findViewById(R.id.btnBien)
        btnAyuda = findViewById(R.id.btnAyuda)
        btnSilenciar = findViewById(R.id.btnSilenciar)
        etNombre = findViewById(R.id.etNombre)
        etIp = findViewById(R.id.etIp)

        val prefs = getSharedPreferences("ajustes", Context.MODE_PRIVATE)
        etNombre.setText(prefs.getString("nombre", Build.MODEL))
        etIp.setText(prefs.getString("ip", ""))

        btnBien.setOnClickListener { servicio?.responder("bien") }
        btnAyuda.setOnClickListener { servicio?.responder("ayuda") }
        btnSilenciar.setOnClickListener { servicio?.silenciar() }

        findViewById<Button>(R.id.btnBluetooth).setOnClickListener {
            guardarAjustes()
            conPermisos { conectarBluetooth() }
        }
        findViewById<Button>(R.id.btnWifi).setOnClickListener {
            guardarAjustes()
            conPermisos {
                iniciarServicio(
                    Intent(this, AlertaService::class.java)
                        .setAction(AlertaService.ACCION_WIFI)
                        .putExtra(AlertaService.EXTRA_NOMBRE, nombre())
                        .putExtra(AlertaService.EXTRA_IP, etIp.text.toString().trim())
                )
            }
        }
        findViewById<Button>(R.id.btnDetener).setOnClickListener {
            startService(Intent(this, AlertaService::class.java).setAction(AlertaService.ACCION_DETENER))
        }
        findViewById<Button>(R.id.btnProbar).setOnClickListener {
            conPermisos {
                if (servicio == null) {
                    // El servicio maneja la alarma; si no esta corriendo, se arranca sin conexion
                    bindService(Intent(this, AlertaService::class.java), conexion, Context.BIND_AUTO_CREATE)
                    main.postDelayed({ servicio?.probarAlarmaLocal() }, 400)
                } else {
                    servicio?.probarAlarmaLocal()
                }
            }
        }
        findViewById<Button>(R.id.btnBateria).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }

        pintar()
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, AlertaService::class.java), conexion, Context.BIND_AUTO_CREATE)
        main.post(parpadeo)
    }

    override fun onStop() {
        servicio?.oyente = null
        try {
            unbindService(conexion)
        } catch (_: Exception) {
        }
        servicio = null
        main.removeCallbacks(parpadeo)
        super.onStop()
    }

    override fun alCambiar() {
        pintar()
        main.removeCallbacks(parpadeo)
        main.post(parpadeo)
    }

    // ---------------- pantalla ----------------

    private fun pintar() {
        val s = servicio
        val alerta = s?.alertaActiva
        val respuesta = s?.respuestaEnviada
        val conectado = s?.conectado == true
        val hora = s?.horaActual() ?: java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())

        tvBarra.text = (if (conectado) "MESH OK" else "SIN RED") + "    $hora    BAT 87%"
        tvBarra.setTextColor(getColor(if (conectado) R.color.tft_ok else R.color.tft_tenue))
        tvEstado.text = s?.estadoTexto ?: "Sin conectar"

        when {
            alerta != null && respuesta == null -> {
                tvChica.setTextColor(getColor(R.color.tft_tenue))
                val simulacro = if (alerta.optString("t") == "prueba") "SIMULACRO · " else ""
                tvChica.text = simulacro + alerta.optString("hora")
                tvGrande.text = "SISMO M${alerta.optString("mag")}"
                tvGrande.setTextColor(getColor(R.color.tft_mal))
                tvMedia.text = "${alerta.optString("km")} km de Bogota\nVERDE: BIEN  ROJO: AYUDA"
            }
            respuesta != null -> {
                val bien = respuesta == "bien"
                val aviso = s?.aviso
                tvChica.text = if (aviso != null) "RECIBIDO ✓ ${s?.avisoHora ?: ""}" else "ENVIANDO REPORTE…"
                tvChica.setTextColor(getColor(if (aviso != null) R.color.tft_ok else R.color.tft_tenue))
                tvGrande.text = if (bien) "ESTOY BIEN" else "PIDO AYUDA"
                tvGrande.setTextColor(getColor(if (bien) R.color.tft_ok else R.color.tft_mal))
                tvMedia.text = (aviso ?: "Esperando confirmación") +
                    "\nUbicación: ${s?.ubicacionEnviada ?: "-"}"
            }
            s?.aviso != null -> {
                tvChica.text = "MENSAJE ${s?.avisoHora ?: ""}"
                tvChica.setTextColor(getColor(R.color.tft_ok))
                tvGrande.text = if (conectado) "EN ESPERA" else "SIN CONEXION"
                tvGrande.setTextColor(getColor(R.color.tft_texto))
                tvMedia.text = s?.aviso
            }
            else -> {
                tvChica.setTextColor(getColor(R.color.tft_tenue))
                tvChica.text = nombre()
                tvGrande.text = if (conectado) "EN ESPERA" else "SIN CONEXION"
                tvGrande.setTextColor(getColor(R.color.tft_texto))
                tvMedia.text = if (conectado) "Sin alertas activas" else "Conecta con el cerebro central"
            }
        }

        val esperando = alerta != null && respuesta == null
        btnBien.isEnabled = esperando
        btnAyuda.isEnabled = esperando
        btnBien.alpha = if (esperando) 1f else 0.45f
        btnAyuda.alpha = if (esperando) 1f else 0.45f
        btnSilenciar.visibility = if (s?.alarmaSonando == true) View.VISIBLE else View.GONE
    }

    // ---------------- conexion ----------------

    private fun conectarBluetooth() {
        val adaptador = getSystemService(BluetoothManager::class.java)?.adapter
        if (adaptador == null) {
            tvEstado.text = "Este celular no tiene Bluetooth."
            return
        }
        if (!adaptador.isEnabled) {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 2)
            } catch (_: SecurityException) {
                tvEstado.text = "Enciende el Bluetooth y vuelve a intentar."
            }
            return
        }
        iniciarServicio(
            Intent(this, AlertaService::class.java)
                .setAction(AlertaService.ACCION_BT)
                .putExtra(AlertaService.EXTRA_NOMBRE, nombre())
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2 && resultCode == RESULT_OK) conectarBluetooth()
    }

    private fun iniciarServicio(intent: Intent) {
        startForegroundService(intent)
        bindService(Intent(this, AlertaService::class.java), conexion, Context.BIND_AUTO_CREATE)
    }

    private fun nombre(): String = etNombre.text.toString().trim().ifEmpty { "Android" }

    private fun guardarAjustes() {
        getSharedPreferences("ajustes", Context.MODE_PRIVATE).edit()
            .putString("nombre", nombre())
            .putString("ip", etIp.text.toString().trim())
            .apply()
    }

    // ---------------- permisos ----------------

    private fun permisosNecesarios(): List<String> {
        val lista = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            lista += Manifest.permission.BLUETOOTH_SCAN
            lista += Manifest.permission.BLUETOOTH_CONNECT
        }
        // Ubicacion: para enviarla con la respuesta (y para Bluetooth en Android 11 o anterior)
        lista += Manifest.permission.ACCESS_FINE_LOCATION
        lista += Manifest.permission.ACCESS_COARSE_LOCATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            lista += Manifest.permission.POST_NOTIFICATIONS
        }
        return lista.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    private fun conPermisos(accion: () -> Unit) {
        val faltan = permisosNecesarios()
        if (faltan.isEmpty()) {
            accion()
        } else {
            accionPendiente = accion
            requestPermissions(faltan.toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1) return
        val negados = permissions.filterIndexed { i, _ -> grantResults.getOrNull(i) != PackageManager.PERMISSION_GRANTED }
        val opcionales = mutableSetOf(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Desde Android 12 la ubicacion no es necesaria para Bluetooth: si la niegan, se responde sin ella
            opcionales += Manifest.permission.ACCESS_FINE_LOCATION
            opcionales += Manifest.permission.ACCESS_COARSE_LOCATION
        } else {
            // En Android 11 o anterior basta con una de las dos
            if (Manifest.permission.ACCESS_FINE_LOCATION in negados &&
                Manifest.permission.ACCESS_COARSE_LOCATION !in negados
            ) opcionales += Manifest.permission.ACCESS_FINE_LOCATION
        }
        val bluetoothNegado = negados.any { it !in opcionales }
        if (bluetoothNegado) {
            tvEstado.text = "Sin permiso de Bluetooth la app no puede conectarse. Actívalo en Ajustes > Apps > T114 Alerta."
            accionPendiente = null
            return
        }
        accionPendiente?.invoke()
        accionPendiente = null
    }
}
