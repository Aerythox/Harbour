package com.vertex.harbour.core.model

/** [Unavailable] is set exactly while an item is removed (soft-deleted). */
enum class ItemStatus { Available, Held, Unverified, Missing, Unavailable }

data class Item(
    val id: String,
    val code: String,
    val name: String,
    val status: ItemStatus,
    /** Current or provisional holder. Only set when status is Held or Unverified. */
    val holder: User? = null,
)