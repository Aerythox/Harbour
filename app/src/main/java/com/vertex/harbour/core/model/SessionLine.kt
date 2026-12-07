package com.vertex.harbour.core.model

enum class LineAction { Take, Return }

data class SessionLine(
    val item: Item,
    val action: LineAction,
    /** Who held the item when it was scanned (set on returns). */
    val prevHolder: User? = null,
)