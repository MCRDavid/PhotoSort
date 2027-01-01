package uk.daviduk.photosort.core

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportTest {
    private class Message {
        val out = ByteArrayOutputStream()
        private fun varint(v: Long) { var x = v; while (x and 127.inv().toLong() != 0L) { out.write((x and 127 or 128).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun n(field: Int, v: Long) = apply { varint(field.toLong() shl 3); varint(v) }
        fun b(field: Int, v: ByteArray) = apply { varint((field.toLong() shl 3) or 2); varint(v.size.toLong()); out.write(v) }
        fun t(field: Int, v: String) = b(field, v.toByteArray())
        val bytes get() = out.toByteArray()
    }

    private fun thread(id: Long, name: String, vararg frames: ByteArray) =
        Message().n(1, id).b(2, Message().n(1, id).t(2, name).apply { frames.forEach { b(4, it) } }.bytes).bytes

    private val report = Message().n(5, 100).n(6, 4_000_000_007)
        .b(10, Message().n(1, 11).t(2, "SIGSEGV").bytes)
        .t(14, "Check failed: could not open '/storage/emulated/0/DCIM/My Secret Photo.jpg'")
        .b(15, Message().t(1, "null pointer dereference").bytes)
        .b(16, thread(100, "main", Message().t(4, "wrong_thread").bytes))
        .b(16, thread(4_000_000_007, "pool-3-thread-1",
            Message().n(1, 0xabc).t(4, "clFinish").t(6, "/vendor/lib64/libOpenCL.so").bytes,
            Message().n(1, 0xdef).t(6, "/data/app/~~x==/uk.daviduk.photosort-y==/base.apk!libLiteRt.so").bytes))
        .b(18, Message().t(1, "Holiday.jpg in the log").bytes)
        .b(19, Message().t(2, "/storage/emulated/0/open file.jpg").bytes).bytes

    @Test fun readsTheThreadThatCrashed() {
        val s = CrashReport.summary(report)!!
        assertEquals(listOf("SIGSEGV", "Check failed: could not open '(path)'", "in pool-3-thread-1", "null pointer dereference", "  at libOpenCL.so clFinish", "  at libLiteRt.so +def"), s.lines())
        assertFalse(s, listOf("Secret", "Holiday", "open file", "/storage", "wrong_thread").any { it in s })
    }

    @Test fun damagedReportsAreLeftOut() {
        assertNull(CrashReport.summary(ByteArray(0)))
        for (n in 1 until report.size) CrashReport.summary(report.copyOf(n))
        assertNull(CrashReport.summary(ByteArray(50) { -1 }))
        val named = CrashReport.summary(Message().t(14, "cannot read IMG 1234.HEIC now").bytes)!!
        assertTrue(named, "1234" !in named)
    }
}
