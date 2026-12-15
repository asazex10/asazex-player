package com.asazex.player.model

import java.io.File

data class VaultItem(
    val file: File,
    val displayName: String,
    val isVideo: Boolean
)
