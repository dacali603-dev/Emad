package com.local.wastandalone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object LocalStorageHelper {
    private const val PREFS_NAME = "wa_standalone_prefs"
    private const val KEY_CONTACTS = "contacts_json"
    private const val KEY_COUNTRY_CODE = "country_code"

    fun saveCountryCode(context: Context, code: String) {
        val clean = code.replace(Regex("[^0-9]"), "")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_COUNTRY_CODE, clean.ifEmpty { "967" })
            .apply()
    }

    fun loadCountryCode(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_COUNTRY_CODE, "967") ?: "967"
    }

    fun saveContacts(context: Context, contacts: List<ContactItem>) {
        val arr = JSONArray()
        contacts.forEach { c ->
            val obj = JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("phone", c.phone)
                put("category", c.category)
                put("isSent", c.isSent)
            }
            arr.put(obj)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CONTACTS, arr.toString())
            .apply()
    }

    fun loadContacts(context: Context): MutableList<ContactItem> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CONTACTS, null) ?: return mutableListOf()

        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<ContactItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    ContactItem(
                        id = obj.optString("id", i.toString()),
                        name = obj.optString("name", ""),
                        phone = obj.optString("phone", ""),
                        category = obj.optString("category", "عام"),
                        isSelected = false,
                        isSent = obj.optBoolean("isSent", false)
                    )
                )
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun exportToJsonFile(context: Context, contacts: List<ContactItem>): File {
        val arr = JSONArray()
        contacts.forEach { c ->
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("phone", c.phone)
                put("category", c.category)
            })
        }
        val outFile = File(context.getExternalFilesDir(null), "whatsapp_contacts_backup.json")
        outFile.writeText(arr.toString(2), Charsets.UTF_8)
        return outFile
    }

    fun importFromJsonText(jsonText: String, countryCode: String): List<ContactItem> {
        val arr = JSONArray(jsonText)
        val result = mutableListOf<ContactItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val name = obj.optString("name", "").trim()
            val phone = WhatsAppShareHelper.formatPhone(obj.optString("phone", ""), countryCode)
            val category = obj.optString("category", "عام").trim().ifEmpty { "عام" }
            if (name.isNotEmpty() && phone.isNotEmpty()) {
                result.add(
                    ContactItem(
                        id = obj.optString("id", "${System.currentTimeMillis()}_$i"),
                        name = name,
                        phone = phone,
                        category = category,
                        isSelected = false,
                        isSent = false
                    )
                )
            }
        }
        return result
    }
}
