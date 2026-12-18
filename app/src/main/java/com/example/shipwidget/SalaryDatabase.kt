package com.example.shipwidget

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [SalaryItemEntity::class, SalaryDayEntity::class],
    version = 1,
    exportSchema = false
)
abstract class SalaryDatabase : RoomDatabase() {

    abstract fun salaryDao(): SalaryDao

    companion object {
        @Volatile
        private var INSTANCE: SalaryDatabase? = null

        /** 进程内单例；widget 的 Receiver / RemoteViewsFactory / 协程都走这一个实例。 */
        fun get(context: Context): SalaryDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SalaryDatabase::class.java,
                    "salary.db"
                ).build().also { INSTANCE = it }
            }
    }
}
