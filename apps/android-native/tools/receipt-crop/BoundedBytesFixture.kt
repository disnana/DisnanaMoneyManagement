package com.disnana.manechan.nativeapp.receipt

fun main() {
    val exact = BoundedReceiptBytes(4)
    exact.write(byteArrayOf(1, 2, 3, 4), 0, 4)
    check(!exact.exceeded && exact.toByteArray().contentEquals(byteArrayOf(1, 2, 3, 4)))
    exact.write(5)
    check(exact.exceeded && exact.toByteArray().size == 4)
    val remaining = BoundedReceiptBytes(1)
    remaining.write(1)
    remaining.write(byteArrayOf(2, 3), 0, 2)
    check(remaining.exceeded && remaining.toByteArray().contentEquals(byteArrayOf(1)))
    val uneven = BoundedReceiptBytes(100_000)
    val array = ByteArray(100_000) { (it % 251).toByte() }
    uneven.write(array, 0, 65_537)
    uneven.write(array, 65_537, 34_463)
    check(!uneven.exceeded && uneven.toByteArray().contentEquals(array))
    check(runCatching { uneven.write(array, Int.MAX_VALUE, 1) }.isFailure)
    println("PASS bounded receipt encoding keeps at most the byte budget including abort and exact cap")
}
