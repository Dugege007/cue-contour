package io.github.dugege007.cuecontour.core

/**
 * 只校准彩色像素足够且已经通过候选筛选的全色和花色球。
 * 不改变检测、计数、白球/黑八/待定的判定，也不作为球路置信度。
 */
class StripeCalibration private constructor(val whitePercent: Int) {
    internal fun classify(white: Int, count: Int): BallKind =
        if (white.toLong() * 100 > count.toLong() * whitePercent) BallKind.STRIPE else BallKind.SOLID

    companion object {
        val DEFAULT = StripeCalibration(23)
        internal val range = 17..30
        private val format = Regex("""cuecontour-stripe-v1 ([0-9]{2})(?:\r?\n)?""")

        /** 空值、截断、未知版本或越界均交由使用方回退。 */
        fun parse(text: String): StripeCalibration? {
            val value = format.matchEntire(text)?.groupValues?.get(1)?.toInt() ?: return null
            return if (value in range) StripeCalibration(value) else null
        }
    }
}
