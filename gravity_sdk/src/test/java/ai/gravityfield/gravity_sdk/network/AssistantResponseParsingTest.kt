package ai.gravityfield.gravity_sdk.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantResponseParsingTest {

    private val registration = mapOf(
        "sessionId" to "session-42",
        "accessToken" to "gst_example",
        "tokenType" to "Bearer",
        "resourceId" to "uid-123",
        "expiresAt" to "2026-12-13T10:00:00Z",
    )

    @Test fun validRegistrationIsAccepted() {
        assertEquals(
            GuestSession(sessionId = "session-42", accessToken = "gst_example", resourceId = "uid-123"),
            parseGuestSession(registration, "uid-123"),
        )
        assertEquals("gst_example", parseGuestSession(registration + ("tokenType" to "bearer"), "uid-123")?.accessToken)
    }

    @Test fun registrationBreakingTheContractIsRejected() {
        assertNull(parseGuestSession(registration, "uid-other"))
        assertNull(parseGuestSession(registration + ("tokenType" to "Basic"), "uid-123"))
        assertNull(parseGuestSession(registration + ("accessToken" to " "), "uid-123"))
        assertNull(parseGuestSession(registration - "sessionId", "uid-123"))
        assertNull(parseGuestSession(registration - "tokenType", "uid-123"))
    }

    @Test fun serverCodeIsReadFromKnownShapes() {
        assertEquals("INVALID_GUEST_TOKEN", parseServerCode("""{"code":"INVALID_GUEST_TOKEN"}"""))
        assertEquals("INVALID_CURSOR", parseServerCode("""{"error":{"code":"INVALID_CURSOR"}}"""))
        assertEquals("GUEST_TOKEN_REQUIRED", parseServerCode("""{"error":"GUEST_TOKEN_REQUIRED"}"""))
    }

    @Test fun unknownOrUnsafeServerCodeIsIgnored() {
        assertNull(parseServerCode("Unauthorized"))
        assertNull(parseServerCode(""))
        assertNull(parseServerCode("""{"message":"denied"}"""))
        assertNull(parseServerCode("""{"code":"token gst_example is invalid"}"""))
    }
}
