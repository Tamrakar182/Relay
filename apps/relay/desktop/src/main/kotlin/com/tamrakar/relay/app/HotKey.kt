package com.tamrakar.relay.app

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.PointerByReference

/**
 * Control-Option-V anywhere on a Mac. Java can't do this. The system reports
 * only this combination, so unlike reading the keyboard it needs no permission.
 */
internal object HotKey {
    @Structure.FieldOrder("signature", "id")
    open class KeyId : Structure() {
        @JvmField var signature = 0x524C4159 // RLAY
        @JvmField var id = 1

        class ByValue : KeyId(), Structure.ByValue
    }

    fun interface Handler : Callback {
        fun invoke(next: Pointer?, event: Pointer?, data: Pointer?): Int
    }

    @Suppress("FunctionName")
    interface Carbon : Library {
        fun GetEventDispatcherTarget(): Pointer
        fun InstallEventHandler(target: Pointer, handler: Handler, count: NativeLong, types: Pointer, data: Pointer?, out: PointerByReference): Int
        fun RemoveEventHandler(handler: Pointer): Int
        fun RegisterEventHotKey(key: Int, modifiers: Int, id: KeyId.ByValue, target: Pointer, options: Int, out: PointerByReference): Int
        fun UnregisterEventHotKey(key: Pointer): Int
    }

    const val KEYBOARD = 0x6B657962 // 'keyb'
    const val PRESSED = 5
    private const val V = 9
    private const val CONTROL = 0x1000
    private const val OPTION = 0x800
    val carbon: Carbon by lazy { Native.load("Carbon", Carbon::class.java) }

    /** Calls [pressed] until the result is closed. Null if the system refuses. */
    fun register(pressed: () -> Unit): AutoCloseable? {
        val target = carbon.GetEventDispatcherTarget()
        // Kept by the result below, or Java would free it while macOS uses it.
        val handler = Handler { _, _, _ -> pressed(); 0 }
        val types = Memory(8).apply { setInt(0, KEYBOARD); setInt(4, PRESSED) }
        val installed = PointerByReference()
        if (carbon.InstallEventHandler(target, handler, NativeLong(1), types, null, installed) != 0) return null
        val key = PointerByReference()
        if (carbon.RegisterEventHotKey(V, CONTROL or OPTION, KeyId.ByValue(), target, 0, key) != 0) {
            carbon.RemoveEventHandler(installed.value)
            return null
        }
        return object : AutoCloseable {
            private val keep = handler
            override fun close() {
                carbon.UnregisterEventHotKey(key.value)
                carbon.RemoveEventHandler(installed.value)
                java.lang.ref.Reference.reachabilityFence(keep)
            }
        }
    }
}
