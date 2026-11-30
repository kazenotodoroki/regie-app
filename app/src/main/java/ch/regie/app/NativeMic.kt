package ch.regie.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Base64
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Capture micro côté Android, avec choix explicite de l'entrée.
 * Sans elle, Android bascule sur l'entrée USB dès qu'une prise USB-C audio est branchée,
 * même quand on ne s'en sert que pour la sortie vers la console.
 * Les échantillons (float 32 bits, mono) partent vers la page par blocs de 10 ms.
 */
class NativeMic(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val binary = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
    @Volatile private var running = false
    private var thread: Thread? = null
    private var proxy: JavaScriptReplyProxy? = null

    fun devicesJson(): String {
        val arr = JSONArray()
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val builtins = inputs.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        for (d in inputs) {
            val name = labelOf(d, builtins) ?: continue
            arr.put(JSONObject().put("id", d.id).put("name", name).put("builtin", d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC))
        }
        return arr.toString()
    }

    private fun labelOf(d: AudioDeviceInfo, builtins: List<AudioDeviceInfo>): String? = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> {
            if (builtins.size <= 1) "Micro du téléphone"
            else {
                val addr = if (Build.VERSION.SDK_INT >= 28) d.address.lowercase() else ""
                val where = when {
                    "bottom" in addr -> "bas"
                    "back" in addr -> "arrière"
                    "top" in addr -> "haut"
                    else -> (builtins.indexOf(d) + 1).toString()
                }
                "Micro du téléphone ($where)"
            }
        }
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB : ${d.productName}"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Micro du casque filaire"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth : ${d.productName}"
        else -> null
    }

    /** À appeler sur le thread principal. */
    @SuppressLint("MissingPermission")
    fun start(deviceId: Int, sampleRate: Int, reply: JavaScriptReplyProxy) {
        stop()
        proxy = reply
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val dev = inputs.firstOrNull { it.id == deviceId } ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        // Source sans traitement (pas de gain automatique ni de réduction de bruit) quand l'appareil la propose
        val source = if (am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true")
            MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val rec = try {
            AudioRecord.Builder().setAudioSource(source).setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf, sampleRate / 5 * 4)).build()
        } catch (e: Exception) {
            send("error:" + (e.message ?: "init")); return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); send("error:init"); return }
        if (dev != null) rec.setPreferredDevice(dev)
        try { rec.startRecording() } catch (e: Exception) { rec.release(); send("error:start"); return }

        running = true
        val block = sampleRate / 100
        thread = Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = FloatArray(block)
            val bb = ByteBuffer.allocate(block * 4).order(ByteOrder.LITTLE_ENDIAN)
            while (running) {
                val n = rec.read(buf, 0, block, AudioRecord.READ_BLOCKING)
                if (n < 0) break
                if (n == 0) continue
                bb.clear(); bb.asFloatBuffer().put(buf, 0, n)
                val bytes = bb.array().copyOf(n * 4)
                main.post { if (running) deliver(bytes) }
            }
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
        }.also { it.start() }
        val builtins = inputs.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        send("started:" + (dev?.let { labelOf(it, builtins) } ?: ""))
    }

    fun stop() {
        running = false
        thread?.join(300)
        thread = null
    }

    @SuppressLint("RequiresFeature")
    private fun deliver(bytes: ByteArray) {
        val p = proxy ?: return
        if (binary) p.postMessage(bytes)
        else p.postMessage("b64:" + Base64.encodeToString(bytes, Base64.NO_WRAP))
    }

    private fun send(msg: String) {
        main.post { proxy?.postMessage(msg) }
    }
}
