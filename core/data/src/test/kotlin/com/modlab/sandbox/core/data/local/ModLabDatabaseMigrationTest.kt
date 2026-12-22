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

    @Test
    fun `MIGRATION_2_3 adds xposed module metadata columns non-destructively`() {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        assertEquals(2, ModLabDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, ModLabDatabase.MIGRATION_2_3.endVersion)

        ModLabDatabase.MIGRATION_2_3.migrate(db)

        verify(exactly = 1) {
            db.execSQL("ALTER TABLE xposed_modules ADD COLUMN default_scopes TEXT NOT NULL DEFAULT ''")
        }
        verify(exactly = 1) {
            db.execSQL("ALTER TABLE xposed_modules ADD COLUMN static_scope INTEGER NOT NULL DEFAULT 0")
        }
        verify(exactly = 1) {
            db.execSQL("ALTER TABLE xposed_modules ADD COLUMN settings_activity TEXT DEFAULT NULL")
        }
    }

    @Test
    fun `MIGRATION_3_4 adds has_xposed_service column non-destructively`() {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        assertEquals(3, ModLabDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, ModLabDatabase.MIGRATION_3_4.endVersion)

        ModLabDatabase.MIGRATION_3_4.migrate(db)

        verify(exactly = 1) {
            db.execSQL("ALTER TABLE xposed_modules ADD COLUMN has_xposed_service INTEGER NOT NULL DEFAULT 0")
        }
    }

    @Test
    fun `MIGRATION_5_6 adds module compat columns non-destructively`() {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        assertEquals(5, ModLabDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, ModLabDatabase.MIGRATION_5_6.endVersion)

        ModLabDatabase.MIGRATION_5_6.migrate(db)

        verify(exactly = 1) {
            db.execSQL("ALTER TABLE xposed_modules ADD COLUMN hosting_mode TEXT NOT NULL DEFAULT 'HOST_DIRECT'")
        }
        verify(exactly = 1) {
            db.execSQL("ALTER TABLE xposed_modules ADD COLUMN advertise_system_cap_compat INTEGER NOT NULL DEFAULT 0")
        }
        verify(exactly = 1) {
            db.execSQL("ALTER TABLE xposed_modules ADD COLUMN has_custom_content_provider INTEGER NOT NULL DEFAULT 0")
        }
    }
}
