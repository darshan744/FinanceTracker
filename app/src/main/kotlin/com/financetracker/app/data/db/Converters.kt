package com.financetracker.app.data.db

import androidx.room.TypeConverter
import com.financetracker.core.model.Direction
import com.financetracker.core.model.PaymentChannel

/**
 * Converts Kotlin enums to/from SQLite TEXT columns.
 */
class Converters {
    @TypeConverter
    fun directionToString(value: Direction): String = value.name

    @TypeConverter
    fun stringToDirection(value: String): Direction = Direction.valueOf(value)

    @TypeConverter
    fun channelToString(value: PaymentChannel): String = value.name

    @TypeConverter
    fun stringToChannel(value: String): PaymentChannel = PaymentChannel.valueOf(value)

    @TypeConverter
    fun accountTypeToString(value: AccountType): String = value.name

    @TypeConverter
    fun stringToAccountType(value: String): AccountType = AccountType.valueOf(value)

    @TypeConverter
    fun batchStatusToString(value: ImportBatchStatus): String = value.name

    @TypeConverter
    fun stringToBatchStatus(value: String): ImportBatchStatus = ImportBatchStatus.valueOf(value)
}
