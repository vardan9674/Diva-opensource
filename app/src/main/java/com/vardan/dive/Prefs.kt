package com.vardan.dive

import android.content.Context
import android.content.SharedPreferences

/** Settings. Plain private prefs: sideloaded, single-user build. */
object Prefs {
    private lateinit var sp: SharedPreferences

    const val DEFAULT_BLOCKLIST =
        "bank, chase, wellsfargo, bofa, bankofamerica, capitalone, citi, amex, americanexpress, " +
            "discover, usaa, robinhood, paypal, venmo, cashapp, squareup.cash, zelle, wallet, spay, " +
            "samsungpay, coinbase, fidelity, schwab, vanguard, etrade, webull, sofi, chime, " +
            "password, 1password, bitwarden, lastpass, keepass, dashlane, authenticator, authy, okta"

    fun init(c: Context) {
        if (!::sp.isInitialized) sp = c.applicationContext.getSharedPreferences("dive", Context.MODE_PRIVATE)
    }

    private fun s(k: String, d: String) = sp.getString(k, d) ?: d
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()

    var provider: String
        get() = s("provider", "claude")
        set(v) = put("provider", v)

    var claudeKey: String
        get() = s("claudeKey", "")
        set(v) = put("claudeKey", v.trim())

    var claudeModel: String
        get() = s("claudeModel", "claude-sonnet-5-5")
        set(v) = put("claudeModel", v.trim())

    var geminiKey: String
        get() = s("geminiKey", "")
        set(v) = put("geminiKey", v.trim())

    var geminiModel: String
        get() = s("geminiModel", "gemini-3.8-flash")
        set(v) = put("geminiModel", v.trim())

    var blocklist: String
        get() = s("blocklist", DEFAULT_BLOCKLIST)
        set(v) = put("blocklist", v)

    var speak: Boolean
        get() = sp.getBoolean("speak", true)
        set(v) = sp.edit().putBoolean("speak", v).apply()

    var autoListen: Boolean
        get() = sp.getBoolean("autoListen", false)
        set(v) = sp.edit().putBoolean("autoListen", v).apply()
}
