package android.util

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

class AtomicFile(val baseFile: File) {
    private val next = File(baseFile.path + ".new")
    fun openRead(): FileInputStream = baseFile.inputStream()
    fun startWrite(): FileOutputStream = next.outputStream()
    fun finishWrite(stream: FileOutputStream) {
        stream.close()
        if (!next.renameTo(baseFile)) throw IOException("test atomic rename failed")
    }
    fun failWrite(stream: FileOutputStream) {
        stream.close()
        next.delete()
    }
    fun delete() {
        baseFile.delete()
        next.delete()
    }
}
