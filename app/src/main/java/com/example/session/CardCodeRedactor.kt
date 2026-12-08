package com.example.session

/**
 * Pure, framework-free redactor for card codes inside the session & diagnostics layer.
 */
object CardCodeRedactor {

    fun mask(rawCode: String): String {
        val clean = rawCode.trim()
        return when {
            clean.isEmpty() -> ""
            clean.length <= 2 -> "•".repeat(clean.length)
            clean.length in 3..5 -> "${clean.first()}${"•".repeat(clean.length - 2)}${clean.last()}"
            else -> "${clean.take(4)}••${clean.takeLast(2)}"
        }
    }

    internal fun redactInText(
        text: String,
        rawCodeToRedact: String?,
        cardMasker: (String) -> String = ::mask
    ): String {
        val target = rawCodeToRedact?.trim().orEmpty()
        if (target.isEmpty() || text.isEmpty()) return text
        val masked = cardMasker(target).ifBlank { "•".repeat(target.length.coerceAtLeast(1)) }
        return text.replace(target, masked, ignoreCase = true)
    }
}
