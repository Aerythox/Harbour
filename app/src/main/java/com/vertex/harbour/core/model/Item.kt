package com.vertex.harbour.core.model

enum class ItemStatus { Available, Held, Unverified, Missing }

data class Item(
    val id: String,
    val code: String,
    val name: String,
    val status: ItemStatus,
    /** Current or provisional holder. Only set when status is Held or Unverified. */
    val holder: User? = null,
)