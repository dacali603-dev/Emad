package com.local.wastandalone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

object WhatsAppShareHelper {

    fun formatPhone(rawPhone: String, countryCode: String = "967"): String {
        var digits = rawPhone.replace(Regex("[^0-9]"), "")
        if (digits.startsWith("00")) digits = digits.drop(2)
        val cleanCc = countryCode.replace(Regex("[^0-9]"), "")
        if (cleanCc.isNotEmpty() && digits.length == 9 && digits.startsWith("7")) {
            digits = cleanCc + digits
        }
        return digits
    }

    fun buildMessage(template: String, contact: ContactItem): String {
        if (template.isBlank()) return ""
        return template
            .replace("{الاسم}", contact.name)
            .replace("{التصنيف}", contact.category)
    }

    fun sendToContact(
        context: Context,
        contact: ContactItem,
        countryCode: String,
        messageTemplate: String,
        imageUri: Uri?,
        useBusinessApp: Boolean = false
    ) {
        val cleanPhone = formatPhone(contact.phone, countryCode)
        val waUrl = "https://wa.me/$cleanPhone"
        val personalizedMsg = buildMessage(messageTemplate, contact)
        val shareText = buildList {
            add("${contact.name} ($cleanPhone)")
            add(waUrl)
            if (personalizedMsg.isNotBlank()) add(personalizedMsg)
        }.joinToString("\n")

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("wa_share", shareText))

        val pkg = if (useBusinessApp) "com.whatsapp.w4b" else "com.whatsapp"

        try {
            if (imageUri != null) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/*"
                    setPackage(pkg)
                    putExtra(Intent.EXTRA_STREAM, imageUri)
                    putExtra(Intent.EXTRA_TEXT, shareText)
                    putExtra("jid", "$cleanPhone@s.whatsapp.net")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(shareIntent)
            } else {
                val fullUrl = if (personalizedMsg.isNotBlank()) {
                    "https://api.whatsapp.com/send?phone=$cleanPhone&text=${Uri.encode(personalizedMsg)}"
                } else {
                    waUrl
                }
                val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(fullUrl)).apply {
                    setPackage(pkg)
                }
                context.startActivity(viewIntent)
            }
        } catch (e: Exception) {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse(waUrl))
            try {
                context.startActivity(fallbackIntent)
            } catch (_: Exception) {
                Toast.makeText(context, "تعذر فتح واتساب على الجهاز", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
