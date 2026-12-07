package com.vertex.harbour.core.model

enum class UserRole { Regular, Admin }

data class User(
    val id: String,
    val name: String,
    val role: UserRole,
)