package io.github.dugege007.cuecontour.core

/** 原始图像 → 取景裁剪 → 转正 → 镜像 → 预览窗口。黑边与窗口外不产生触点。 */
class PreviewTransform(
    val info: FrameInfo, val crop: FrameCrop, val width: Int, val height: Int,
    val fill: Boolean = false, val mirror: Boolean = false,
) {
    init {
        require(width > 0 && height > 0)
        require(crop.width <= info.widthPx - crop.left && crop.height <= info.heightPx - crop.top)
    }

    private val sx = width.toDouble() / crop.uprightWidth
    private val sy = height.toDouble() / crop.uprightHeight
    val scale = if (fill) maxOf(sx, sy) else minOf(sx, sy)
    private val left = (width - scale * crop.uprightWidth) / 2
    private val top = (height - scale * crop.uprightHeight) / 2

    private fun flip(x: Double) = if (mirror) crop.uprightWidth - x else x
    private fun inWindow(p: ImagePoint) = p.xPx >= 0 && p.xPx < width && p.yPx >= 0 && p.yPx < height
    private fun inCrop(p: ImagePoint) = p.xPx >= crop.left && p.xPx < crop.left + crop.width &&
        p.yPx >= crop.top && p.yPx < crop.top + crop.height

    fun screen(raw: ImagePoint): ImagePoint? {
        if (!inCrop(raw)) return null
        val p = crop.rotate(raw)
        return ImagePoint(left + flip(p.xPx) * scale, top + p.yPx * scale).takeIf(::inWindow)
    }

    fun raw(screen: ImagePoint): ImagePoint? {
        if (!inWindow(screen)) return null
        val p = ImagePoint(flip((screen.xPx - left) / scale), (screen.yPx - top) / scale)
        return crop.raw(p).takeIf(::inCrop)
    }
}
