package co.alertasismica.t114

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Sirena por el canal de alarmas (suena aunque el celular este en silencio,
 * salvo que "No molestar" bloquee las alarmas) y vibracion continua.
 */
class Alarma(private val ctx: Context) {

    private var reproductor: MediaPlayer? = null
    private var tono: ToneGenerator? = null

    private val vibrador: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    val sonando: Boolean
        get() = reproductor != null || tono != null

    fun iniciar() {
        detener()
        subirVolumen()
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            reproductor = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(ctx, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            reproductor?.release()
            reproductor = null
            // Respaldo si el celular no tiene un sonido de alarma configurado
            try {
                tono = ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME).also {
                    it.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 60_000)
                }
            } catch (_: Exception) {
            }
        }
        try {
            vibrador?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 400), 0))
        } catch (_: Exception) {
        }
    }

    /** Aviso breve para confirmaciones y mensajes: dos pitidos y una vibracion. */
    fun avisoCorto() {
        if (sonando) return
        try {
            val t = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
            t.startTone(ToneGenerator.TONE_PROP_BEEP2, 400)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ t.release() }, 800)
        } catch (_: Exception) {
        }
        try {
            vibrador?.vibrate(VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    fun detener() {
        reproductor?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
            it.release()
        }
        reproductor = null
        tono?.let {
            it.stopTone()
            it.release()
        }
        tono = null
        try {
            vibrador?.cancel()
        } catch (_: Exception) {
        }
    }

    private fun subirVolumen() {
        try {
            val am = ctx.getSystemService(AudioManager::class.java) ?: return
            am.setStreamVolume(
                AudioManager.STREAM_ALARM,
                am.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                0
            )
        } catch (_: Exception) {
        }
    }
}
