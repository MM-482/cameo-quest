package dev.pov.tv

import android.app.Activity
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Environment
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * Cameo's own picker on a TV without Android's document picker: it walks the TV's storage in the kit's Library
 * shape and hands back Android documents that the existing import, NZB, subtitle and save code reads unchanged.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvFileBrowserTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)
    private lateinit var activity: Activity
    private lateinit var movies: File

    @Before fun storage() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        Robolectric.buildContentProvider(CameoStorageProvider::class.java).create(ProviderInfo().apply {
            authority = CameoStorageProvider.AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        })
        val storage = Environment.getExternalStorageDirectory()
        movies = File(storage, Environment.DIRECTORY_MOVIES).apply { mkdirs() }
        File(movies, "Show").mkdirs()
        File(movies, "Show/Episode 1.mkv").writeText("video")
        File(movies, "Film.mp4").writeText("video")
        File(movies, "notes.txt").writeText("text")
        File(storage, Environment.DIRECTORY_DOWNLOADS).mkdirs()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun screen(): ViewGroup = requireNotNull(ShadowDialog.getLatestDialog().window).decorView as ViewGroup
    private fun tagged(tag: String): View = requireNotNull(screen().findViewWithTag<View>(tag)) { "No $tag" }

    @Test fun `videos are chosen from the TV's own storage and read back as Android documents`() {
        var chosen = emptyList<Uri>()
        CameoTvFileBrowser(activity, ThemeSpec.CAMEO_GLASS, CameoTvFileBrowser.Mode.VIDEOS, "Open Video Files",
            accepts = CameoTvFileBrowser::isVideo) { chosen = it }.show()
        idle()
        assertTrue(tagged("${CameoTvFileBrowser.TAG}:place:Movies").performClick())
        idle()
        assertNotNull(screen().findViewWithTag<View>("${CameoTvFileBrowser.TAG}:row:Show"))
        assertNull("Only videos are offered", screen().findViewWithTag<View>("${CameoTvFileBrowser.TAG}:row:notes.txt"))
        export("kit-file-browser.png")
        assertTrue(tagged("${CameoTvFileBrowser.TAG}:row:Film.mp4").performClick())
        idle()
        val uri = chosen.single()
        assertEquals(CameoStorageProvider.AUTHORITY, uri.authority)
        assertTrue(DocumentsContract.isDocumentUri(activity, uri))
        val name = activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null as android.os.Bundle?, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        assertEquals("Film.mp4", name)
        assertEquals("video", activity.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() })
    }

    @Test fun `a folder comes back as a document tree the folder import walks`() {
        var chosen = emptyList<Uri>()
        CameoTvFileBrowser(activity, ThemeSpec.CAMEO_GLASS, CameoTvFileBrowser.Mode.FOLDER, "Import a Folder") { chosen = it }.show()
        idle()
        assertTrue(tagged("${CameoTvFileBrowser.TAG}:place:Movies").performClick())
        idle()
        assertTrue(tagged("${CameoTvFileBrowser.TAG}:row:Add This Folder").performClick())
        val tree = chosen.single()
        assertTrue(DocumentsContract.isTreeUri(tree))
        val found = CameoMediaImporter.videos(activity, tree).map { it.second }.sorted()
        assertEquals(listOf("Episode 1.mkv", "Film.mp4"), found)
    }

    @Test fun `Back climbs a folder, and a save makes a new empty document there`() {
        var chosen = emptyList<Uri>()
        CameoTvFileBrowser(activity, ThemeSpec.CAMEO_GLASS, CameoTvFileBrowser.Mode.SAVE, "Save", saveName = "Film.mp4") { chosen = it }.show()
        idle()
        assertTrue(tagged("${CameoTvFileBrowser.TAG}:place:Movies").performClick())
        idle()
        assertTrue(tagged("${CameoTvFileBrowser.TAG}:row:Show").performClick())
        idle()
        assertEquals("Show", (tagged("${CameoTvFileBrowser.TAG}:header") as android.widget.TextView).text.toString())
        assertTrue(tagged("${CameoTvFileBrowser.TAG}:row:Save Here").performClick())
        val saved = chosen.single()
        assertTrue(DocumentsContract.isDocumentUri(activity, saved))
        assertTrue(File(movies, "Show/Film.mp4").isFile)
        activity.contentResolver.openOutputStream(saved, "w")?.use { it.write("done".toByteArray()) }
        assertEquals("done", File(movies, "Show/Film.mp4").readText())
    }

    @Test fun `nothing outside the TV's storage can be opened through Cameo's documents`() {
        val outside = File(activity.filesDir, "private.txt").apply { writeText("secret") }
        val uri = DocumentsContract.buildDocumentUri(CameoStorageProvider.AUTHORITY, CameoStorageProvider.documentId(outside))
        assertThrows(Exception::class.java) { activity.contentResolver.openInputStream(uri)?.close() }
        val sneaky = DocumentsContract.buildDocumentUri(CameoStorageProvider.AUTHORITY,
            CameoStorageProvider.documentId(File(movies, "../../../../" + outside.absolutePath.trimStart('/'))))
        assertThrows(Exception::class.java) { activity.contentResolver.openInputStream(sneaky)?.close() }
    }

    private fun export(name: String) {
        val folder = out ?: return
        check(folder.mkdirs() || folder.isDirectory)
        val root = screen()
        repeat(2) {
            root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1920, 1080)
            idle()
        }
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        File(folder, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
