package com.modlab.sandbox.core.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ModLabDatabaseMigrationTest {
    @Test
    fun `MIGRATION_1_2 adds nullable display_alias column non-destructively`() {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        assertEquals(1, ModLabDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, ModLabDatabase.MIGRATION_1_2.endVersion)

        ModLabDatabase.MIGRATION_1_2.migrate(db)

        verify(exactly = 1) {
            db.execSQL("ALTER TABLE virtual_apps ADD COLUMN display_alias TEXT DEFAULT NULL")
        }
    }
}
