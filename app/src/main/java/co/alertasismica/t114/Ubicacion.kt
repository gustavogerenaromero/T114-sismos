package co.alertasismica.t114

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Ubicacion sin Google Play Services: usa el GPS y la red del propio celular.
 */
@SuppressLint("MissingPermission")
class Ubicacion(private val ctx: Context) {

    private val lm = ctx.getSystemService(LocationManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    fun tienePermiso(): Boolean =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** La mejor ubicacion que el celular ya conoce, sin esperar. */
    fun ultimaConocida(): Location? {
        if (!tienePermiso() || lm == null) return null
        return proveedores().mapNotNull {
            try {
                lm.getLastKnownLocation(it)
            } catch (_: Exception) {
                null
            }
        }.maxByOrNull { it.elapsedRealtimeNanos }
    }

    /** Pide una ubicacion fresca; llama a [listo] una sola vez (o con null si no llega a tiempo). */
    @Suppress("DEPRECATION")
    fun pedirActual(segundosMax: Long, listo: (Location?) -> Unit) {
        if (!tienePermiso() || lm == null) {
            listo(null)
            return
        }
        var entregado = false
        val activos = mutableListOf<LocationListener>()

        fun entregar(loc: Location?) {
            if (entregado) return
            entregado = true
            activos.forEach { l ->
                try {
                    lm.removeUpdates(l)
                } catch (_: Exception) {
                }
            }
            listo(loc)
        }

        for (prov in proveedores()) {
            val oyente = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    main.post { entregar(location) }
                }

                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }
            try {
                lm.requestLocationUpdates(prov, 0L, 0f, oyente, Looper.getMainLooper())
                activos += oyente
            } catch (_: Exception) {
            }
        }
        if (activos.isEmpty()) {
            listo(null)
            return
        }
        main.postDelayed({ entregar(null) }, segundosMax * 1000)
    }

    private fun proveedores(): List<String> {
        val lista = mutableListOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) lista += LocationManager.FUSED_PROVIDER
        return lista.filter {
            try {
                lm?.isProviderEnabled(it) == true
            } catch (_: Exception) {
                false
            }
        }
    }

    companion object {
        /** Segundos desde que se tomo la ubicacion. */
        fun edadSegundos(loc: Location): Long =
            (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000_000L
    }
}
