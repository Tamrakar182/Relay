package np.com.manjultamrakar.relay.nativenet

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class VectorsTest {
    @Test
    fun deviceIdMatchesSharedVector() {
        val text = File("../../protocol/vectors.json").readText()
        fun value(key: String) = Regex("\"$key\": \"([^\"]+)\"").find(text)!!.groupValues[1]
        NativeIdentity(value("seed").hexToByteArray()).use { assertEquals(value("deviceId"), it.deviceId) }
    }
}
