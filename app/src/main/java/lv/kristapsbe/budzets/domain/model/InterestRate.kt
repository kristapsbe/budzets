package lv.kristapsbe.budzets.domain.model

import java.math.BigDecimal

/**
 * The yearly interest charged on debt (Q67), in basis points: 1250 is 12.5% a year. [OFF] charges
 * nothing, and is where a new install starts.
 */
@JvmInline
value class InterestRate(val basisPoints: Int) {
    init {
        require(basisPoints in 0..MAX_BASIS_POINTS) { "interest rate out of range: $basisPoints" }
    }

    val isOff: Boolean get() = basisPoints == 0

    /** The rate in percent, e.g. 12.5, without trailing zeros. */
    val percent: BigDecimal get() = BigDecimal.valueOf(basisPoints.toLong(), 2).stripTrailingZeros()

    companion object {
        /** 100% a year. */
        const val MAX_BASIS_POINTS = 10_000
        val OFF = InterestRate(0)

        private val PATTERN = Regex("""(\d{1,3})(?:[.,](\d{0,2}))?""")

        /**
         * A percentage a year as typed: "12", "12.5" or "12,5", at most two decimals and at most
         * 100. Blank means [OFF]. Null when it isn't one of those.
         */
        fun parse(text: String): InterestRate? {
            val trimmed = text.trim().removeSuffix("%").trim()
            if (trimmed.isEmpty()) return OFF
            val match = PATTERN.matchEntire(trimmed) ?: return null
            val whole = match.groupValues[1].toInt()
            val fraction = match.groupValues[2].padEnd(2, '0').toInt()
            val basisPoints = whole * 100 + fraction
            return if (basisPoints <= MAX_BASIS_POINTS) InterestRate(basisPoints) else null
        }
    }
}
