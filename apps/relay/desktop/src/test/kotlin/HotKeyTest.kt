package com.tamrakar.relay.app

import com.sun.jna.Function
import com.sun.jna.NativeLibrary
import com.sun.jna.ptr.PointerByReference
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals

/** Hands macOS's own event to the handler. Pressing real keys would need a permission. */
class HotKeyTest {
    @Test
    fun theShortcutIsHeardUntilItIsClosed() {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        var presses = 0
        val key = HotKey.register { presses++ }!!
        press()
        assertEquals(1, presses)
        key.close()
        press()
        assertEquals(1, presses)
        HotKey.register { presses++ }!!.use { press() } // can be turned on again
        assertEquals(2, presses)
    }

    private fun press() {
        val lib = NativeLibrary.getInstance("Carbon")
        fun call(name: String, vararg args: Any?) = (lib.getFunction(name) as Function).invokeInt(args)
        val event = PointerByReference()
        assertEquals(0, call("CreateEvent", null, HotKey.KEYBOARD, HotKey.PRESSED, 0.0, 0, event))
        call("SendEventToEventTarget", event.value, HotKey.carbon.GetEventDispatcherTarget())
        lib.getFunction("ReleaseEvent").invokeVoid(arrayOf(event.value))
    }
}
