package com.notesalternative.app

import com.notesalternative.app.data.BackupSettingsCodec
import com.notesalternative.app.data.BackupSettingsCodec.PrefValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSettingsCodecTest {

    @Test
    fun roundTripPreservesAllPreferenceTypesAndEscapedStrings() {
        val original: Map<String, Map<String, PrefValue>> = linkedMapOf(
            BackupSettingsCodec.STORE_UI to linkedMapOf(
                "ui_scale_mode" to PrefValue.StringVal("large"),
                "multi_finger_tap_undo_enabled" to PrefValue.BoolVal(true),
                "split_screen_divider_ratio" to PrefValue.FloatVal(0.375f),
            ),
            BackupSettingsCodec.STORE_EDITOR to linkedMapOf(
                "toolbar_config" to PrefValue.StringVal("v3|p1:2:0.5:-16777216:0;p2:5:6.0:-1:0\n\"quoted\"\\slash"),
                "auto_shape_hold_ms" to PrefValue.IntVal(550),
                "side_rail_on_right" to PrefValue.BoolVal(false),
                "last_ts" to PrefValue.LongVal(1798364002910L),
                "tags" to PrefValue.StringSetVal(setOf("alpha", "beta\"2", "gamma")),
            ),
            BackupSettingsCodec.STORE_PAGE_OVERVIEW to linkedMapOf(
                "grid_span" to PrefValue.IntVal(3),
            ),
            BackupSettingsCodec.STORE_STORAGE to linkedMapOf(
                "auto_export_pdf_on_save" to PrefValue.BoolVal(true),
                "upload_zip_backup_to_drive" to PrefValue.BoolVal(true),
            ),
        )

        val json = BackupSettingsCodec.serialize(original)
        val decoded = BackupSettingsCodec.deserialize(json)

        assertEquals(original.keys, decoded.keys)
        assertEquals(
            PrefValue.StringVal("v3|p1:2:0.5:-16777216:0;p2:5:6.0:-1:0\n\"quoted\"\\slash"),
            decoded[BackupSettingsCodec.STORE_EDITOR]?.get("toolbar_config"),
        )
        assertEquals(
            PrefValue.IntVal(550),
            decoded[BackupSettingsCodec.STORE_EDITOR]?.get("auto_shape_hold_ms"),
        )
        assertEquals(
            PrefValue.LongVal(1798364002910L),
            decoded[BackupSettingsCodec.STORE_EDITOR]?.get("last_ts"),
        )
        assertEquals(
            PrefValue.FloatVal(0.375f),
            decoded[BackupSettingsCodec.STORE_UI]?.get("split_screen_divider_ratio"),
        )
        assertEquals(
            PrefValue.BoolVal(true),
            decoded[BackupSettingsCodec.STORE_STORAGE]?.get("upload_zip_backup_to_drive"),
        )
        assertEquals(
            PrefValue.StringSetVal(setOf("alpha", "beta\"2", "gamma")),
            decoded[BackupSettingsCodec.STORE_EDITOR]?.get("tags"),
        )
    }

    @Test
    fun deserializeHandlesMalformedOrEmptyJsonSafely() {
        assertTrue(BackupSettingsCodec.deserialize("").isEmpty())
        assertTrue(BackupSettingsCodec.deserialize("{}").isEmpty())
        assertTrue(BackupSettingsCodec.deserialize("not json at all").isEmpty())
    }

    @Test
    fun applicationIdAndOauthRedirectUseTrademarkFreePackageId() {
        assertEquals("com.notesalternative.app", com.notesalternative.app.net.GoogleDriveAuthManager.APP_PACKAGE)
        assertEquals(
            "com.notesalternative.app:/oauth2redirect",
            com.notesalternative.app.net.GoogleDriveAuthManager.ANDROID_REDIRECT_URI,
        )
    }
}
