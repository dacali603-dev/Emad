package com.local.wastandalone

data class ContactItem(
    val id: String,
    val name: String,
    val phone: String,
    val category: String,
    var isSelected: Boolean = false,
    var isSent: Boolean = false
)
