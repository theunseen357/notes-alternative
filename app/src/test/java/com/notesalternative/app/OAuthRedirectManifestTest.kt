package com.notesalternative.app

import com.notesalternative.app.net.GoogleDriveAuthManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OAuthRedirectManifestTest {

    @Test
    fun extractRawQueryFromRedirect_handlesHierarchicalAndOpaqueUris() {
        val hierarchical = GoogleDriveAuthManager.extractRawQueryFromRedirect(
            encodedQuery = "state=st-1&code=4%2F0Abc",
            encodedSchemeSpecificPart = "/oauth2redirect?state=st-1&code=4%2F0Abc",
        )
        val parsedH = GoogleDriveAuthManager.parseOAuthQueryString(hierarchical)
        assertEquals("4/0Abc", parsedH.code)
        assertEquals("st-1", parsedH.state)

        // Opaque fallback when encodedQuery is null (scheme:/path?query)
        val opaque = GoogleDriveAuthManager.extractRawQueryFromRedirect(
            encodedQuery = null,
            encodedSchemeSpecificPart = "/oauth2redirect?state=st-2&code=4%2F0Xyz",
        )
        val parsedO = GoogleDriveAuthManager.parseOAuthQueryString(opaque)
        assertEquals("4/0Xyz", parsedO.code)
        assertEquals("st-2", parsedO.state)
    }

    @Test
    fun androidManifest_oauthIntentFilterHasSchemeOnlyWithoutConflictingHost() {
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.exists() }
            ?: error("AndroidManifest.xml not found")
        val xml = manifest.readText()
        assertTrue(
            "Manifest must declare scheme-only OAuth data filter for single-slash custom URI redirect",
            xml.contains("""<data android:scheme="${'$'}{applicationId}" />"""),
        )
        assertFalse(
            "Manifest must NOT combine android:host=\"oauth2redirect\" which breaks scheme:/oauth2redirect (null host)",
            xml.contains("""android:host="oauth2redirect""""),
        )
    }
}
