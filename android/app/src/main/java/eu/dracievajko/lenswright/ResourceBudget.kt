package eu.dracievajko.lenswright

data class BudgetDecision(
    val ok: Boolean,
    val neededMb: Long,
    val freeMb: Long,
    val reserveMb: Long,
    val reason: String,
)

/**
 * Pure memory arithmetic shared by every engine gate. Keeps a reserve so a
 * load that "just fits" does not push the whole process into LMKD.
 */
object ResourceBudget {
    const val DEFAULT_RESERVE_MB = 256L

    /** Weights plus a conservative runtime copy/workspace allowance. */
    fun estimateModelMb(weightsMb: Long, overheadFactor: Double = 1.6): Long {
        if (weightsMb <= 0) return 0
        return (weightsMb * overheadFactor).toLong()
    }

    fun decide(
        neededMb: Long,
        freeMb: Long,
        reserveMb: Long = DEFAULT_RESERVE_MB,
    ): BudgetDecision {
        if (freeMb == Long.MAX_VALUE) {
            return BudgetDecision(true, neededMb, freeMb, reserveMb, "")
        }
        val required = neededMb + reserveMb
        val ok = required <= freeMb
        return BudgetDecision(
            ok = ok,
            neededMb = neededMb,
            freeMb = freeMb,
            reserveMb = reserveMb,
            reason = if (ok) "" else
                "low memory: ${freeMb} MB available, need ${neededMb} MB + " +
                "${reserveMb} MB reserve. Close other apps or use a smaller model.",
        )
    }
}
