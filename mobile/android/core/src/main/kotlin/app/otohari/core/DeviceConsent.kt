package app.otohari.core

import org.json.JSONObject

/** Only DN can authorize a session. Resolve the QR against the signed-in server before any request. */
class DeviceConsent internal constructor(
    internal val scope: Any, internal val requestId: String, val code: String, val app: String,
    val name: String?, val replaces: Boolean, val atLimit: Boolean
)

suspend fun DroppedNeedle.Session.reviewDevice(qr: String): DeviceConsent? {
    val page = requireNotNull(serverQrAddress) + "/connect/device"
    val code = requireNotNull(ServerQr.approval(qr, page)).substringAfter("#code=")
    val reply = mutate("POST", listOf("auth", "app-connect", "device", "request"), JSONObject().put("user_code", code))
    when (reply.status) {
        403 -> return null // This session cannot review codes. Offer the validated browser link.
        404 -> throw LinkFailure("That code expired or wasn’t found. Request a new code on the other device.")
        429 -> throw LinkFailure("Too many attempts. Wait a moment before scanning again.")
        200 -> Unit
        else -> throw LinkFailure("Couldn’t check the code with DroppedNeedle.")
    }
    val body = reply.json()
    val shown = body.get("user_code") as String
    require(shown.replace("-", "") == code.replace("-", "") && ServerQr.approval("$page#code=$shown", page) != null)
    val requestId = body.get("request_id") as String
    val app = body.get("client_name") as String
    require(requestId.isNotBlank() && app.isNotBlank())
    return DeviceConsent(sessionScope, requestId, shown, app, body.opt("device_name") as? String,
        body.get("replaces_existing") as Boolean, body.get("at_limit") as Boolean)
}

suspend fun DroppedNeedle.Session.decideDevice(request: DeviceConsent, approve: Boolean) {
    require(request.scope === sessionScope && (!approve || !request.atLimit))
    val body = JSONObject().put("user_code", request.code).put("request_id", request.requestId).put("approved", approve)
    when (mutate("POST", listOf("auth", "app-connect", "device", "decision"), body).status) {
        204 -> Unit
        404 -> throw LinkFailure("This code is no longer available.")
        409 -> throw LinkFailure("The registration or device limit changed. Review your devices and scan again.")
        else -> throw LinkFailure("Couldn’t confirm the decision. Check the other device.")
    }
}
