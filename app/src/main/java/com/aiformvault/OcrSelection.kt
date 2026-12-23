package com.aiformvault

/** OCR pass-selection policy, kept independent of Android so its decisions can be regression-tested. */
object OcrSelection {
    private const val MIN_DENSE_TEXT = 150

    fun goodEnough(text: String): Boolean {
        if (text.isBlank()) return false
        val (_, facts) = extract(text)
        val found = facts.mapTo(mutableSetOf()) { it.key }
        val aadhaarFound = Regex("""(?<!\d)(\d{4})\s?(\d{4})\s?(\d{4})(?!\d)""")
            .findAll(text).any { verhoeffValid(it.groupValues.drop(1).joinToString("")) }
        val panFound = Regex("""\b[A-Z]{5}[0-9]{4}[A-Z]\b""").containsMatchIn(text.uppercase())
        val hasStrongIdentifier = aadhaarFound || panFound || facts.any {
            it.key in setOf(FactKey.VOTER_ID, FactKey.DL_NUMBER, FactKey.VEHICLE_REG, FactKey.PASSPORT, FactKey.IFSC)
        }
        if (hasStrongIdentifier && (FactKey.NAME in found || FactKey.DOB in found || FactKey.ACCOUNT_NO in found)) return true
        return text.count(Char::isLetterOrDigit) >= MIN_DENSE_TEXT
    }

    fun best(passes: List<Pass>): Pass? = passes.maxWithOrNull(
        compareBy<Pass> { score(it.text) }
            .thenBy { it.alphaNumCount }
    )

    data class Pass(val variant: String, val text: String) {
        val alphaNumCount get() = text.count(Char::isLetterOrDigit)
    }

    private fun score(text: String): Int {
        val facts = extract(text).second.mapTo(mutableSetOf()) { it.key }
        val structural = facts.count {
            it in setOf(FactKey.AADHAAR, FactKey.PAN, FactKey.VOTER_ID, FactKey.DL_NUMBER,
                FactKey.VEHICLE_REG, FactKey.PASSPORT, FactKey.IFSC)
        }
        val contextual = facts.count { it in setOf(FactKey.NAME, FactKey.DOB, FactKey.ACCOUNT_NO) }
        return structural * 200 + contextual * 50 + text.count(Char::isLetterOrDigit)
    }
}

data class OcrPass(
    val variant: String,
    val text: String,
    val alphaNumCount: Int = text.count(Char::isLetterOrDigit),
)
