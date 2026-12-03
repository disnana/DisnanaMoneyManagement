package expo.modules.manefinance

import com.disnana.manechan.nativeapp.NativeCoreBridge
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class ManeFinanceModule : Module() {
    private val handles = mutableSetOf<Long>()
    private var alive = true

    override fun definition() = ModuleDefinition {
        Name("ManeFinance")

        AsyncFunction("open") { packet: ByteArray ->
            require(packet.size <= 32 * 1024 * 1024)
            val handle = NativeCoreBridge.buildNative(packet)
            synchronized(handles) {
                if (!alive) {
                    NativeCoreBridge.releaseNative(handle)
                    error("The finance runtime was closed")
                }
                handles.add(handle)
            }
            handle.toString()
        }

        AsyncFunction("search") { handle: String, query: String, type: Int, from: String, through: String,
                                  offset: Int, limit: Int ->
            NativeCoreBridge.searchNative(owned(handle), query, type, from, through, offset, limit)
        }

        AsyncFunction("cashFlow") { handle: String, from: String, through: String ->
            NativeCoreBridge.cashFlowNative(owned(handle), from, through).map { it.toString() }
        }

        AsyncFunction("close") { handle: String ->
            val id = handle.toLong()
            if (synchronized(handles) { handles.remove(id) }) NativeCoreBridge.releaseNative(id)
        }

        OnDestroy {
            val pending = synchronized(handles) {
                alive = false
                handles.toList().also { handles.clear() }
            }
            pending.forEach(NativeCoreBridge::releaseNative)
        }
    }

    private fun owned(handle: String): Long = handle.toLong().also { id ->
        check(synchronized(handles) { id in handles }) { "The finance index was closed" }
    }
}
