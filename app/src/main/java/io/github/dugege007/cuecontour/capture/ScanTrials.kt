package io.github.dugege007.cuecontour.capture

import android.content.Context
import androidx.core.content.edit

/** 重启取景时读取，任何开关都不会恢复老的球图。 */
internal enum class ScanTrial(val title: String, val initial: Boolean) {
    LOCAL("离开库边后跟随球缘",true),
    DISTANCES("用近景球距微调远景位置",false),
}

internal class ScanTrials(context: Context) {
    private val store = context.getSharedPreferences("scan-experiments",Context.MODE_PRIVATE)

    fun enabled(trial: ScanTrial) = runCatching { store.getBoolean(trial.name,trial.initial) }
        .getOrDefault(false)

    fun save(trial: ScanTrial, enabled: Boolean) {
        store.edit { putBoolean(trial.name,enabled) }
    }
}
