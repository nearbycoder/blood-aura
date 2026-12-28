package com.bloodaura.app

import android.app.Application
import com.bloodaura.app.R.xml
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupRulesTest {
    private val excluded = setOf(
        "sharedpref/blood_aura_openai_auth.xml",
        "file/captures",
        "file/neutts",
        "file/workspace_snapshots.json",
        "file/workspace_snapshots.json.tmp",
    )

    private fun exclusions(resource: Int): Map<String, Set<String>> {
        val paths = mutableMapOf<String, MutableSet<String>>()
        RuntimeEnvironment.getApplication().resources.getXml(resource).use { parser ->
            var section = ""
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                if (parser.name == "exclude") {
                    val domain = parser.getAttributeValue(null, "domain")
                    val path = parser.getAttributeValue(null, "path")
                    paths.getOrPut(section) { mutableSetOf() } += "$domain/$path"
                } else {
                    section = parser.name
                }
            }
        }
        return paths
    }

    @Test
    fun sensitiveFilesAreExcludedFromLegacyBackupCloudBackupAndDeviceTransfer() {
        assertEquals(mapOf("full-backup-content" to excluded), exclusions(xml.backup_rules))
        assertEquals(
            mapOf("cloud-backup" to excluded, "device-transfer" to excluded),
            exclusions(xml.data_extraction_rules),
        )
    }
}
