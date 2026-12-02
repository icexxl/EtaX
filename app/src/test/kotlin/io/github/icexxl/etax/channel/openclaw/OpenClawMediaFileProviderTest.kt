package io.github.icexxl.etax.channel.openclaw

import androidx.core.content.FileProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** 防止上游更新 eta_file_paths.xml 时误删 openclaw_media 缓存目录声明，导致附件无法交给外部应用打开。 */
@RunWith(RobolectricTestRunner::class)
class OpenClawMediaFileProviderTest {

    @Test
    fun `openclaw_media cache files resolve to FileProvider content uri`() {
        val app = RuntimeEnvironment.getApplication()
        val mediaDir = File(app.cacheDir, "openclaw_media").apply { mkdirs() }
        val pdf = File(mediaDir, "sample.pdf").apply { writeText("%PDF-1.4") }

        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", pdf)

        assertEquals("content", uri.scheme)
        assertEquals("${app.packageName}.fileprovider", uri.authority)
        assertTrue(uri.toString().endsWith("/openclaw_media/sample.pdf"))
    }
}
