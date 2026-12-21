package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class RequestStatusTest {
    @Test fun statusCuesUseWireValuesAndPreserveRequestLabels() {
        val groups = listOf(
            StatusTone.Success to listOf("imported", "completed", "fulfilled"),
            StatusTone.Error to listOf("failed", "rejected"),
            StatusTone.Warning to listOf("incomplete", "partial", "awaiting_approval", "awaiting_review",
                "held_for_review", "request_quota_full", "storage_full", "no_download_source", "retrying"),
            StatusTone.Info to listOf("processing", "importing", "downloading", "watching"),
            null to listOf("searching", "stopped", "cancelled", "cancelling", "pending", "queued", "waiting_to_start")
        )
        groups.forEach { (tone, keys) ->
            keys.forEach { key ->
                val state = RequestStatus.resolve(key, "", "")
                assertEquals(key, state.key)
                assertEquals(key, tone, state.tone)
                assertNotEquals(key, "Status unavailable", state.label)
            }
        }
        assertEquals("Declined", RequestStatus.resolve("rejected", "", "").label)
    }

    @Test fun staleTasksCannotOverrideApprovalOrCompletionAndMissingStatusIsNeutral() {
        assertEquals("Waiting for release selection", RequestStatus.resolve("pending", "awaiting_review", "").label)
        assertEquals(RequestStatus.Downloading, RequestStatus.resolve("queued", "downloading", ""))
        assertEquals("Waiting for storage space", RequestStatus.resolve("pending", "", "storage_full").label)
        assertEquals(RequestStatus.AwaitingApproval, RequestStatus.resolve("awaiting_approval", "downloading", ""))
        assertEquals(RequestStatus.Imported, RequestStatus.resolve("imported", "downloading", "storage_full"))
        assertEquals("Status unavailable", RequestStatus.resolve("new_value", "downloading", "").label)
        assertNull(RequestStatus.resolve("new_value", "downloading", "").tone)
    }
}
