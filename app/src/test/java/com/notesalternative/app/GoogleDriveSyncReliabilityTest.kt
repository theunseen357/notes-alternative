package com.notesalternative.app

import com.notesalternative.app.net.GoogleDriveApiClient
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDriveSyncReliabilityTest {

    @Test
    fun buildFindChildUrl_ordersDeterministicallyByCreatedTimeAsc() {
        val folderUrl = GoogleDriveApiClient.buildFindChildUrl(
            parentId = "root",
            name = "Notes Alternative",
            onlyFolder = true,
        )
        assertTrue(
            "Drive folder lookup must include orderBy=createdTime asc to pick canonical folder",
            folderUrl.contains("orderBy=createdTime+asc") || folderUrl.contains("orderBy=createdTime%20asc"),
        )
        assertTrue(folderUrl.contains("trashed+%3D+false") || folderUrl.contains("trashed"))
        assertTrue(folderUrl.contains("application%2Fvnd.google-apps.folder"))

        val fileUrl = GoogleDriveApiClient.buildFindChildUrl(
            parentId = "folder_123",
            name = "Lecture's Notes.pdf",
            onlyFolder = false,
        )
        assertTrue(fileUrl.contains("orderBy=createdTime+asc") || fileUrl.contains("orderBy=createdTime%20asc"))
        assertTrue(
            "Single quotes in filenames must be escaped for Drive query syntax",
            GoogleDriveApiClient.escapeDriveQueryLiteral("Lecture's Notes.pdf") == "Lecture\\'s Notes.pdf",
        )
    }

    @Test
    fun multipartThreshold_staysSafelyBelowGoogleDrive5MbLimit() {
        assertTrue(GoogleDriveApiClient.MULTIPART_MAX_BYTES <= 4 * 1024 * 1024)
        assertTrue(GoogleDriveApiClient.MULTIPART_MAX_BYTES >= 512 * 1024)
    }
}
