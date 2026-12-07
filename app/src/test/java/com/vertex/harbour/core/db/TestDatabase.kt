package com.vertex.harbour.core.db

import androidx.test.core.app.ApplicationProvider
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.User
import kotlinx.coroutines.runBlocking

/** Helpers for Room tests running on Robolectric. */
object TestDatabase {
    fun inMemory(): HarbourDatabase = HarbourDatabase.inMemory(ApplicationProvider.getApplicationContext())

    fun HarbourDatabase.addUser(user: User, status: String = "ACTIVE") = runBlocking {
        userDao().insertUser(UserEntity(user.id, user.name, user.role.dbValue, status, 0))
    }

    /** Insert [item], or overwrite the stored item with the same id. */
    fun HarbourDatabase.putItem(item: Item, productBarcode: String? = null, at: Long = 0) = runBlocking {
        val entity = ItemEntity(
            id = item.id,
            code = item.code,
            productBarcode = productBarcode,
            name = item.name,
            status = item.status.dbValue,
            holderUserId = item.holder?.id,
            createdAt = at,
            updatedAt = at,
            statusChangedAt = at,
        )
        if (itemDao().entity(item.id) == null) itemDao().insert(entity) else itemDao().update(entity)
    }

    fun HarbourDatabase.exec(sql: String, vararg args: Any?) {
        openHelper.writableDatabase.execSQL(sql, args)
    }
}
