package np.com.manjultamrakar.relay.app

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.awt.Window

internal object MacTitleBar {
    private const val LEFT_MOUSE_DOWN_MASK = 1L shl 1
    private const val HEIGHT = 28
    private const val WINDOW_BUTTONS_WIDTH = 80
    private const val GLOBAL_BLOCK = 1 shl 28
    private const val BLOCK_SIZE = 32L

    private fun interface Work : Callback {
        fun invoke(context: Pointer?)
    }

    private fun interface EventFilter : Callback {
        fun invoke(block: Pointer, event: Pointer): Pointer?
    }

    @Structure.FieldOrder("x", "y")
    class Location : Structure(), Structure.ByValue {
        @JvmField var x = 0.0
        @JvmField var y = 0.0
    }

    private val system = NativeLibrary.getInstance("System")
    private val objc = NativeLibrary.getInstance("objc")
    private val send = objc.getFunction("objc_msgSend")

    @Volatile
    private var watched: Window? = null
    private val filter = EventFilter { _, event -> if (isDoubleClick(event)) null.also { doubleClicked(event) } else event }
    private val blockDescriptor = Memory(2L * Native.POINTER_SIZE).apply {
        setLong(0, 0)
        setLong(Native.POINTER_SIZE.toLong(), BLOCK_SIZE)
    }
    private val block = Memory(BLOCK_SIZE).apply {
        setPointer(0, system.getGlobalVariableAddress("_NSConcreteGlobalBlock"))
        setInt(8, GLOBAL_BLOCK)
        setInt(12, 0)
        setPointer(16, CallbackReference.getFunctionPointer(filter))
        setPointer(24, blockDescriptor)
    }
    private val watch = Work { type("NSEvent").get("addLocalMonitorForEventsMatchingMask:handler:", LEFT_MOUSE_DOWN_MASK, block) }

    fun handleDoubleClicks(window: Window) {
        val watching = watched != null
        watched = window
        if (!watching) system.getFunction("dispatch_async_f").invokeVoid(arrayOf(system.getGlobalVariableAddress("_dispatch_main_q"), null, watch))
    }

    private fun isDoubleClick(event: Pointer): Boolean {
        val window = watched ?: return false
        if (send.invokeLong(arrayOf(event, selector("clickCount"))) != 2L || !hasHiddenTitleBar(event.get("window"))) return false
        val location = send.invoke(Location::class.java, arrayOf(event, selector("locationInWindow"))) as Location
        return location.x > WINDOW_BUTTONS_WIDTH && location.y >= window.height - HEIGHT
    }

    private fun hasHiddenTitleBar(window: Pointer?) =
        window != null && send.invokeInt(arrayOf(window, selector("titlebarAppearsTransparent"))) and 0xff != 0

    private fun doubleClicked(event: Pointer) {
        val action = when (systemAction()) {
            "None" -> return
            "Minimize" -> "performMiniaturize:"
            else -> "performZoom:"
        }
        send.invokeVoid(arrayOf(event.get("window"), selector(action), null))
    }

    private fun systemAction(): String? {
        val key = type("NSString").get("stringWithUTF8String:", "AppleActionOnDoubleClick")
        return type("NSUserDefaults").get("standardUserDefaults")?.get("stringForKey:", key)?.get("UTF8String")?.getString(0, "UTF-8")
    }

    private fun type(name: String): Pointer = objc.getFunction("objc_getClass").invokePointer(arrayOf(name))

    private fun selector(name: String): Pointer = objc.getFunction("sel_registerName").invokePointer(arrayOf(name))

    private fun Pointer.get(message: String, vararg args: Any?): Pointer? = send.invokePointer(arrayOf(this, selector(message), *args))
}
