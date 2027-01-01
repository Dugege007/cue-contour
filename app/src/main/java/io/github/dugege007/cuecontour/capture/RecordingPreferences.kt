package io.github.dugege007.cuecontour.capture

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.dugege007.cuecontour.history.*
import org.json.JSONObject

internal class RecordingPreferences(private val store: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("recording-v2",Context.MODE_PRIVATE))

    private fun flag(key: String, fallback: Boolean) = runCatching { store.getBoolean(key,fallback) }
        .getOrDefault(false)
    fun read(full: Boolean = false): ClipOptions {
        val audio = flag(if (full) "developerAudio" else "ordinaryAudio",!full)
        return ClipOptions(audio,full || flag("ordinaryAr",true),if (full) batch() else null,
            stereo=full && audio && flag("stereo",true))
    }
    fun setAudio(full: Boolean, enabled: Boolean) {
        store.edit { putBoolean(if (full) "developerAudio" else "ordinaryAudio",enabled) }
    }
    fun setAr(value: Boolean) { store.edit { putBoolean("ordinaryAr",value) } }
    fun setStereo(value: Boolean) { store.edit { putBoolean("stereo",value) } }
    fun denied() = flag("denied",false)
    fun permission(allowed: Boolean) { store.edit { putBoolean("denied",!allowed) } }

    fun batch() = runCatching {
        CaptureBatch.read(JSONObject(requireNotNull(store.getString("batch",null))))
    }.getOrElse { CaptureBatch().also(::save) }

    fun save(batch: CaptureBatch) { store.edit { putString("batch",batch.json().toString()) } }
}

/** 允许系统授权面板造成的临时暂停，只能由原手势在同一前台局次消费一次。 */
internal class RecordPermissionGate {
    private var pending: ScanRound? = null
    private var accepted: Boolean? = null
    private var issued = 0L
    fun begin(round: ScanRound): Long {
        check(pending == null)
        pending = round
        accepted = null
        return ++issued
    }
    fun result(id: Long, allowed: Boolean) {
        if (pending != null && id == issued && accepted == null) accepted = allowed
    }
    fun consume(round: ScanRound, resumed: Boolean, granted: Boolean): Boolean? {
        if (pending != round) { clear(); return null }
        if (!resumed) return null
        val allowed = accepted ?: return null
        clear()
        return allowed && granted
    }
    fun clear() {
        pending = null
        accepted = null
    }
}
