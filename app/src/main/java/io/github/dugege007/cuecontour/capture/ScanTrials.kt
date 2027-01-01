package io.github.dugege007.cuecontour.capture

import android.content.Context
import androidx.core.content.edit
import io.github.dugege007.cuecontour.core.NumberOptions

/** 重启取景时读取，任何开关都不会恢复老的球图。 */
internal enum class ScanTrial(val title: String, val initial: Boolean) {
    DEPTH("全数据录像时采集后摄深度",false),
    LOCAL("离开库边后跟随球缘",true),
    DISTANCES("用近景球距微调远景位置",false),
    DIGITS("读取球面数字",false),
    COLORS("按颜色与花色推断球号",false),
    PALETTE("学习本局已核实的配色",false),
    UNIQUE("整桌核对重复号码",false),
}

internal class ScanTrials(context: Context) {
    private val store = context.getSharedPreferences("scan-experiments",Context.MODE_PRIVATE)

    fun enabled(trial: ScanTrial) = runCatching { store.getBoolean(trial.name,trial.initial) }
        .getOrDefault(false)

    fun numbers(): NumberOptions {
        val follow = enabled(ScanTrial.LOCAL)
        val colors = follow && enabled(ScanTrial.COLORS)
        return NumberOptions(follow && enabled(ScanTrial.DIGITS),colors,
            colors && enabled(ScanTrial.PALETTE),colors && enabled(ScanTrial.UNIQUE))
    }

    fun save(trial: ScanTrial, enabled: Boolean) {
        store.edit { putBoolean(trial.name,enabled) }
    }
}
