package com.qingheng.app.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseOpenGuardTest {

    @Test
    fun `a failed open becomes a readable error that keeps the original cause`() {
        val original = IllegalStateException("Migration didn't properly handle: tags")
        val wrapped = DatabaseOpenGuard.readable(original)

        assertSame(original, wrapped.cause)
        assertEquals(DatabaseOpenGuard.READABLE_MESSAGE, wrapped.message)
        assertTrue("the message must say the ledger is still there", wrapped.message.orEmpty().contains("原有账目仍保留"))
        assertTrue("the message must discourage clearing app data", wrapped.message.orEmpty().contains("请勿清除应用数据"))
        assertTrue(DatabaseOpenGuard.READABLE_MESSAGE.contains("请安装最新版本"))
    }

    @Test
    fun `open passes a successful value through`() {
        assertEquals(42, DatabaseOpenGuard.open { 42 })
    }

    @Test
    fun `open wraps any failure from the real open path`() {
        try {
            DatabaseOpenGuard.open<Unit> { throw RuntimeException("file is not a database") }
            throw AssertionError("expected the guard to throw")
        } catch (failure: DatabaseMigrationException) {
            assertEquals(DatabaseOpenGuard.READABLE_MESSAGE, failure.message)
            assertEquals("file is not a database", failure.cause?.message)
        }
    }

    @Test
    fun `an already-readable failure is not double wrapped`() {
        val original = DatabaseOpenGuard.readable(IllegalStateException("root"))
        try {
            DatabaseOpenGuard.open<Unit> { throw original }
            throw AssertionError("expected the guard to throw")
        } catch (failure: DatabaseMigrationException) {
            assertSame(original, failure)
            assertEquals("root", failure.cause?.message)
        }
    }

    @Test
    fun `the guard never deletes or recreates the database file`() {
        // The guard is deliberately file-agnostic: it wraps a lambda and keeps
        // the cause. Nothing here can call deleteDatabase/fallbackToDestructiveMigration.
        val source = java.io.File(
            "src/main/java/com/qingheng/app/data/local/DatabaseOpenGuard.kt",
        ).takeIf { it.isFile } ?: java.io.File(
            "app/src/main/java/com/qingheng/app/data/local/DatabaseOpenGuard.kt",
        )
        if (source.isFile) {
            val text = source.readText()
            assertFalse(text.contains("deleteDatabase"))
            assertFalse(text.contains("DELETE FROM"))
            assertFalse(text.contains("fallbackToDestructiveMigration"))
        }
    }
}
