package com.disnana.manechan.nativeapp

/** Keep this class name aligned with the JNI exports shared with the Android native app. */
internal object NativeCoreBridge {
    init {
        System.loadLibrary("mane_finance")
    }

    @JvmStatic external fun buildNative(packet: ByteArray): Long
    @JvmStatic external fun releaseNative(handle: Long)
    @JvmStatic external fun cashFlowNative(handle: Long, from: String, through: String): LongArray
    @JvmStatic external fun searchNative(
        handle: Long, query: String, type: Int, from: String, through: String, offset: Int, limit: Int,
    ): IntArray
}
