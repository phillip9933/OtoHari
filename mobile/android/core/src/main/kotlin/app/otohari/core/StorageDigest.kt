package app.otohari.core

import java.security.MessageDigest

internal fun sha256Hex(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).toHexString()
