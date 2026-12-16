package com.botforge.harness.core

enum class PlatformRole { OWNER, ADMIN, MEMBER }

data class UserIdentity(
    val userId: String,
    val displayName: String?,
    val roles: Set<PlatformRole> = emptySet(),
    val isOwner: Boolean = false,
)
