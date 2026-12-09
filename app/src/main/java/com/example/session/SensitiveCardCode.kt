package com.example.session

/**
 * Encapsulates a card code so its raw value cannot accidentally leak through public properties,
 * `toString()`, exception messages, logs, or diagnostic events.
 */
class SensitiveCardCode private constructor(
    private val rawCode: String
) {
    val masked: String
        get() = if (rawCode.isEmpty()) "" else CardCodeRedactor.mask(rawCode)

    internal fun revealForSubmission(): String = rawCode

    internal fun redactIn(
        text: String,
        cardMasker: (String) -> String = CardCodeRedactor::mask
    ): String = if (rawCode.isEmpty()) text else CardCodeRedactor.redactInText(text, rawCode, cardMasker)

    override fun toString(): String = masked

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SensitiveCardCode) return false
        return rawCode == other.rawCode
    }

    override fun hashCode(): Int = rawCode.hashCode()

    companion object {
        fun from(rawCode: String): SensitiveCardCode {
            val clean = rawCode.trim()
            require(clean.isNotEmpty()) { "Card code must not be blank." }
            return SensitiveCardCode(clean)
        }

        fun empty(): SensitiveCardCode = SensitiveCardCode("")
    }
}
