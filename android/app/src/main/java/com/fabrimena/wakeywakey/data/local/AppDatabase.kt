package com.fabrimena.wakeywakey.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [PcEntity::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {

    abstract fun pcDao(): PcDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "wakey.db")
                .addMigrations(MIGRATION_1_2)
                .build()

        /**
         * 0.3: columna con el tipo de equipo (PC o relay). Las PCs ya vinculadas quedan con el valor
         * nulo, que se lee como PC: no se pierde ninguna vinculación.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pcs ADD COLUMN kind TEXT")
            }
        }
    }
}
