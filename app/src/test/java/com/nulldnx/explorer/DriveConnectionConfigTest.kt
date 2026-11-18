package com.nulldnx.explorer

import com.nulldnx.explorer.model.DriveConnectionConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class DriveConnectionConfigTest {

    @Test
    fun testSerializationAndDeserialization() {
        val original = DriveConnectionConfig(
            id = "drive-12345",
            accountEmail = "user@example.com",
            accessToken = "ya29.sample_oauth_token_xyz",
            refreshToken = "refresh_token_abc",
            name = "Mi Drive Personal"
        )

        val jsonString = original.toJson()
        val parsed = DriveConnectionConfig.fromJson(jsonString)

        assertEquals(original.id, parsed.id)
        assertEquals(original.accountEmail, parsed.accountEmail)
        assertEquals(original.accessToken, parsed.accessToken)
        assertEquals(original.refreshToken, parsed.refreshToken)
        assertEquals(original.name, parsed.name)
    }

    @Test
    fun testEmptyOrMissingFields() {
        val original = DriveConnectionConfig(
            id = "drive-default",
            accountEmail = "test@gmail.com",
            accessToken = "token_only"
        )

        val jsonString = original.toJson()
        val parsed = DriveConnectionConfig.fromJson(jsonString)

        assertEquals("drive-default", parsed.id)
        assertEquals("test@gmail.com", parsed.accountEmail)
        assertEquals("token_only", parsed.accessToken)
        assertEquals("", parsed.refreshToken)
        assertEquals("", parsed.name)
    }
}
