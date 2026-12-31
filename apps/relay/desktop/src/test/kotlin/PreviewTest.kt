package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PreviewTest {
    private val dir = createTempDirectory("relay-preview-test").toFile()

    private fun picture(name: String) = File(dir, name).apply { parentFile.mkdirs(); ImageIO.write(BufferedImage(1600, 800, BufferedImage.TYPE_INT_RGB), extension, this) }

    @Test
    fun picturesAreMadeSmaller() = runBlocking {
        val shown = assertNotNull(previewOf(picture("wide.png").asLocalSources().single(), 200, quickLook = false))
        assertEquals(200 to 100, shown.width to shown.height)
    }

    @Test
    fun quickLookDrawsWhatTheAppCannot() = runBlocking {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        val photo = picture("Trip/day 1/wide.jpg")
        val heic = File(photo.parentFile, "wide é.heic")
        ProcessBuilder("/usr/bin/sips", "-s", "format", "heic", photo.path, "--out", heic.path).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor()
        val chosen = File(dir, "Trip").asLocalSources().single { it.path == "Trip/day 1/wide é.heic" }
        assertEquals(heic.canonicalPath, (chosen as OnDisk).file.canonicalPath)
        val shown = assertNotNull(previewOf(chosen, 200, quickLook = true))
        assertEquals(200 to 100, shown.width to shown.height)
    }
}
