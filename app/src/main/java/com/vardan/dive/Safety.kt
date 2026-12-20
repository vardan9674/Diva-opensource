package com.vardan.dive

/**
 * Two guards:
 *  1. Protected apps (banking, trading, payments, passwords): the agent never acts in them.
 *  2. Risky taps (send, pay, delete...): the agent asks you first.
 */
object Safety {
    private val risky = Regex(
        "\\b(send|pay|payment|buy|purchase|place order|order now|checkout|check out|delete|remove|" +
            "erase|confirm|transfer|post|publish|submit|book|reserve|subscribe|uninstall|reset|sign out|log ?out)\\b",
        RegexOption.IGNORE_CASE
    )

    private fun keywords(): List<String> =
        Prefs.blocklist.split(',', '\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    /** True if this package (or its app label) matches the blocklist. */
    fun isProtected(pkg: String, label: String = ""): Boolean {
        if (pkg.isBlank()) return false
        val p = pkg.lowercase()
        val l = label.lowercase().replace(" ", "")
        return keywords().any { k -> p.contains(k) || (l.isNotEmpty() && l.contains(k.replace(" ", ""))) }
    }

    fun isRisky(label: String): Boolean = label.isNotBlank() && risky.containsMatchIn(label)
}
