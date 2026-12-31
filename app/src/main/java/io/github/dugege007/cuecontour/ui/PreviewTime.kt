package io.github.dugege007.cuecontour.ui

import androidx.compose.runtime.*

/**
 * 每个显示帧核验来源和时间。时钟不再跳动时，撤销来源仍会把状态改为 null，
 * 强制撤掉已经提交给合成器的图层。旧来源一旦失效，必须等新帧才能恢复。
 */
@Composable
internal fun rememberPreviewTime(source: Any?, nowNs: () -> Long, valid: (Long) -> Boolean): Long? {
    val clock by rememberUpdatedState(nowNs)
    val current by rememberUpdatedState(valid)
    var tick by remember(source) {
        mutableStateOf(if (source == null) null else clock().takeIf(current))
    }
    LaunchedEffect(source) {
        while (tick != null) {
            withFrameNanos { tick = clock().takeIf(current) }
        }
    }
    return tick
}
