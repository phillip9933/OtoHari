package app.otohari.core

/** A missing flag can mean an older server. An explicit false does not identify the cause. */
data class CodeSignInCheck(val phone: Boolean?, val tv: Boolean?) {
    private fun label(value: Boolean?) = when (value) {
        true -> "Available"
        false -> "Off"
        null -> "Not reported"
    }
    val phoneStatus get() = "Phone (otohari) · " + label(phone)
    val tvStatus get() = "TV (otohari-tv) · " + label(tv)
    fun guidance(television: Boolean): String = when {
        (if (television) tv else phone) == true -> "This device can request a code. Go back and select Continue."
        phone == true || tv == true -> {
            val id = if (television) "otohari-tv" else "otohari"
            "In DN, check that $id is registered as a Device session with Sign in with a code enabled."
        }
        phone == null && tv == null -> "This server doesn’t report code support. Check the DN version and app registrations."
        else -> "Check Device session and Sign in with a code for each app in DN. Under Security, check the public HTTPS address. If there’s a proxy, make sure it forwards the host and HTTPS scheme and DN trusts its address."
    }
}
