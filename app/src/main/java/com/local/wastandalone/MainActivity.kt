package com.local.wastandalone

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class ScheduleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            val title = intent.getStringExtra("extra_title") ?: "موعد إرسال رسالة واتساب"
            val body = intent.getStringExtra("extra_body") ?: "حان وقت الرسالة المجدولة"
            val channelId = "wa_schedule_channel"

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    channelId,
                    "جدولة رسائل واتساب",
                    NotificationManager.IMPORTANCE_HIGH
                )
                nm.createNotificationChannel(ch)
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("open_due_schedules", true)
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getActivity(
                context,
                (System.currentTimeMillis() % Int.MAX_VALUE).toInt(),
                openIntent,
                flags
            )

            val notif = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

            nm.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notif)
        } catch (_: Exception) {
        }
    }
}

class MainActivity : AppCompatActivity() {

    private data class DeviceContactEntry(
        val name: String,
        val phones: List<String>
    )

    private data class ScheduleMeta(
        var day: String = "الكل",
        var repeat: String = "مرة واحدة",
        var scheduledTime: String = "",
        var isPinned: Boolean = false
    )

    private data class ScheduledMessageItem(
        val id: String,
        var contactName: String,
        var phone: String,
        var messageText: String,
        var day: String,
        var timeFormatted: String,
        var hourOfDay: Int,
        var minute: Int,
        var repeat: String,
        var isActive: Boolean = true
    )

    private data class ScheduleContactCandidate(
        val displayLabel: String,
        val name: String,
        val phones: List<String>
    )

    private data class PendingOfflineItem(
        val id: String,
        val contactName: String,
        val phone: String,
        val messageText: String,
        val createdAt: String
    )

    private data class TextNoteItem(
        val id: String,
        var contactName: String,
        var noteText: String,
        val createdAt: String,
        var updatedAt: String = ""
    )

    private data class ImageNoteItem(
        val id: String,
        var contactName: String,
        var imagePath: String,
        var caption: String,
        val createdAt: String,
        var updatedAt: String = ""
    )

    private lateinit var rootLayout: ViewGroup
    private lateinit var etSearch: EditText
    private lateinit var spCategory: Spinner
    private lateinit var etCountryCode: EditText
    private lateinit var etMessage: EditText
    private lateinit var ivPreview: ImageView
    private lateinit var tvImageName: TextView
    private lateinit var btnPickImage: Button
    private lateinit var btnClearImage: Button
    private lateinit var cbBusiness: CheckBox
    private lateinit var btnSendNext: Button
    private lateinit var btnSelectAll: Button
    private lateinit var btnAddContact: Button
    private lateinit var btnBackup: Button
    private lateinit var rvContacts: RecyclerView
    private lateinit var tvStats: TextView

    private var tvBrandTitle: TextView? = null
    private var btnSearchSuggest: Button? = null
    private var btnCategoryQuick: Button? = null
    private var spDayFilter: Spinner? = null
    private var btnDarkMode: Button? = null
    private var btnSchedule: Button? = null
    private var btnPendingNet: Button? = null
    private var btnNotes: Button? = null
    private var btnSavedContactsView: Button? = null
    private var isDarkMode: Boolean = false

    private val allContacts = mutableListOf<ContactItem>()
    private val filteredContacts = mutableListOf<ContactItem>()
    private val deviceContactsCache = mutableListOf<DeviceContactEntry>()
    private val messageSchedules = mutableListOf<ScheduledMessageItem>()
    private val pendingOfflineQueue = mutableListOf<PendingOfflineItem>()
    private val textNotes = mutableListOf<TextNoteItem>()
    private val imageNotes = mutableListOf<ImageNoteItem>()
    private val selectedImageUris = mutableListOf<Uri>()
    private lateinit var adapter: ContactAdapter

    private val scheduleMetaMap = mutableMapOf<String, ScheduleMeta>()

    private val batchQueue = mutableListOf<ContactItem>()
    private var batchIndex = 0
    private var isBatchRunning = false
    private val batchHandler = Handler(Looper.getMainLooper())

    private var pendingContactDialogCallback: (() -> Unit)? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var netPromptShown = false
    private var isRefreshingCategories = false

    private var draftImageNotePath: String = ""
    private var draftImageNoteUri: Uri? = null
    private var draftImageNotePreview: ImageView? = null
    private var draftImageNoteStatus: TextView? = null
    private var handledShareIntentHash: Int = 0

    private val daysList = listOf(
        "الكل", "السبت", "الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة"
    )
    private val dayFilterOptions = listOf(
        "عرض: كل الأيام",
        "عرض: اليوم الحالي",
        "السبت", "الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة"
    )
    private val repeatList = listOf("مرة واحدة", "يومي", "أسبوعي")

    private val pickImagesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            selectedImageUris.clear()
            uris.forEach { uri ->
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
                selectedImageUris.add(uri)
            }
            safeSetImageUri(ivPreview, selectedImageUris.first())
            ivPreview.visibility = View.VISIBLE
            btnClearImage.visibility = View.VISIBLE
            tvImageName.text = "تم إرفاق ${selectedImageUris.size} صورة للإرسال"
            adapter.notifyDataSetChanged()
        }
    }

    private val pickImageNoteLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            val savedPath = copyUriToNotesStorage(uri)
            if (savedPath.isNotEmpty()) {
                draftImageNotePath = savedPath
                val f = File(savedPath)
                val fileUri = Uri.fromFile(f)
                draftImageNoteUri = fileUri
                draftImageNotePreview?.setImageURI(null)
                draftImageNotePreview?.setImageURI(fileUri)
                draftImageNotePreview?.visibility = View.VISIBLE
                draftImageNoteStatus?.text = "تم تحميل وعرض الصورة — اختر الاسم المطلوب الآن"
            } else {
                Toast.makeText(this, "تعذر قراءة الصورة", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val importJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                importBackupJsonString(text)
            } catch (_: Exception) {
                Toast.makeText(this, "تعذر قراءة ملف JSON", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val requestContactsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        if (granted) {
            loadDeviceContacts()
        } else {
            Toast.makeText(this, "يمكنك إضافة جهات الاتصال وتصنيفها مباشرة أو السماح للهاتف", Toast.LENGTH_SHORT).show()
        }
        pendingContactDialogCallback?.invoke()
        pendingContactDialogCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        try {
            isDarkMode = loadDarkModePref()
            loadScheduleMeta()
            loadMessageSchedules()
            loadPendingOfflineQueue()
            loadNotesData()
            bindViews()
            setupData()
            setupListeners()
            registerNetworkWatcher()
            applyThemeMode()
            checkDueSchedulesOnOpen()
            ensureDeviceContactsLoadedIfPermitted()
            handleIncomingShareIntent(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "حدث خطأ أثناء التهيئة: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(incoming: Intent?) {
        if (incoming == null) return
        if (incoming.action != Intent.ACTION_SEND) return

        val mime = incoming.type?.lowercase(Locale.ROOT).orEmpty()
        val sharedText = incoming.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()

        @Suppress("DEPRECATION")
        val rawStream: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                ?: incoming.getParcelableExtra(Intent.EXTRA_STREAM)
        } else {
            incoming.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        val streamUri = rawStream as? Uri

        val fingerprint = "${incoming.action}|$mime|$sharedText|${streamUri?.toString().orEmpty()}".hashCode()
        if (fingerprint != 0 && fingerprint == handledShareIntentHash) return
        handledShareIntentHash = fingerprint

        if (streamUri != null && (mime.startsWith("image/") || mime.isEmpty() || mime == "*/*")) {
            val savedPath = copyUriToNotesStorage(streamUri)
            if (savedPath.isNotEmpty()) {
                draftImageNotePath = savedPath
                val f = File(savedPath)
                draftImageNoteUri = Uri.fromFile(f)
                showAddOrEditImageNoteDialog(existing = null, defaultName = "", initialCaption = sharedText)
            } else {
                Toast.makeText(this, "تعذر حفظ الصورة المشاركة", Toast.LENGTH_SHORT).show()
            }
            return
        }

        if (sharedText.isNotEmpty()) {
            showAddOrEditTextNoteDialog(existing = null, defaultName = "", initialNoteText = sharedText)
        }
    }

    override fun onResume() {
        super.onResume()
        ensureDeviceContactsLoadedIfPermitted()
        if (allContacts.isNotEmpty() && filteredContacts.isEmpty() && etSearch.text.isBlank()) {
            applyFilter()
        }
        updateStats()
        refreshPendingButtonText()
        refreshNotesButtonText()
        refreshSavedContactsButtonText()
        if (isInternetConnected() && pendingOfflineQueue.isNotEmpty() && !netPromptShown && !isFinishing) {
            promptSendPendingOffline()
        }
        if (isBatchRunning && batchIndex < batchQueue.size) {
            batchHandler.removeCallbacksAndMessages(null)
            batchHandler.postDelayed({
                if (isBatchRunning && batchIndex < batchQueue.size && !isFinishing) {
                    sendNextInBatch()
                } else {
                    stopBatchSending()
                }
            }, 1200L)
        } else if (isBatchRunning && batchIndex >= batchQueue.size) {
            stopBatchSending()
            Toast.makeText(this, "اكتمل الإرسال الجماعي لجميع الأسماء المؤشّرة", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        batchHandler.removeCallbacksAndMessages(null)
        try {
            networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun styleBrandTitleView(tv: TextView) {
        tvBrandTitle = tv
        tv.text = "عماد فيصل"
        tv.textSize = 22f
        tv.typeface = Typeface.create("serif", Typeface.BOLD)
        tv.letterSpacing = 0.04f
        tv.setPadding(6, 8, 6, 8)
    }

    private fun findAndStyleBrandTitle(view: View) {
        if (view is TextView && view !is EditText && view !is Button && view !is CheckBox) {
            val normalized = view.text?.toString()?.replace(" ", "")?.trim().orEmpty()
            if (normalized.contains("إرسالواتس") || normalized.contains("ارسالواتس") || normalized.contains("محليمستقل")) {
                styleBrandTitleView(view)
                return
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findAndStyleBrandTitle(view.getChildAt(i))
            }
        }
    }

    private fun ensureDeviceContactsLoadedIfPermitted() {
        val hasPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_CONTACTS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (hasPerm && deviceContactsCache.isEmpty()) {
            loadDeviceContacts()
        }
    }

    private fun runWithDeviceContacts(onReady: () -> Unit) {
        val hasPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_CONTACTS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            if (deviceContactsCache.isEmpty()) {
                loadDeviceContacts()
            }
            onReady()
        } else {
            pendingContactDialogCallback = onReady
            requestContactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    private fun buildAllContactCandidates(): List<ScheduleContactCandidate> {
        val candidates = mutableListOf<ScheduleContactCandidate>()

        allContacts.forEach { c ->
            val name = c.name.trim()
            val phone = c.phone.trim()
            if (name.isNotEmpty() || phone.isNotEmpty()) {
                val labelName = name.ifEmpty { "بدون اسم" }
                val label = if (phone.isNotEmpty()) "$labelName • $phone (محفوظة)" else "$labelName (محفوظة)"
                candidates.add(
                    ScheduleContactCandidate(
                        displayLabel = label,
                        name = name,
                        phones = if (phone.isNotEmpty()) listOf(phone) else emptyList()
                    )
                )
            }
        }

        deviceContactsCache.forEach { dev ->
            if (dev.name.isNotBlank() && candidates.none { it.name.equals(dev.name, ignoreCase = true) }) {
                val label = if (dev.phones.isNotEmpty()) {
                    "${dev.name} • ${dev.phones.joinToString(" / ")} (الهاتف)"
                } else {
                    "${dev.name} (الهاتف)"
                }
                candidates.add(ScheduleContactCandidate(label, dev.name, dev.phones))
            }
        }

        return candidates
    }

    private fun showContactPickerForName(
        etNameTarget: EditText,
        etPhoneTarget: EditText? = null
    ) {
        runWithDeviceContacts {
            val candidates = buildAllContactCandidates()
            if (candidates.isEmpty()) {
                Toast.makeText(this, "لا توجد جهات اتصال محفوظة أو متاحة", Toast.LENGTH_SHORT).show()
                return@runWithDeviceContacts
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 20, 32, 8)
            }

            val tvCount = TextView(this).apply {
                text = "عدد النتائج: ${candidates.size}"
                setPadding(4, 0, 4, 8)
            }

            val etFilter = EditText(this).apply {
                hint = "ابحث بالاسم أو الرقم..."
                setText("")
            }

            val lvResults = ListView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    650
                )
            }

            var currentFiltered = candidates.toList()
            val listAdapter = ArrayAdapter(
                this,
                android.R.layout.simple_list_item_1,
                currentFiltered.map { it.displayLabel }.toMutableList()
            )
            lvResults.adapter = listAdapter

            fun applyPickerSearch(queryText: String) {
                val q = queryText.trim().lowercase()
                currentFiltered = if (q.isEmpty()) {
                    candidates.toList()
                } else {
                    candidates.filter { item ->
                        item.name.lowercase().contains(q) ||
                            item.displayLabel.lowercase().contains(q) ||
                            item.phones.any { it.contains(q) }
                    }
                }
                tvCount.text = "عدد النتائج: ${currentFiltered.size}"
                listAdapter.clear()
                listAdapter.addAll(currentFiltered.map { it.displayLabel })
                listAdapter.notifyDataSetChanged()
            }

            etFilter.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    applyPickerSearch(s?.toString().orEmpty())
                }
            })

            box.addView(etFilter)
            box.addView(tvCount)
            box.addView(lvResults)

            val dialog = AlertDialog.Builder(this)
                .setTitle("جهات الاتصال المحفوظة والهاتف (${candidates.size})")
                .setView(box)
                .setNegativeButton("إغلاق", null)
                .create()

            lvResults.setOnItemClickListener { _, _, position, _ ->
                if (position in currentFiltered.indices) {
                    val chosen = currentFiltered[position]
                    etNameTarget.setText(chosen.name)
                    etNameTarget.setSelection(chosen.name.length)
                    if (etPhoneTarget != null && chosen.phones.isNotEmpty()) {
                        if (chosen.phones.size == 1) {
                            etPhoneTarget.setText(chosen.phones.first())
                        } else {
                            showPhoneChooserDialog(chosen.name, chosen.phones) { p ->
                                etPhoneTarget.setText(p)
                            }
                        }
                    }
                    dialog.dismiss()
                }
            }

            dialog.show()
        }
    }

    private fun attachNameAndContactPicker(
        parentLayout: LinearLayout,
        etName: EditText,
        initialName: String,
        etPhone: EditText? = null
    ) {
        val btnPickContactName = Button(this).apply {
            text = "بحث واختيار من جهات الاتصال المحفوظة (${allContacts.size})"
            setOnClickListener {
                showContactPickerForName(etName, etPhone)
            }
        }
        parentLayout.addView(btnPickContactName)
        parentLayout.addView(etName)
    }

    private fun showSavedContactsDialog() {
        if (allContacts.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("الأسماء المحفوظة (0)")
                .setMessage("لا توجد أسماء محفوظة بعد. اضغط (+ إضافة اسم) لإضافة وتصنيف الأسماء.")
                .setPositiveButton("+ إضافة اسم") { _, _ ->
                    openAddContactWithDeviceSuggestions()
                }
                .setNegativeButton("إغلاق", null)
                .show()
            return
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 20, 32, 8)
        }

        val etFilter = EditText(this).apply {
            hint = "ابحث بالاسم أو الرقم أو التصنيف..."
            setText("")
        }

        val tvCount = TextView(this).apply {
            text = "إجمالي المحفوظ: ${allContacts.size}"
            setPadding(4, 6, 4, 8)
        }

        val lvSaved = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                620
            )
        }

        var currentList = sortContactsWithPinnedFirst(allContacts)
        fun formatRow(c: ContactItem): String {
            val pin = if (getMetaFor(c.id).isPinned) "📌 " else ""
            val check = if (c.isSelected) "☑" else "☐"
            val sent = if (c.isSent) " (✓)" else ""
            return "$pin$check ${c.name} • ${c.phone} [${c.category}]$sent"
        }

        val listAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            currentList.map { formatRow(it) }.toMutableList()
        )
        lvSaved.adapter = listAdapter

        fun refreshSavedList(qStr: String) {
            val q = qStr.trim().lowercase()
            val base = if (q.isEmpty()) {
                allContacts.toList()
            } else {
                allContacts.filter { c ->
                    c.name.lowercase().contains(q) ||
                        c.phone.contains(q) ||
                        c.category.lowercase().contains(q)
                }
            }
            currentList = sortContactsWithPinnedFirst(base)
            tvCount.text = "المعروض: ${currentList.size} من ${allContacts.size}"
            listAdapter.clear()
            listAdapter.addAll(currentList.map { formatRow(it) })
            listAdapter.notifyDataSetChanged()
        }

        etFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                refreshSavedList(s?.toString().orEmpty())
            }
        })

        box.addView(etFilter)
        box.addView(tvCount)
        box.addView(lvSaved)

        val dialog = AlertDialog.Builder(this)
            .setTitle("الأسماء المحفوظة (${allContacts.size})")
            .setView(box)
            .setPositiveButton("+ إضافة اسم") { _, _ ->
                openAddContactWithDeviceSuggestions()
            }
            .setNegativeButton("إغلاق", null)
            .create()

        lvSaved.setOnItemClickListener { _, _, position, _ ->
            if (position in currentList.indices) {
                val chosen = currentList[position]
                val meta = getMetaFor(chosen.id)
                val opts = arrayOf(
                    if (meta.isPinned) "إلغاء التثبيت من البداية" else "تثبيت الاسم في البداية",
                    if (chosen.isSelected) "إلغاء التأشير للإرسال الجماعي" else "تأشير للإرسال الجماعي",
                    "إرسال واتساب الآن",
                    "تعديل الاسم / الرقم / التصنيف",
                    "حذف الاسم"
                )
                AlertDialog.Builder(this)
                    .setTitle("${chosen.name} (${chosen.category})")
                    .setItems(opts) { _, optIdx ->
                        when (optIdx) {
                            0 -> {
                                meta.isPinned = !meta.isPinned
                                saveScheduleMeta(chosen.id, meta)
                                applyFilter()
                                refreshSavedList(etFilter.text.toString())
                            }
                            1 -> {
                                chosen.isSelected = !chosen.isSelected
                                LocalStorageHelper.saveContacts(this, allContacts)
                                adapter.notifyDataSetChanged()
                                updateStats()
                                refreshSavedList(etFilter.text.toString())
                            }
                            2 -> {
                                dialog.dismiss()
                                sendSingleContact(chosen)
                            }
                            3 -> {
                                dialog.dismiss()
                                showEditContactDialog(chosen)
                            }
                            4 -> {
                                allContacts.removeAll { it.id == chosen.id }
                                LocalStorageHelper.saveContacts(this, allContacts)
                                refreshCategories()
                                applyFilter()
                                refreshSavedList(etFilter.text.toString())
                            }
                        }
                    }
                    .show()
            }
        }

        dialog.show()
    }

    private fun openSearchSuggestionsDialog() {
        runWithDeviceContacts {
            val entries = linkedMapOf<String, String>()

            allContacts.forEach { c ->
                val name = c.name.trim()
                val phone = c.phone.trim()
                if (name.isNotEmpty() || phone.isNotEmpty()) {
                    val label = if (phone.isNotEmpty()) "$name • $phone (محفوظة)" else "$name (محفوظة)"
                    val valToUse = if (name.isNotEmpty()) name else phone
                    entries[label] = valToUse
                }
            }

            deviceContactsCache.forEach { dev ->
                val name = dev.name.trim()
                if (name.isNotEmpty()) {
                    val phonesText = dev.phones.joinToString(" / ")
                    val label = if (phonesText.isNotEmpty()) "$name • $phonesText (الهاتف)" else "$name (الهاتف)"
                    entries[label] = name
                }
            }

            val allList = entries.entries.toList()
            if (allList.isEmpty()) {
                Toast.makeText(this, "لا توجد جهات اتصال متاحة", Toast.LENGTH_SHORT).show()
                return@runWithDeviceContacts
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 20, 32, 8)
            }

            val tvCount = TextView(this).apply {
                text = "عدد النتائج: ${allList.size}"
                setPadding(4, 0, 4, 8)
            }

            val etPopupSearch = EditText(this).apply {
                hint = "اكتب الاسم أو الرقم للبحث..."
                setText("")
            }

            val lvResults = ListView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    650
                )
            }

            var currentFiltered = allList
            val listAdapter = ArrayAdapter(
                this,
                android.R.layout.simple_list_item_1,
                currentFiltered.map { it.key }.toMutableList()
            )
            lvResults.adapter = listAdapter

            fun filterSuggestions(queryStr: String) {
                val q = queryStr.trim().lowercase()
                currentFiltered = if (q.isEmpty()) {
                    allList
                } else {
                    allList.filter { (lbl, valStr) ->
                        lbl.lowercase().contains(q) || valStr.lowercase().contains(q)
                    }
                }
                tvCount.text = "عدد النتائج: ${currentFiltered.size}"
                listAdapter.clear()
                listAdapter.addAll(currentFiltered.map { it.key })
                listAdapter.notifyDataSetChanged()
            }

            etPopupSearch.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    filterSuggestions(s?.toString().orEmpty())
                }
            })

            box.addView(etPopupSearch)
            box.addView(tvCount)
            box.addView(lvResults)

            val dialog = AlertDialog.Builder(this)
                .setTitle("مقترح بحث جهات الاتصال (${allList.size})")
                .setView(box)
                .setNeutralButton("مسح البحث") { _, _ ->
                    etSearch.setText("")
                    applyFilter()
                }
                .setNegativeButton("إغلاق", null)
                .create()

            lvResults.setOnItemClickListener { _, _, position, _ ->
                if (position in currentFiltered.indices) {
                    val selectedValue = currentFiltered[position].value
                    etSearch.setText(selectedValue)
                    etSearch.setSelection(selectedValue.length)
                    applyFilter()
                    dialog.dismiss()
                }
            }

            dialog.show()
        }
    }

    private fun showCategoryManagementDialog() {
        val cats = existingCategoriesList()
        val options = arrayOf(
            "اختيار تصنيف لعرضه في القائمة",
            "+ إضافة تصنيف جديد",
            "تعديل / إعادة تسمية تصنيف موجود"
        )
        AlertDialog.Builder(this)
            .setTitle("إدارة التصنيفات")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val filterChoices = mutableListOf("الكل")
                        filterChoices.addAll(cats)
                        AlertDialog.Builder(this)
                            .setTitle("اختر تصنيفاً")
                            .setItems(filterChoices.toTypedArray()) { _, idx ->
                                refreshCategories()
                                val target = filterChoices[idx]
                                val spIdx = (0 until spCategory.adapter.count).firstOrNull {
                                    spCategory.adapter.getItem(it)?.toString() == target
                                } ?: 0
                                spCategory.setSelection(spIdx)
                                applyFilter()
                            }
                            .show()
                    }
                    1 -> {
                        val etNewCat = EditText(this).apply {
                            hint = "اسم التصنيف الجديد"
                        }
                        AlertDialog.Builder(this)
                            .setTitle("إضافة تصنيف جديد")
                            .setView(etNewCat)
                            .setPositiveButton("حفظ") { _, _ ->
                                val newCat = etNewCat.text.toString().trim()
                                if (newCat.isNotEmpty()) {
                                    if (allContacts.none { it.category.equals(newCat, ignoreCase = true) }) {
                                        val placeholderId = "cat_${System.currentTimeMillis()}"
                                        allContacts.add(
                                            ContactItem(
                                                id = placeholderId,
                                                name = "تصنيف: $newCat",
                                                phone = "",
                                                category = newCat,
                                                isSelected = false
                                            )
                                        )
                                        LocalStorageHelper.saveContacts(this, allContacts)
                                    }
                                    refreshCategories()
                                    applyFilter()
                                    Toast.makeText(this, "تمت إضافة التصنيف: $newCat", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNegativeButton("إلغاء", null)
                            .show()
                    }
                    2 -> {
                        if (cats.isEmpty()) {
                            Toast.makeText(this, "لا توجد تصنيفات لتعديلها", Toast.LENGTH_SHORT).show()
                            return@setItems
                        }
                        AlertDialog.Builder(this)
                            .setTitle("اختر تصنيفاً لتعديله")
                            .setItems(cats.toTypedArray()) { _, idx ->
                                val oldCat = cats[idx]
                                val etRename = EditText(this).apply {
                                    hint = "الاسم الجديد للتصنيف"
                                    setText(oldCat)
                                }
                                AlertDialog.Builder(this)
                                    .setTitle("تعديل التصنيف: $oldCat")
                                    .setView(etRename)
                                    .setPositiveButton("تحديث") { _, _ ->
                                        val updatedCat = etRename.text.toString().trim()
                                        if (updatedCat.isNotEmpty() && updatedCat != oldCat) {
                                            for (idxItem in allContacts.indices) {
                                                val cItem = allContacts[idxItem]
                                                if (cItem.category.equals(oldCat, ignoreCase = true)) {
                                                    allContacts[idxItem] = cItem.copy(category = updatedCat)
                                                }
                                            }
                                            LocalStorageHelper.saveContacts(this, allContacts)
                                            refreshCategories()
                                            applyFilter()
                                            Toast.makeText(this, "تم تحديث التصنيف إلى: $updatedCat", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    .setNegativeButton("إلغاء", null)
                                    .show()
                            }
                            .show()
                    }
                }
            }
            .show()
    }

    private fun copyUriToNotesStorage(uri: Uri): String {
        return try {
            val dir = File(filesDir, "image_notes")
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, "img_note_${System.currentTimeMillis()}.jpg")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            if (outFile.exists() && outFile.length() > 0L) outFile.absolutePath else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun loadNotesData() {
        textNotes.clear()
        imageNotes.clear()
        val prefs = getSharedPreferences("wa_separate_notes", Context.MODE_PRIVATE)

        try {
            val tArr = JSONArray(prefs.getString("text_notes_json", "[]") ?: "[]")
            for (i in 0 until tArr.length()) {
                val obj = tArr.getJSONObject(i)
                textNotes.add(
                    TextNoteItem(
                        id = obj.optString("id"),
                        contactName = obj.optString("contactName"),
                        noteText = obj.optString("noteText"),
                        createdAt = obj.optString("createdAt"),
                        updatedAt = obj.optString("updatedAt", "")
                    )
                )
            }
        } catch (_: Exception) {
        }

        try {
            val iArr = JSONArray(prefs.getString("image_notes_json", "[]") ?: "[]")
            for (i in 0 until iArr.length()) {
                val obj = iArr.getJSONObject(i)
                imageNotes.add(
                    ImageNoteItem(
                        id = obj.optString("id"),
                        contactName = obj.optString("contactName"),
                        imagePath = obj.optString("imagePath"),
                        caption = obj.optString("caption"),
                        createdAt = obj.optString("createdAt"),
                        updatedAt = obj.optString("updatedAt", "")
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun saveNotesData() {
        val tArr = JSONArray()
        textNotes.forEach { n ->
            tArr.put(
                JSONObject().apply {
                    put("id", n.id)
                    put("contactName", n.contactName)
                    put("noteText", n.noteText)
                    put("createdAt", n.createdAt)
                    put("updatedAt", n.updatedAt)
                }
            )
        }

        val iArr = JSONArray()
        imageNotes.forEach { n ->
            iArr.put(
                JSONObject().apply {
                    put("id", n.id)
                    put("contactName", n.contactName)
                    put("imagePath", n.imagePath)
                    put("caption", n.caption)
                    put("createdAt", n.createdAt)
                    put("updatedAt", n.updatedAt)
                }
            )
        }

        val prefs = getSharedPreferences("wa_separate_notes", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("text_notes_json", tArr.toString())
            .putString("image_notes_json", iArr.toString())
            .apply()
        refreshNotesButtonText()
    }

    private fun refreshNotesButtonText() {
        val total = textNotes.size + imageNotes.size
        btnNotes?.text = "الملاحظات ($total)"
    }

    private fun refreshSavedContactsButtonText() {
        btnSavedContactsView?.text = "الأسماء (${allContacts.size})"
    }

    private fun showNotesHubDialog(preselectedName: String = "") {
        ensureDeviceContactsLoadedIfPermitted()

        val peopleMap = linkedMapOf<String, Pair<MutableList<ImageNoteItem>, MutableList<TextNoteItem>>>()
        imageNotes.forEach { img ->
            val key = img.contactName.trim().ifEmpty { "بدون اسم" }
            if (preselectedName.isBlank() || key.equals(preselectedName.trim(), ignoreCase = true)) {
                val pair = peopleMap.getOrPut(key) { Pair(mutableListOf(), mutableListOf()) }
                pair.first.add(img)
            }
        }
        textNotes.forEach { txt ->
            val key = txt.contactName.trim().ifEmpty { "بدون اسم" }
            if (preselectedName.isBlank() || key.equals(preselectedName.trim(), ignoreCase = true)) {
                val pair = peopleMap.getOrPut(key) { Pair(mutableListOf(), mutableListOf()) }
                pair.second.add(txt)
            }
        }

        val totalItems = peopleMap.values.sumOf { it.first.size + it.second.size }
        val header = if (preselectedName.isNotBlank()) {
            "بريد ملاحظات: $preselectedName"
        } else {
            "صندوق الملاحظات ($totalItems)"
        }

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 20, 32, 16)
        }

        val btnAddText = Button(this).apply {
            text = "+ إضافة ملاحظة نصية"
            setOnClickListener {
                showAddOrEditTextNoteDialog(existing = null, defaultName = preselectedName)
            }
        }
        val btnAddImg = Button(this).apply {
            text = "+ إضافة ملاحظة صورة (عرض واختيار اسم)"
            setOnClickListener {
                showAddOrEditImageNoteDialog(existing = null, defaultName = preselectedName)
            }
        }
        box.addView(btnAddText)
        box.addView(btnAddImg)

        if (peopleMap.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "لا توجد ملاحظات محفوظة بعد."
                setPadding(8, 16, 8, 8)
            })
        } else {
            val primaryText = if (isDarkMode) Color.parseColor("#EAEAEA") else Color.parseColor("#111111")
            val mutedText = if (isDarkMode) Color.parseColor("#B0B0B0") else Color.parseColor("#555555")
            val cardBg = if (isDarkMode) Color.parseColor("#1E1E1E") else Color.parseColor("#F2F2F2")
            val itemBg = if (isDarkMode) Color.parseColor("#2A2A2A") else Color.parseColor("#FFFFFF")

            peopleMap.forEach { (personName, pair) ->
                val imgs = pair.first
                val txts = pair.second

                val personCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(cardBg)
                    setPadding(20, 16, 20, 16)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = 14
                    }
                }

                val tvPersonHeader = TextView(this).apply {
                    text = "✉ $personName (${imgs.size + txts.size})"
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(primaryText)
                    setPadding(0, 0, 0, 8)
                }
                personCard.addView(tvPersonHeader)

                imgs.forEach { img ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(itemBg)
                        setPadding(14, 10, 14, 10)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = 6 }
                    }
                    val title = if (img.caption.isNotBlank()) "🖼 ${img.caption}" else "🖼 صورة محفوظة"
                    val tvTitle = TextView(this).apply {
                        text = title
                        setTextColor(primaryText)
                    }
                    val dateLine = if (img.updatedAt.isNotBlank()) {
                        "تاريخ الحفظ: ${img.createdAt} • معدّلة: ${img.updatedAt}"
                    } else {
                        "تاريخ الحفظ: ${img.createdAt}"
                    }
                    val tvDate = TextView(this).apply {
                        text = dateLine
                        textSize = 11f
                        setTextColor(mutedText)
                    }
                    row.addView(tvTitle)
                    row.addView(tvDate)
                    row.setOnClickListener {
                        showSingleImageNoteDialog(img)
                    }
                    personCard.addView(row)
                }

                txts.forEach { txt ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(itemBg)
                        setPadding(14, 10, 14, 10)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = 6 }
                    }
                    val tvBody = TextView(this).apply {
                        text = "📝 ${txt.noteText}"
                        setTextColor(primaryText)
                    }
                    val dateLine = if (txt.updatedAt.isNotBlank()) {
                        "تاريخ الحفظ: ${txt.createdAt} • معدّلة: ${txt.updatedAt}"
                    } else {
                        "تاريخ الحفظ: ${txt.createdAt}"
                    }
                    val tvDate = TextView(this).apply {
                        text = dateLine
                        textSize = 11f
                        setTextColor(mutedText)
                    }
                    row.addView(tvBody)
                    row.addView(tvDate)
                    row.setOnClickListener {
                        val detail = buildString {
                            append(txt.noteText)
                            append("\n\nتاريخ الحفظ: ${txt.createdAt}")
                            if (txt.updatedAt.isNotBlank()) {
                                append("\nمعدّلة: ${txt.updatedAt}")
                            }
                        }
                        AlertDialog.Builder(this)
                            .setTitle(personName)
                            .setMessage(detail)
                            .setPositiveButton("تعديل") { _, _ ->
                                showAddOrEditTextNoteDialog(existing = txt)
                            }
                            .setNegativeButton("حذف") { _, _ ->
                                textNotes.removeAll { it.id == txt.id }
                                saveNotesData()
                                showNotesHubDialog(preselectedName)
                            }
                            .setNeutralButton("إغلاق", null)
                            .show()
                    }
                    personCard.addView(row)
                }

                box.addView(personCard)
            }
        }

        scroll.addView(box)

        AlertDialog.Builder(this)
            .setTitle(header)
            .setView(scroll)
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showAddOrEditTextNoteDialog(
        existing: TextNoteItem?,
        defaultName: String = "",
        initialNoteText: String = ""
    ) {
        ensureDeviceContactsLoadedIfPermitted()
        val initName = existing?.contactName ?: defaultName
        val initBody = existing?.noteText ?: initialNoteText

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 12)
        }

        val etName = EditText(this).apply {
            hint = "الاسم المطلوب (ابحث أو اكتب)"
            setText(initName)
        }

        attachNameAndContactPicker(layout, etName, initName, etPhone = null)

        val etText = EditText(this).apply {
            hint = "اكتب الملاحظة النصية هنا..."
            minLines = 3
            setText(initBody)
        }
        layout.addView(etText)

        if (existing != null) {
            val metaText = if (existing.updatedAt.isNotBlank()) {
                "تاريخ الحفظ: ${existing.createdAt} • معدّلة: ${existing.updatedAt}"
            } else {
                "تاريخ الحفظ: ${existing.createdAt}"
            }
            layout.addView(TextView(this).apply {
                text = metaText
                textSize = 11f
                setPadding(4, 8, 4, 0)
            })
        }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "ملاحظة نصية جديدة" else "تعديل ملاحظة نصية")
            .setView(layout)
            .setPositiveButton("حفظ") { _, _ ->
                val targetName = etName.text.toString().trim()
                val body = etText.text.toString().trim()
                if (targetName.isEmpty() || body.isEmpty()) {
                    Toast.makeText(this, "اختر الاسم واكتب الملاحظة النصية", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val nowStamp = "${currentDayArabic()} ${currentDateFormatted()} • ${currentTimeString()}"
                if (existing == null) {
                    textNotes.add(
                        0,
                        TextNoteItem(
                            id = System.currentTimeMillis().toString(),
                            contactName = targetName,
                            noteText = body,
                            createdAt = nowStamp,
                            updatedAt = ""
                        )
                    )
                } else {
                    val idx = textNotes.indexOfFirst { it.id == existing.id }
                    if (idx >= 0) {
                        textNotes[idx] = existing.copy(
                            contactName = targetName,
                            noteText = body,
                            updatedAt = nowStamp
                        )
                    }
                }
                saveNotesData()
                adapter.notifyDataSetChanged()
                Toast.makeText(this, "تم حفظ الملاحظة لـ: $targetName", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showAddOrEditImageNoteDialog(
        existing: ImageNoteItem?,
        defaultName: String = "",
        initialCaption: String = ""
    ) {
        ensureDeviceContactsLoadedIfPermitted()
        if (existing != null) {
            draftImageNotePath = existing.imagePath
            draftImageNoteUri = if (draftImageNotePath.isNotBlank() && File(draftImageNotePath).exists()) {
                Uri.fromFile(File(draftImageNotePath))
            } else {
                null
            }
        } else if (draftImageNotePath.isBlank() || !File(draftImageNotePath).exists()) {
            draftImageNotePath = ""
            draftImageNoteUri = null
        }

        val initName = existing?.contactName ?: defaultName
        val initCaption = existing?.caption ?: initialCaption

        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 16)
        }

        val btnSelectPhoto = Button(this).apply {
            text = if (existing == null) "1. اختر الصورة لعرضها" else "تغيير الصورة المعروضة"
            setOnClickListener {
                pickImageNoteLauncher.launch(arrayOf("image/*"))
            }
        }

        val tvStatus = TextView(this).apply {
            text = if (draftImageNoteUri != null) "الصورة معروضة أدناه — اختر الاسم المطلوب" else "لم يتم اختيار صورة بعد"
            setPadding(0, 8, 0, 8)
        }

        val ivPhoto = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                560
            ).apply { bottomMargin = 16 }
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = if (draftImageNoteUri != null) View.VISIBLE else View.GONE
            draftImageNoteUri?.let { setImageURI(it) }
        }

        draftImageNotePreview = ivPhoto
        draftImageNoteStatus = tvStatus

        val tvChooseNameLabel = TextView(this).apply {
            text = "2. اختر الاسم المطلوب:"
            setPadding(0, 8, 0, 4)
        }

        val etCustomName = EditText(this).apply {
            hint = "الاسم المطلوب (ابحث في جهات الاتصال أو اكتب)"
            setText(initName)
        }

        val etCaption = EditText(this).apply {
            hint = "الملاحظة أو الوصف (اختياري)"
            setText(initCaption)
        }

        layout.addView(btnSelectPhoto)
        layout.addView(tvStatus)
        layout.addView(ivPhoto)
        layout.addView(tvChooseNameLabel)
        attachNameAndContactPicker(layout, etCustomName, initName, etPhone = null)
        layout.addView(etCaption)

        if (existing != null) {
            val metaText = if (existing.updatedAt.isNotBlank()) {
                "تاريخ الحفظ: ${existing.createdAt} • معدّلة: ${existing.updatedAt}"
            } else {
                "تاريخ الحفظ: ${existing.createdAt}"
            }
            layout.addView(TextView(this).apply {
                text = metaText
                textSize = 11f
                setPadding(4, 8, 4, 0)
            })
        }

        scroll.addView(layout)

        AlertDialog.Builder(this)
            .setTitle("حفظ صورة بالاسم المطلوب")
            .setView(scroll)
            .setPositiveButton("حفظ الصورة") { _, _ ->
                val chosenName = etCustomName.text.toString().trim()
                if (chosenName.isEmpty()) {
                    Toast.makeText(this, "اختر أو اكتب الاسم المطلوب أولاً", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (draftImageNotePath.isEmpty() || !File(draftImageNotePath).exists()) {
                    Toast.makeText(this, "اختر الصورة أولاً ليتم عرضها وحفظها", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val cap = etCaption.text.toString().trim()
                val nowStamp = "${currentDayArabic()} ${currentDateFormatted()} • ${currentTimeString()}"
                if (existing == null) {
                    imageNotes.add(
                        0,
                        ImageNoteItem(
                            id = System.currentTimeMillis().toString(),
                            contactName = chosenName,
                            imagePath = draftImageNotePath,
                            caption = cap,
                            createdAt = nowStamp,
                            updatedAt = ""
                        )
                    )
                } else {
                    val idx = imageNotes.indexOfFirst { it.id == existing.id }
                    if (idx >= 0) {
                        imageNotes[idx] = existing.copy(
                            contactName = chosenName,
                            imagePath = draftImageNotePath,
                            caption = cap,
                            updatedAt = nowStamp
                        )
                    }
                }
                saveNotesData()
                clearDraftImageNote()
                adapter.notifyDataSetChanged()
                Toast.makeText(this, "تم حفظ الصورة لـ: $chosenName", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء") { _, _ ->
                clearDraftImageNote()
            }
            .show()
    }

    private fun clearDraftImageNote() {
        draftImageNotePath = ""
        draftImageNoteUri = null
        draftImageNotePreview = null
        draftImageNoteStatus = null
    }

    private fun showSingleImageNoteDialog(item: ImageNoteItem) {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 20, 28, 12)
        }
        val bodyText = if (item.caption.isNotBlank()) "${item.contactName}\n${item.caption}" else item.contactName
        box.addView(TextView(this).apply {
            text = bodyText
        })
        val dateLine = if (item.updatedAt.isNotBlank()) {
            "تاريخ الحفظ: ${item.createdAt} • معدّلة: ${item.updatedAt}"
        } else {
            "تاريخ الحفظ: ${item.createdAt}"
        }
        box.addView(TextView(this).apply {
            text = dateLine
            textSize = 11f
            setPadding(0, 4, 0, 8)
        })

        val f = File(item.imagePath)
        if (f.exists()) {
            val imgUri = Uri.fromFile(f)
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    920
                ).apply {
                    topMargin = 8
                    bottomMargin = 12
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageURI(imgUri)
                setOnClickListener {
                    showFullScreenImageDialog(item.contactName, imgUri)
                }
            }
            box.addView(iv)

            val btnZoom = Button(this).apply {
                text = "تكبير الصورة بملء الشاشة"
                setOnClickListener {
                    showFullScreenImageDialog(item.contactName, imgUri)
                }
            }
            box.addView(btnZoom)
        } else {
            box.addView(TextView(this).apply { text = "ملف الصورة غير موجود" })
        }
        scroll.addView(box)

        AlertDialog.Builder(this)
            .setTitle(item.contactName)
            .setView(scroll)
            .setPositiveButton("تعديل الاسم / الصورة") { _, _ ->
                showAddOrEditImageNoteDialog(existing = item)
            }
            .setNegativeButton("حذف") { _, _ ->
                imageNotes.removeAll { it.id == item.id }
                try {
                    if (f.exists()) f.delete()
                } catch (_: Exception) {
                }
                saveNotesData()
                adapter.notifyDataSetChanged()
            }
            .setNeutralButton("إغلاق", null)
            .show()
    }

    private fun showFullScreenImageDialog(titleText: String, imageUri: Uri) {
        val dm = resources.displayMetrics
        val bigHeight = (dm.heightPixels * 0.78).toInt().coerceAtLeast(1100)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        val fullLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(8, 12, 8, 12)
        }

        val ivFull = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                bigHeight
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageURI(imageUri)
        }
        fullLayout.addView(ivFull)
        scroll.addView(fullLayout)

        AlertDialog.Builder(this)
            .setTitle(titleText)
            .setView(scroll)
            .setPositiveButton("إغلاق التكبير", null)
            .show()
    }

    private fun safeSetImageUri(imageView: ImageView, uri: Uri) {
        try {
            imageView.setImageURI(uri)
        } catch (_: Exception) {
            imageView.visibility = View.GONE
        }
    }

    private fun isInternetConnected(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } else {
                @Suppress("DEPRECATION")
                val info = cm.activeNetworkInfo
                @Suppress("DEPRECATION")
                info != null && info.isConnected
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun registerNetworkWatcher() {
        try {
            connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        runOnUiThread {
                            try {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                updateStats()
                                refreshPendingButtonText()
                                if (pendingOfflineQueue.isNotEmpty() && !netPromptShown && hasWindowFocus()) {
                                    promptSendPendingOffline()
                                }
                            } catch (_: Exception) {
                            }
                        }
                    }

                    override fun onLost(network: Network) {
                        runOnUiThread {
                            try {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                netPromptShown = false
                                updateStats()
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                networkCallback = cb
                val req = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                connectivityManager?.registerNetworkCallback(req, cb)
            }
        } catch (_: Exception) {
        }
    }

    private fun loadPendingOfflineQueue() {
        pendingOfflineQueue.clear()
        val prefs = getSharedPreferences("wa_pending_offline", Context.MODE_PRIVATE)
        val raw = prefs.getString("queue_json", "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                pendingOfflineQueue.add(
                    PendingOfflineItem(
                        id = obj.optString("id"),
                        contactName = obj.optString("contactName"),
                        phone = obj.optString("phone"),
                        messageText = obj.optString("messageText"),
                        createdAt = obj.optString("createdAt")
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun savePendingOfflineQueue() {
        val arr = JSONArray()
        pendingOfflineQueue.forEach { p ->
            val obj = JSONObject().apply {
                put("id", p.id)
                put("contactName", p.contactName)
                put("phone", p.phone)
                put("messageText", p.messageText)
                put("createdAt", p.createdAt)
            }
            arr.put(obj)
        }
        val prefs = getSharedPreferences("wa_pending_offline", Context.MODE_PRIVATE)
        prefs.edit().putString("queue_json", arr.toString()).apply()
        refreshPendingButtonText()
    }

    private fun enqueuePendingOffline(contactName: String, phone: String, msg: String) {
        if (pendingOfflineQueue.none { it.phone == phone && it.messageText == msg }) {
            pendingOfflineQueue.add(
                PendingOfflineItem(
                    id = System.currentTimeMillis().toString(),
                    contactName = contactName,
                    phone = phone,
                    messageText = msg,
                    createdAt = "${currentDayArabic()} • ${currentTimeString()}"
                )
            )
            savePendingOfflineQueue()
        }
    }

    private fun removePendingItemById(id: String) {
        pendingOfflineQueue.removeAll { it.id == id }
        savePendingOfflineQueue()
        updateStats()
    }

    private fun refreshPendingButtonText() {
        btnPendingNet?.text = "بانتظار النت (${pendingOfflineQueue.size})"
    }

    private fun promptSendPendingOffline() {
        if (pendingOfflineQueue.isEmpty() || !isInternetConnected() || isFinishing || isDestroyed) return
        netPromptShown = true
        val count = pendingOfflineQueue.size
        try {
            AlertDialog.Builder(this)
                .setTitle("عاد الاتصال بالإنترنت")
                .setMessage("لديك $count رسالة/جهة مسجلة أثناء انقطاع النت. هل تريد إرسالها الآن؟")
                .setPositiveButton("إرسال الآن") { _, _ ->
                    netPromptShown = false
                    sendPendingOfflineQueue()
                }
                .setNegativeButton("لاحقاً") { _, _ ->
                    netPromptShown = false
                }
                .show()
        } catch (_: Exception) {
            netPromptShown = false
        }
    }

    private fun sendPendingOfflineQueue() {
        if (pendingOfflineQueue.isEmpty()) {
            Toast.makeText(this, "لا توجد رسائل معلّقة", Toast.LENGTH_SHORT).show()
            return
        }
        val first = pendingOfflineQueue.first()
        removePendingItemById(first.id)
        dispatchToWhatsAppDirect(
            contactName = first.contactName,
            phone = first.phone,
            messageText = first.messageText,
            allowImages = false,
            recordIfOffline = false
        )
    }

    private fun showPendingOfflineDialog() {
        if (pendingOfflineQueue.isEmpty()) {
            Toast.makeText(this, "لا توجد رسائل معلّقة بانتظار الإنترنت", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = pendingOfflineQueue.map { p ->
            val preview = if (p.messageText.isNotBlank()) " — \"${p.messageText}\"" else ""
            "${p.contactName} (${p.createdAt})$preview"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("محفوظة بانتظار الإنترنت (${pendingOfflineQueue.size})")
            .setItems(labels) { _, which ->
                if (which in pendingOfflineQueue.indices) {
                    val p = pendingOfflineQueue[which]
                    removePendingItemById(p.id)
                    dispatchToWhatsAppDirect(
                        contactName = p.contactName,
                        phone = p.phone,
                        messageText = p.messageText,
                        allowImages = false,
                        recordIfOffline = false
                    )
                }
            }
            .setPositiveButton("إرسال الأولى وإزالتها") { _, _ ->
                sendPendingOfflineQueue()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun currentTimeString(): String {
        val sdf = SimpleDateFormat("hh:mm a", Locale("ar"))
        return sdf.format(Date())
    }

    private fun currentDateFormatted(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        return sdf.format(Date())
    }

    private fun formatHourMinute(hour: Int, minute: Int): String {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }
        val sdf = SimpleDateFormat("hh:mm a", Locale("ar"))
        return sdf.format(cal.time)
    }

    private fun currentDayArabic(): String {
        val sdf = SimpleDateFormat("EEEE", Locale("ar"))
        return sdf.format(Date())
    }

    private fun loadScheduleMeta() {
        val prefs = getSharedPreferences("wa_schedule_meta", Context.MODE_PRIVATE)
        prefs.all.forEach { (key, value) ->
            val str = value?.toString().orEmpty()
            val parts = str.split("|")
            if (parts.size >= 3) {
                val pinnedFlag = parts.getOrNull(3)?.equals("1") == true
                scheduleMetaMap[key] = ScheduleMeta(
                    day = parts[0].ifBlank { "الكل" },
                    repeat = parts[1].ifBlank { "مرة واحدة" },
                    scheduledTime = parts[2],
                    isPinned = pinnedFlag
                )
            }
        }
    }

    private fun saveScheduleMeta(contactId: String, meta: ScheduleMeta) {
        scheduleMetaMap[contactId] = meta
        val prefs = getSharedPreferences("wa_schedule_meta", Context.MODE_PRIVATE)
        val pinBit = if (meta.isPinned) "1" else "0"
        prefs.edit()
            .putString(contactId, "${meta.day}|${meta.repeat}|${meta.scheduledTime}|$pinBit")
            .apply()
    }

    private fun getMetaFor(contactId: String): ScheduleMeta {
        return scheduleMetaMap.getOrPut(contactId) {
            ScheduleMeta(day = currentDayArabic(), repeat = "مرة واحدة", scheduledTime = "", isPinned = false)
        }
    }

    private fun sortContactsWithPinnedFirst(list: List<ContactItem>): List<ContactItem> {
        return list.sortedByDescending { if (getMetaFor(it.id).isPinned) 1 else 0 }
    }

    private fun loadMessageSchedules() {
        messageSchedules.clear()
        val prefs = getSharedPreferences("wa_msg_schedules", Context.MODE_PRIVATE)
        val raw = prefs.getString("items_json", "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                messageSchedules.add(
                    ScheduledMessageItem(
                        id = obj.optString("id"),
                        contactName = obj.optString("contactName"),
                        phone = obj.optString("phone"),
                        messageText = obj.optString("messageText"),
                        day = obj.optString("day", "الكل"),
                        timeFormatted = obj.optString("timeFormatted", ""),
                        hourOfDay = obj.optInt("hourOfDay", 9),
                        minute = obj.optInt("minute", 0),
                        repeat = obj.optString("repeat", "مرة واحدة"),
                        isActive = obj.optBoolean("isActive", true)
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun saveMessageSchedules() {
        val arr = JSONArray()
        messageSchedules.forEach { item ->
            val obj = JSONObject().apply {
                put("id", item.id)
                put("contactName", item.contactName)
                put("phone", item.phone)
                put("messageText", item.messageText)
                put("day", item.day)
                put("timeFormatted", item.timeFormatted)
                put("hourOfDay", item.hourOfDay)
                put("minute", item.minute)
                put("repeat", item.repeat)
                put("isActive", item.isActive)
            }
            arr.put(obj)
        }
        val prefs = getSharedPreferences("wa_msg_schedules", Context.MODE_PRIVATE)
        prefs.edit().putString("items_json", arr.toString()).apply()
    }

    private fun scheduleSystemAlarm(item: ScheduledMessageItem) {
        if (!item.isActive) return
        try {
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return

            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, item.hourOfDay)
                set(Calendar.MINUTE, item.minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }

            val intent = Intent(this, ScheduleAlarmReceiver::class.java).apply {
                putExtra("extra_title", "رسالة مجدولة: ${item.contactName}")
                putExtra("extra_body", "${item.timeFormatted} • ${item.repeat}")
            }

            val reqCode = (item.id.hashCode() and 0x7fffffff)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(
                this,
                reqCode,
                intent,
                flags
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    cal.timeInMillis,
                    pendingIntent
                )
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pendingIntent)
            }
        } catch (_: Exception) {
        }
    }

    private fun executeScheduledItem(item: ScheduledMessageItem) {
        try {
            if (item.repeat == "مرة واحدة") {
                item.isActive = false
            }
            saveMessageSchedules()
            if (item.isActive) {
                scheduleSystemAlarm(item)
            }
            refreshScheduleButtonText()
            updateStats()

            dispatchToWhatsAppDirect(
                contactName = item.contactName,
                phone = item.phone,
                messageText = item.messageText,
                allowImages = false,
                recordIfOffline = true
            )
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر إرسال المجدولة: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkDueSchedulesOnOpen() {
        try {
            val nowCal = Calendar.getInstance()
            val nowMinutes = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)
            val todayAr = currentDayArabic()

            val dueItems = messageSchedules.filter { sched ->
                if (!sched.isActive) return@filter false
                val dayMatches = sched.day == "الكل" || sched.day == todayAr || sched.repeat == "يومي"
                val schedMinutes = sched.hourOfDay * 60 + sched.minute
                dayMatches && schedMinutes <= nowMinutes
            }

            if (dueItems.isNotEmpty() && !isFinishing) {
                val firstDue = dueItems.first()
                val msgPreview = if (firstDue.messageText.isNotBlank()) "\nالرسالة: ${firstDue.messageText}" else ""
                AlertDialog.Builder(this)
                    .setTitle("رسالة مجدولة مستحقة")
                    .setMessage("الجهة: ${firstDue.contactName}\nالوقت: ${firstDue.timeFormatted} • ${firstDue.repeat}$msgPreview\n\nسيتم فتح محادثة الشخص في واتساب.")
                    .setPositiveButton("فتح وإرسال الآن") { _, _ ->
                        executeScheduledItem(firstDue)
                    }
                    .setNegativeButton("لاحقاً", null)
                    .show()
            }
        } catch (_: Exception) {
        }
    }

    private fun makeRowButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 12f
            setPadding(8, 6, 8, 6)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(3, 3, 3, 3)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun bindViews() {
        rootLayout = findViewById<View>(android.R.id.content) as ViewGroup
        etSearch = findViewById(R.id.etSearch)
        spCategory = findViewById(R.id.spCategory)
        etCountryCode = findViewById(R.id.etCountryCode)
        etMessage = findViewById(R.id.etMessage)
        ivPreview = findViewById(R.id.ivPreview)
        tvImageName = findViewById(R.id.tvImageName)
        btnPickImage = findViewById(R.id.btnPickImage)
        btnClearImage = findViewById(R.id.btnClearImage)
        cbBusiness = findViewById(R.id.cbBusiness)
        btnSendNext = findViewById(R.id.btnSendNext)
        btnSelectAll = findViewById(R.id.btnSelectAll)
        btnAddContact = findViewById(R.id.btnAddContact)
        btnBackup = findViewById(R.id.btnBackup)
        rvContacts = findViewById(R.id.rvContacts)
        tvStats = findViewById(R.id.tvStats)

        findAndStyleBrandTitle(rootLayout)

        btnAddContact.text = "+ إضافة اسم"
        btnBackup.text = "نسخ/استيراد"
        btnSelectAll.text = "تحديد الكل"
        btnSendNext.text = "إرسال واتس"

        (btnSendNext.parent as? ViewGroup)?.let { sendParent ->
            val catBtn = Button(this).apply {
                text = "التصنيف"
                textSize = 12f
                setOnClickListener {
                    showCategoryManagementDialog()
                }
            }
            sendParent.addView(catBtn)
            btnCategoryQuick = catBtn
        }

        (etSearch.parent as? ViewGroup)?.let { searchParent ->
            val suggestBtn = Button(this).apply {
                text = "مقترحات"
                textSize = 12f
                setOnClickListener {
                    openSearchSuggestionsDialog()
                }
            }
            searchParent.addView(suggestBtn)
            btnSearchSuggest = suggestBtn
        }

        (spCategory.parent as? ViewGroup)?.let { catParent ->
            val daySpinner = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    dayFilterOptions
                )
            }
            catParent.addView(daySpinner)
            spDayFilter = daySpinner
        }

        val oldRow = btnBackup.parent as? ViewGroup
        val grandParent = oldRow?.parent as? ViewGroup
        if (oldRow != null && grandParent != null) {
            val rowIndex = grandParent.indexOfChild(oldRow)
            oldRow.removeAllViews()
            grandParent.removeView(oldRow)

            val buttonsContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val row1 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val addBtn = makeRowButton("+ إضافة اسم") {
                openAddContactWithDeviceSuggestions()
            }
            val savedBtn = makeRowButton("الأسماء (${allContacts.size})") {
                showSavedContactsDialog()
            }
            val backupBtn = makeRowButton("نسخ/استيراد") {
                showBackupMenu()
            }
            row1.addView(addBtn)
            row1.addView(savedBtn)
            row1.addView(backupBtn)

            val row2 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val notesBtn = makeRowButton("الملاحظات (${textNotes.size + imageNotes.size})") {
                showNotesHubDialog()
            }
            val pendingBtn = makeRowButton("بانتظار النت (${pendingOfflineQueue.size})") {
                showPendingOfflineDialog()
            }
            val schedBtn = makeRowButton("الجدول (${messageSchedules.count { it.isActive }})") {
                showSchedulesManagerDialog()
            }
            val darkBtn = makeRowButton(if (isDarkMode) "الوضع النهاري" else "الوضع الليلي") {
                isDarkMode = !isDarkMode
                saveDarkModePref(isDarkMode)
                applyThemeMode()
            }
            row2.addView(notesBtn)
            row2.addView(pendingBtn)
            row2.addView(schedBtn)
            row2.addView(darkBtn)

            buttonsContainer.addView(row1)
            buttonsContainer.addView(row2)
            grandParent.addView(buttonsContainer, rowIndex)

            btnAddContact = addBtn
            btnSavedContactsView = savedBtn
            btnBackup = backupBtn
            btnNotes = notesBtn
            btnPendingNet = pendingBtn
            btnSchedule = schedBtn
            btnDarkMode = darkBtn
        }
    }

    private fun refreshScheduleButtonText() {
        btnSchedule?.text = "الجدول (${messageSchedules.count { it.isActive }})"
    }

    private fun loadDarkModePref(): Boolean {
        val prefs = getSharedPreferences("wa_standalone_prefs", Context.MODE_PRIVATE)
        return prefs.getBoolean("dark_mode", false)
    }

    private fun saveDarkModePref(enabled: Boolean) {
        val prefs = getSharedPreferences("wa_standalone_prefs", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("dark_mode", enabled).apply()
    }

    private fun applyThemeMode() {
        btnDarkMode?.text = if (isDarkMode) "الوضع النهاري" else "الوضع الليلي"
        refreshScheduleButtonText()
        refreshPendingButtonText()
        refreshNotesButtonText()
        refreshSavedContactsButtonText()
        val bgMain = if (isDarkMode) Color.parseColor("#121212") else Color.parseColor("#FFFFFF")
        val surfaceBg = if (isDarkMode) Color.parseColor("#1E1E1E") else Color.parseColor("#F5F5F5")
        val textPrimary = if (isDarkMode) Color.parseColor("#EAEAEA") else Color.parseColor("#111111")
        val textHint = if (isDarkMode) Color.parseColor("#9E9E9E") else Color.parseColor("#757575")
        val btnBg = if (isDarkMode) Color.parseColor("#2A2A2A") else Color.parseColor("#E0E0E0")

        applyThemeRecursive(rootLayout, bgMain, surfaceBg, textPrimary, textHint, btnBg)
        tvBrandTitle?.let { styleBrandTitleView(it) }
        adapter.notifyDataSetChanged()
    }

    private fun applyThemeRecursive(
        view: View,
        bgMain: Int,
        surfaceBg: Int,
        textPrimary: Int,
        textHint: Int,
        btnBg: Int
    ) {
        when (view) {
            is Button -> {
                view.setBackgroundColor(btnBg)
                view.setTextColor(textPrimary)
            }
            is EditText -> {
                view.setBackgroundColor(surfaceBg)
                view.setTextColor(textPrimary)
                view.setHintTextColor(textHint)
            }
            is CheckBox -> {
                view.setTextColor(textPrimary)
            }
            is TextView -> {
                view.setTextColor(textPrimary)
            }
            is ViewGroup -> {
                if (view.parent == null || view.id == android.R.id.content) {
                    view.setBackgroundColor(bgMain)
                }
                for (i in 0 until view.childCount) {
                    applyThemeRecursive(view.getChildAt(i), bgMain, surfaceBg, textPrimary, textHint, btnBg)
                }
            }
        }
    }

    private fun setupData() {
        etCountryCode.setText(LocalStorageHelper.loadCountryCode(this))
        allContacts.clear()
        allContacts.addAll(LocalStorageHelper.loadContacts(this))

        adapter = ContactAdapter(
            items = filteredContacts,
            onSendClick = { contact ->
                stopBatchSending()
                sendSingleContact(contact)
            },
            onEditClick = { contact ->
                showEditContactDialog(contact)
            }
        )
        rvContacts.layoutManager = LinearLayoutManager(this)
        rvContacts.adapter = adapter

        refreshCategories()
        applyFilter()
        refreshScheduleButtonText()
        refreshPendingButtonText()
        refreshNotesButtonText()
        refreshSavedContactsButtonText()
    }

    private fun setupListeners() {
        etCountryCode.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                LocalStorageHelper.saveCountryCode(this@MainActivity, s?.toString() ?: "967")
            }
        })

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                applyFilter()
            }
        })

        spCategory.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!isRefreshingCategories) applyFilter()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spDayFilter?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                applyFilter()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnPickImage.setOnClickListener {
            pickImagesLauncher.launch(arrayOf("image/*"))
        }

        btnClearImage.setOnClickListener {
            selectedImageUris.clear()
            ivPreview.setImageDrawable(null)
            ivPreview.visibility = View.GONE
            btnClearImage.visibility = View.GONE
            tvImageName.text = "بدون صورة مرفقة"
            adapter.notifyDataSetChanged()
        }

        btnSelectAll.setOnClickListener {
            val allSelected = filteredContacts.isNotEmpty() && filteredContacts.all { it.isSelected }
            val nowTime = currentTimeString()
            val today = currentDayArabic()
            filteredContacts.forEach { item ->
                item.isSelected = !allSelected
                if (item.isSelected) {
                    val meta = getMetaFor(item.id)
                    if (meta.scheduledTime.isBlank()) {
                        meta.scheduledTime = nowTime
                    }
                    if (meta.day == "الكل") {
                        meta.day = today
                    }
                    saveScheduleMeta(item.id, meta)
                }
            }
            LocalStorageHelper.saveContacts(this, allContacts)
            adapter.notifyDataSetChanged()
            updateStats()
        }

        btnSendNext.setOnClickListener {
            if (isBatchRunning) {
                stopBatchSending()
                Toast.makeText(this, "تم إيقاف الإرسال الجماعي", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val checkedContacts = filteredContacts.filter { it.isSelected }
            if (checkedContacts.isEmpty()) {
                Toast.makeText(this, "أشّر على الأسماء المطلوبة للإرسال الجماعي أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            batchQueue.clear()
            batchQueue.addAll(checkedContacts)
            batchIndex = 0
            isBatchRunning = true
            sendNextInBatch()
        }

        btnAddContact.setOnClickListener {
            openAddContactWithDeviceSuggestions()
        }

        btnBackup.setOnClickListener {
            showBackupMenu()
        }
    }

    private fun showSchedulesManagerDialog() {
        val actions = arrayOf(
            "+ جدولة رسالة من جهات الاتصال المحفوظة (${allContacts.size})",
            "عرض / تعديل / إرسال الرسائل المجدولة (${messageSchedules.size})"
        )
        AlertDialog.Builder(this)
            .setTitle("جدولة الرسائل وجهات الاتصال")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> showAddScheduleDialog()
                    1 -> showScheduledListDialog()
                }
            }
            .show()
    }

    private fun showAddScheduleDialog() {
        try {
            ensureDeviceContactsLoadedIfPermitted()

            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 24, 40, 12)
            }

            val etName = EditText(this).apply {
                hint = "اسم الجهة"
            }
            val etPhone = EditText(this).apply {
                hint = "رقم الهاتف"
            }
            val etMsg = EditText(this).apply {
                hint = "نص الرسالة المجدولة (يُتجاهل إذا أرفقت صوراً)"
                setText(etMessage.text.toString())
            }

            attachNameAndContactPicker(layout, etName, "", etPhone = etPhone)

            val spDay = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, daysList)
                val idx = daysList.indexOf(currentDayArabic())
                if (idx >= 0) setSelection(idx)
            }

            val spRepeat = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, repeatList)
            }

            val nowCal = Calendar.getInstance()
            var pickedHour = nowCal.get(Calendar.HOUR_OF_DAY)
            var pickedMinute = (nowCal.get(Calendar.MINUTE) + 5) % 60

            val btnPickTime = Button(this).apply {
                text = "اختيار الوقت: ${formatHourMinute(pickedHour, pickedMinute)}"
                setOnClickListener {
                    TimePickerDialog(
                        this@MainActivity,
                        { _, h, m ->
                            pickedHour = h
                            pickedMinute = m
                            text = "اختيار الوقت: ${formatHourMinute(pickedHour, pickedMinute)}"
                        },
                        pickedHour,
                        pickedMinute,
                        false
                    ).show()
                }
            }

            layout.addView(etPhone)
            layout.addView(etMsg)
            layout.addView(TextView(this).apply { text = "اليوم:" })
            layout.addView(spDay)
            layout.addView(TextView(this).apply { text = "التكرار:" })
            layout.addView(spRepeat)
            layout.addView(btnPickTime)

            AlertDialog.Builder(this)
                .setTitle("جدولة رسالة من جهات الاتصال")
                .setView(layout)
                .setPositiveButton("حفظ الجدول") { _, _ ->
                    try {
                        val name = etName.text.toString().trim().ifEmpty { "جهة مجدولة" }
                        val phone = WhatsAppShareHelper.formatPhone(
                            etPhone.text.toString(),
                            etCountryCode.text.toString().ifBlank { "967" }
                        )
                        if (phone.isEmpty()) {
                            Toast.makeText(this, "اختر جهة اتصال أو أدخل رقم الهاتف أولاً", Toast.LENGTH_SHORT).show()
                            return@setPositiveButton
                        }
                        val item = ScheduledMessageItem(
                            id = System.currentTimeMillis().toString(),
                            contactName = name,
                            phone = phone,
                            messageText = etMsg.text.toString(),
                            day = spDay.selectedItem?.toString() ?: "الكل",
                            timeFormatted = formatHourMinute(pickedHour, pickedMinute),
                            hourOfDay = pickedHour,
                            minute = pickedMinute,
                            repeat = spRepeat.selectedItem?.toString() ?: "مرة واحدة",
                            isActive = true
                        )
                        messageSchedules.add(item)
                        saveMessageSchedules()
                        scheduleSystemAlarm(item)
                        refreshScheduleButtonText()
                        updateStats()
                        Toast.makeText(this, "تمت جدولة الرسالة لـ $name (${item.day} • ${item.timeFormatted})", Toast.LENGTH_SHORT).show()
                    } catch (ex: Exception) {
                        Toast.makeText(this, "خطأ أثناء حفظ الجدول: ${ex.message}", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("إلغاء", null)
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر فتح نافذة الجدولة: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showEditScheduleDialog(item: ScheduledMessageItem, index: Int) {
        try {
            ensureDeviceContactsLoadedIfPermitted()
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 24, 40, 12)
            }

            val etName = EditText(this).apply {
                hint = "اسم الجهة"
                setText(item.contactName)
            }
            val etPhone = EditText(this).apply {
                hint = "رقم الهاتف"
                setText(item.phone)
            }
            val etMsg = EditText(this).apply {
                hint = "محتوى الرسالة المجدولة"
                setText(item.messageText)
                minLines = 2
            }

            attachNameAndContactPicker(layout, etName, item.contactName, etPhone = etPhone)

            val spDay = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, daysList)
                val idx = daysList.indexOf(item.day)
                if (idx >= 0) setSelection(idx)
            }

            val spRepeat = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, repeatList)
                val idx = repeatList.indexOf(item.repeat)
                if (idx >= 0) setSelection(idx)
            }

            var pickedHour = item.hourOfDay
            var pickedMinute = item.minute

            val btnPickTime = Button(this).apply {
                text = "اختيار الوقت: ${formatHourMinute(pickedHour, pickedMinute)}"
                setOnClickListener {
                    TimePickerDialog(
                        this@MainActivity,
                        { _, h, m ->
                            pickedHour = h
                            pickedMinute = m
                            text = "اختيار الوقت: ${formatHourMinute(pickedHour, pickedMinute)}"
                        },
                        pickedHour,
                        pickedMinute,
                        false
                    ).show()
                }
            }

            layout.addView(etPhone)
            layout.addView(TextView(this).apply { text = "محتوى الرسالة:" })
            layout.addView(etMsg)
            layout.addView(TextView(this).apply { text = "اليوم:" })
            layout.addView(spDay)
            layout.addView(TextView(this).apply { text = "التكرار:" })
            layout.addView(spRepeat)
            layout.addView(btnPickTime)

            AlertDialog.Builder(this)
                .setTitle("تعديل الرسالة المجدولة")
                .setView(layout)
                .setPositiveButton("حفظ التعديل") { _, _ ->
                    try {
                        val newName = etName.text.toString().trim().ifEmpty { item.contactName }
                        val newPhone = WhatsAppShareHelper.formatPhone(
                            etPhone.text.toString(),
                            etCountryCode.text.toString().ifBlank { "967" }
                        ).ifEmpty { item.phone }
                        val updated = item.copy(
                            contactName = newName,
                            phone = newPhone,
                            messageText = etMsg.text.toString(),
                            day = spDay.selectedItem?.toString() ?: item.day,
                            repeat = spRepeat.selectedItem?.toString() ?: item.repeat,
                            hourOfDay = pickedHour,
                            minute = pickedMinute,
                            timeFormatted = formatHourMinute(pickedHour, pickedMinute),
                            isActive = true
                        )
                        if (index in messageSchedules.indices) {
                            messageSchedules[index] = updated
                        }
                        saveMessageSchedules()
                        scheduleSystemAlarm(updated)
                        refreshScheduleButtonText()
                        Toast.makeText(this, "تم تحديث الرسالة المجدولة", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {
                    }
                }
                .setNegativeButton("إلغاء", null)
                .show()
        } catch (_: Exception) {
        }
    }

    private fun showScheduledListDialog() {
        if (messageSchedules.isEmpty()) {
            Toast.makeText(this, "لا توجد رسائل مجدولة حالياً", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = messageSchedules.map { s ->
            val state = if (s.isActive) "نشط" else "متوقف"
            val content = if (s.messageText.isNotBlank()) "\nالرسالة: ${s.messageText}" else "\nالرسالة: (بدون نص)"
            "${s.contactName} | ${s.day} • ${s.timeFormatted} • ${s.repeat} ($state)$content"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("الرسائل المجدولة (اضغط لتعديل أو إرسال)")
            .setItems(labels) { _, which ->
                if (which !in messageSchedules.indices) return@setItems
                val target = messageSchedules[which]
                val opts = arrayOf(
                    "تعديل الرسالة والوقت",
                    "إرسال الآن إلى واتساب",
                    if (target.isActive) "إيقاف التفعيل" else "تفعيل الجدول",
                    "حذف من الجدول"
                )
                AlertDialog.Builder(this)
                    .setTitle(target.contactName)
                    .setItems(opts) { _, optIdx ->
                        when (optIdx) {
                            0 -> showEditScheduleDialog(target, which)
                            1 -> executeScheduledItem(target)
                            2 -> {
                                target.isActive = !target.isActive
                                saveMessageSchedules()
                                if (target.isActive) scheduleSystemAlarm(target)
                                refreshScheduleButtonText()
                            }
                            3 -> {
                                messageSchedules.removeAt(which)
                                saveMessageSchedules()
                                refreshScheduleButtonText()
                            }
                        }
                    }
                    .show()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun dispatchToWhatsAppDirect(
        contactName: String,
        phone: String,
        messageText: String,
        allowImages: Boolean,
        recordIfOffline: Boolean = true
    ) {
        try {
            if (recordIfOffline && !isInternetConnected()) {
                enqueuePendingOffline(contactName, phone, messageText)
            }

            val tempContact = ContactItem(
                id = System.currentTimeMillis().toString(),
                name = contactName,
                phone = phone,
                category = "مجدول",
                isSent = true
            )

            val hasImages = allowImages && selectedImageUris.isNotEmpty()
            val textToSend = if (hasImages) "" else messageText

            if (hasImages && selectedImageUris.size == 1) {
                try {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "image/*"
                        putExtra(Intent.EXTRA_STREAM, selectedImageUris.first())
                        val cleanDigits = phone.filter { it.isDigit() }
                        if (cleanDigits.isNotEmpty()) {
                            putExtra("jid", "$cleanDigits@s.whatsapp.net")
                        }
                        setPackage(if (cbBusiness.isChecked) "com.whatsapp.w4b" else "com.whatsapp")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(shareIntent)
                    return
                } catch (_: Exception) {
                }
            } else if (hasImages && selectedImageUris.size > 1) {
                try {
                    val multiIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = "image/*"
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(selectedImageUris))
                        val cleanDigits = phone.filter { it.isDigit() }
                        if (cleanDigits.isNotEmpty()) {
                            putExtra("jid", "$cleanDigits@s.whatsapp.net")
                        }
                        setPackage(if (cbBusiness.isChecked) "com.whatsapp.w4b" else "com.whatsapp")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(multiIntent)
                    return
                } catch (_: Exception) {
                }
            }

            WhatsAppShareHelper.sendToContact(
                context = this,
                contact = tempContact,
                countryCode = etCountryCode.text.toString().ifBlank { "967" },
                messageTemplate = textToSend,
                imageUri = if (allowImages) selectedImageUris.firstOrNull() else null,
                useBusinessApp = cbBusiness.isChecked
            )
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر فتح محادثة واتساب لهذا الرقم", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendNextInBatch() {
        if (!isBatchRunning || batchIndex >= batchQueue.size) {
            stopBatchSending()
            Toast.makeText(this, "اكتمل الإرسال الجماعي", Toast.LENGTH_SHORT).show()
            return
        }
        val currentNumber = batchIndex + 1
        val totalNumber = batchQueue.size
        val current = batchQueue[batchIndex]
        batchIndex++
        Toast.makeText(this, "إرسال جماعي ($currentNumber من $totalNumber): ${current.name}", Toast.LENGTH_SHORT).show()
        sendSingleContact(current)
    }

    private fun stopBatchSending() {
        isBatchRunning = false
        batchQueue.clear()
        batchIndex = 0
        batchHandler.removeCallbacksAndMessages(null)
    }

    private fun sendSingleContact(contact: ContactItem) {
        try {
            val meta = getMetaFor(contact.id)
            meta.scheduledTime = currentTimeString()
            if (meta.day == "الكل") {
                meta.day = currentDayArabic()
            }
            saveScheduleMeta(contact.id, meta)

            val hasImages = selectedImageUris.isNotEmpty()
            val textToSend = if (hasImages) "" else etMessage.text.toString()

            contact.isSent = true
            LocalStorageHelper.saveContacts(this, allContacts)
            adapter.notifyDataSetChanged()
            updateStats()

            dispatchToWhatsAppDirect(
                contactName = contact.name,
                phone = contact.phone,
                messageText = textToSend,
                allowImages = true,
                recordIfOffline = true
            )
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر إرسال الرسالة لـ ${contact.name}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAddContactWithDeviceSuggestions() {
        runWithDeviceContacts {
            showAddContactDialog()
        }
    }

    private fun loadDeviceContacts() {
        deviceContactsCache.clear()
        val grouped = linkedMapOf<String, MutableSet<String>>()

        try {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val phoneIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                if (nameIdx >= 0 && phoneIdx >= 0) {
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameIdx)?.trim().orEmpty()
                        val rawPhone = cursor.getString(phoneIdx)?.trim().orEmpty()
                        if (name.isNotEmpty() && rawPhone.isNotEmpty()) {
                            val set = grouped.getOrPut(name) { linkedSetOf() }
                            set.add(rawPhone)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        grouped.forEach { (name, phones) ->
            deviceContactsCache.add(DeviceContactEntry(name = name, phones = phones.toList()))
        }
    }

    private fun existingCategoriesList(): List<String> {
        val set = linkedSetOf("عام")
        allContacts.map { it.category.trim() }
            .filter { it.isNotEmpty() }
            .sorted()
            .forEach { set.add(it) }
        return set.toList()
    }

    private fun attachCategoryPicker(
        parentLayout: LinearLayout,
        etCat: EditText,
        initialCategory: String
    ) {
        val existingCats = existingCategoriesList()
        val spinnerChoices = mutableListOf("اختر تصنيفاً موجوداً...")
        spinnerChoices.addAll(existingCats)
        spinnerChoices.add("+ تصنيف جديد...")

        val spCatPicker = Spinner(this)
        spCatPicker.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            spinnerChoices
        )

        val matchedIndex = spinnerChoices.indexOfFirst {
            it.equals(initialCategory, ignoreCase = true)
        }
        if (matchedIndex > 0) {
            spCatPicker.setSelection(matchedIndex)
        }

        var updatingFromSpinner = false
        spCatPicker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                if (updatingFromSpinner) return
                when (position) {
                    0 -> Unit
                    spinnerChoices.lastIndex -> {
                        etCat.setText("")
                        etCat.requestFocus()
                    }
                    else -> {
                        etCat.setText(spinnerChoices[position])
                        etCat.setSelection(etCat.text.length)
                    }
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        etCat.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val txt = s?.toString()?.trim().orEmpty()
                val idx = spinnerChoices.indexOfFirst { item ->
                    val itemIdx = spinnerChoices.indexOf(item)
                    itemIdx > 0 && itemIdx < spinnerChoices.lastIndex && item.equals(txt, ignoreCase = true)
                }
                updatingFromSpinner = true
                if (idx > 0) {
                    spCatPicker.setSelection(idx)
                } else {
                    spCatPicker.setSelection(0)
                }
                updatingFromSpinner = false
            }
        })

        parentLayout.addView(spCatPicker)
        parentLayout.addView(etCat)
    }

    private fun attachDayAndRepeatPickers(
        parentLayout: LinearLayout,
        initialDay: String,
        initialRepeat: String,
        initialTime: String,
        initialPinned: Boolean
    ): Pair<Spinner, Spinner> {
        val tvDayLabel = TextView(this).apply { text = "اليوم:" }
        val spDay = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, daysList)
            val idx = daysList.indexOf(initialDay)
            if (idx >= 0) setSelection(idx)
        }

        val tvRepeatLabel = TextView(this).apply { text = "التكرار:" }
        val spRepeat = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, repeatList)
            val idx = repeatList.indexOf(initialRepeat)
            if (idx >= 0) setSelection(idx)
        }

        val tvTimeInfo = TextView(this).apply {
            text = if (initialTime.isNotBlank()) "الوقت المسجل: $initialTime" else "الوقت: يتم تسجيله تلقائياً"
        }

        parentLayout.addView(tvDayLabel)
        parentLayout.addView(spDay)
        parentLayout.addView(tvRepeatLabel)
        parentLayout.addView(spRepeat)
        parentLayout.addView(tvTimeInfo)
        return Pair(spDay, spRepeat)
    }

    private fun showAddContactDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 12)
        }

        val etName = EditText(this).apply {
            hint = "الاسم"
        }
        val etPhone = EditText(this).apply {
            hint = "رقم الهاتف (مثال: 77xxxxxxx)"
        }
        val etCat = EditText(this).apply {
            hint = "التصنيف (اختر أو اكتب تصنيفاً جديداً)"
            setText("عام")
        }
        val cbPin = CheckBox(this).apply {
            text = "تثبيت الاسم في البداية"
            isChecked = false
        }

        attachNameAndContactPicker(layout, etName, "", etPhone = etPhone)
        layout.addView(etPhone)
        attachCategoryPicker(layout, etCat, "عام")
        layout.addView(cbPin)
        val (spDay, spRepeat) = attachDayAndRepeatPickers(layout, currentDayArabic(), "مرة واحدة", "", cbPin.isChecked)

        AlertDialog.Builder(this)
            .setTitle("إضافة جهة اتصال وتصنيفها")
            .setView(layout)
            .setPositiveButton("حفظ") { _, _ ->
                val name = etName.text.toString().trim()
                val phone = WhatsAppShareHelper.formatPhone(
                    etPhone.text.toString(),
                    etCountryCode.text.toString().ifBlank { "967" }
                )
                val cat = etCat.text.toString().trim().ifEmpty { "عام" }
                if (name.isNotEmpty() && phone.isNotEmpty()) {
                    val newId = System.currentTimeMillis().toString()
                    allContacts.add(
                        0,
                        ContactItem(
                            id = newId,
                            name = name,
                            phone = phone,
                            category = cat,
                            isSelected = true
                        )
                    )
                    saveScheduleMeta(
                        newId,
                        ScheduleMeta(
                            day = spDay.selectedItem?.toString() ?: currentDayArabic(),
                            repeat = spRepeat.selectedItem?.toString() ?: "مرة واحدة",
                            scheduledTime = currentTimeString(),
                            isPinned = cbPin.isChecked
                        )
                    )
                    LocalStorageHelper.saveContacts(this, allContacts)
                    etSearch.setText("")
                    spDayFilter?.setSelection(0)
                    refreshCategories()
                    spCategory.setSelection(0)
                    applyFilter()
                    Toast.makeText(this, "تم حفظ $name وظهوره في القائمة", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showEditContactDialog(contact: ContactItem) {
        ensureDeviceContactsLoadedIfPermitted()
        val meta = getMetaFor(contact.id)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 12)
        }

        val etName = EditText(this).apply {
            hint = "الاسم"
            setText(contact.name)
        }
        val etPhone = EditText(this).apply {
            hint = "رقم الهاتف"
            setText(contact.phone)
        }
        val etCat = EditText(this).apply {
            hint = "التصنيف (اختر أو اكتب تصنيفاً جديداً)"
            setText(contact.category)
        }
        val cbPin = CheckBox(this).apply {
            text = "تثبيت الاسم في البداية"
            isChecked = meta.isPinned
        }

        attachNameAndContactPicker(layout, etName, contact.name, etPhone = etPhone)
        layout.addView(etPhone)
        attachCategoryPicker(layout, etCat, contact.category)
        layout.addView(cbPin)
        val (spDay, spRepeat) = attachDayAndRepeatPickers(layout, meta.day, meta.repeat, meta.scheduledTime, meta.isPinned)

        val btnOpenNotesForContact = Button(this).apply {
            val tCount = textNotes.count { it.contactName.equals(contact.name.trim(), ignoreCase = true) }
            val iCount = imageNotes.count { it.contactName.equals(contact.name.trim(), ignoreCase = true) }
            text = "ملاحظات الاسم (نص: $tCount | صور: $iCount)"
            setOnClickListener {
                showNotesHubDialog(preselectedName = contact.name)
            }
        }
        layout.addView(btnOpenNotesForContact)

        AlertDialog.Builder(this)
            .setTitle("تعديل جهة الاتصال والتصنيف والجدولة")
            .setView(layout)
            .setPositiveButton("تحديث") { _, _ ->
                val newName = etName.text.toString().trim()
                val newPhone = WhatsAppShareHelper.formatPhone(
                    etPhone.text.toString(),
                    etCountryCode.text.toString().ifBlank { "967" }
                )
                val newCat = etCat.text.toString().trim().ifEmpty { "عام" }
                if (newName.isNotEmpty() && newPhone.isNotEmpty()) {
                    val index = allContacts.indexOfFirst { it.id == contact.id }
                    val updatedItem = ContactItem(
                        id = contact.id,
                        name = newName,
                        phone = newPhone,
                        category = newCat,
                        isSelected = contact.isSelected,
                        isSent = contact.isSent
                    )
                    if (index >= 0) {
                        allContacts[index] = updatedItem
                    }
                    saveScheduleMeta(
                        contact.id,
                        ScheduleMeta(
                            day = spDay.selectedItem?.toString() ?: meta.day,
                            repeat = spRepeat.selectedItem?.toString() ?: meta.repeat,
                            scheduledTime = meta.scheduledTime.ifBlank { currentTimeString() },
                            isPinned = cbPin.isChecked
                        )
                    )
                    LocalStorageHelper.saveContacts(this, allContacts)
                    refreshCategories()
                    applyFilter()
                    Toast.makeText(this, "تم تحديث البيانات", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showPhoneChooserDialog(
        contactName: String,
        phones: List<String>,
        onPhoneSelected: (String) -> Unit
    ) {
        val items = phones.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("اختر رقماً لـ: $contactName")
            .setItems(items) { _, which ->
                onPhoneSelected(items[which])
            }
            .show()
    }

    private fun refreshCategories() {
        isRefreshingCategories = true
        val previousSelection = spCategory.selectedItem?.toString() ?: "الكل"
        val cats = mutableListOf("الكل")
        cats.addAll(
            allContacts.map { it.category.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
        )
        val catAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, cats)
        spCategory.adapter = catAdapter

        val restoredIndex = cats.indexOf(previousSelection)
        if (restoredIndex >= 0) {
            spCategory.setSelection(restoredIndex)
        }
        isRefreshingCategories = false
    }

    private fun matchesSelectedDayFilter(contact: ContactItem): Boolean {
        val selectedDayOption = spDayFilter?.selectedItem?.toString() ?: "عرض: كل الأيام"
        if (selectedDayOption == "عرض: كل الأيام") return true

        val meta = getMetaFor(contact.id)
        val targetDay = if (selectedDayOption == "عرض: اليوم الحالي") {
            currentDayArabic()
        } else {
            selectedDayOption
        }

        return meta.repeat == "يومي" || meta.day == "الكل" || meta.day == targetDay
    }

    private fun applyFilter() {
        val q = etSearch.text.toString().trim().lowercase()
        val selectedCat = spCategory.selectedItem?.toString() ?: "الكل"

        val matched = allContacts.filter { c ->
            val matchCat = selectedCat == "الكل" || c.category == selectedCat
            val matchDay = matchesSelectedDayFilter(c)
            val matchQuery = q.isEmpty() ||
                c.name.lowercase().contains(q) ||
                c.phone.contains(q) ||
                c.category.lowercase().contains(q)
            matchCat && matchDay && matchQuery
        }

        filteredContacts.clear()
        filteredContacts.addAll(sortContactsWithPinnedFirst(matched))
        adapter.notifyDataSetChanged()
        updateStats()
    }

    private fun updateStats() {
        val selectedCount = filteredContacts.count { it.isSelected }
        val sentCount = filteredContacts.count { it.isSent }
        val activeSched = messageSchedules.count { it.isActive }
        val netStatus = if (isInternetConnected()) "متصل" else "بلا نت"
        val nowLabel = "${currentDayArabic()} • ${currentTimeString()}"
        val notesTotal = textNotes.size + imageNotes.size
        refreshSavedContactsButtonText()
        tvStats.text = "المعروض: ${filteredContacts.size}/${allContacts.size} | المؤشّر: $selectedCount | المرسل: $sentCount | مجدول: $activeSched | ملاحظات: $notesTotal | معلّق: ${pendingOfflineQueue.size} | $netStatus • $nowLabel"
    }

    private fun buildFullBackupJson(): String {
        val contactsArr = JSONArray()
        allContacts.forEach { c ->
            val meta = getMetaFor(c.id)
            contactsArr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("phone", c.phone)
                    put("category", c.category)
                    put("isSelected", c.isSelected)
                    put("isSent", c.isSent)
                    put("day", meta.day)
                    put("repeat", meta.repeat)
                    put("scheduledTime", meta.scheduledTime)
                    put("isPinned", meta.isPinned)
                }
            )
        }

        val textNotesArr = JSONArray()
        textNotes.forEach { n ->
            textNotesArr.put(
                JSONObject().apply {
                    put("id", n.id)
                    put("contactName", n.contactName)
                    put("noteText", n.noteText)
                    put("createdAt", n.createdAt)
                    put("updatedAt", n.updatedAt)
                }
            )
        }

        val imageNotesArr = JSONArray()
        imageNotes.forEach { n ->
            imageNotesArr.put(
                JSONObject().apply {
                    put("id", n.id)
                    put("contactName", n.contactName)
                    put("imagePath", n.imagePath)
                    put("caption", n.caption)
                    put("createdAt", n.createdAt)
                    put("updatedAt", n.updatedAt)
                }
            )
        }

        return JSONObject().apply {
            put("app", "emad_faisal_backup")
            put("countryCode", etCountryCode.text.toString().ifBlank { "967" })
            put("contacts", contactsArr)
            put("textNotes", textNotesArr)
            put("imageNotes", imageNotesArr)
        }.toString(2)
    }

    private fun saveBackupToDownloads(jsonContent: String): String? {
        val fileName = "emad_backup_${System.currentTimeMillis()}.json"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(jsonContent.toByteArray(Charsets.UTF_8))
                }
                "${Environment.DIRECTORY_DOWNLOADS}/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dlDir.exists()) dlDir.mkdirs()
                val outFile = File(dlDir, fileName)
                FileOutputStream(outFile).use { out ->
                    out.write(jsonContent.toByteArray(Charsets.UTF_8))
                }
                outFile.absolutePath
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun importBackupJsonString(rawJson: String) {
        try {
            val trimmed = rawJson.trim()
            if (trimmed.startsWith("{")) {
                val root = JSONObject(trimmed)
                val cArr = root.optJSONArray("contacts")
                if (cArr != null && cArr.length() > 0) {
                    val country = root.optString("countryCode", etCountryCode.text.toString().ifBlank { "967" })
                    val tempArr = JSONArray()
                    for (i in 0 until cArr.length()) {
                        val obj = cArr.getJSONObject(i)
                        tempArr.put(obj)
                        val cid = obj.optString("id")
                        if (cid.isNotBlank()) {
                            saveScheduleMeta(
                                cid,
                                ScheduleMeta(
                                    day = obj.optString("day", "الكل"),
                                    repeat = obj.optString("repeat", "مرة واحدة"),
                                    scheduledTime = obj.optString("scheduledTime", ""),
                                    isPinned = obj.optBoolean("isPinned", false)
                                )
                            )
                        }
                    }
                    val importedContacts = LocalStorageHelper.importFromJsonText(tempArr.toString(), country)
                    if (importedContacts.isNotEmpty()) {
                        allContacts.clear()
                        allContacts.addAll(importedContacts)
                        LocalStorageHelper.saveContacts(this, allContacts)
                    }
                }

                val tArr = root.optJSONArray("textNotes")
                if (tArr != null) {
                    textNotes.clear()
                    for (i in 0 until tArr.length()) {
                        val o = tArr.getJSONObject(i)
                        textNotes.add(
                            TextNoteItem(
                                id = o.optString("id"),
                                contactName = o.optString("contactName"),
                                noteText = o.optString("noteText"),
                                createdAt = o.optString("createdAt"),
                                updatedAt = o.optString("updatedAt", "")
                            )
                        )
                    }
                }

                val iArr = root.optJSONArray("imageNotes")
                if (iArr != null) {
                    imageNotes.clear()
                    for (i in 0 until iArr.length()) {
                        val o = iArr.getJSONObject(i)
                        imageNotes.add(
                            ImageNoteItem(
                                id = o.optString("id"),
                                contactName = o.optString("contactName"),
                                imagePath = o.optString("imagePath"),
                                caption = o.optString("caption"),
                                createdAt = o.optString("createdAt"),
                                updatedAt = o.optString("updatedAt", "")
                            )
                        )
                    }
                }
                saveNotesData()
                refreshCategories()
                applyFilter()
                Toast.makeText(this, "تم استيراد النسخة الاحتياطية بنجاح", Toast.LENGTH_SHORT).show()
                return
            }

            val imported = LocalStorageHelper.importFromJsonText(
                trimmed,
                etCountryCode.text.toString().ifBlank { "967" }
            )
            if (imported.isNotEmpty()) {
                allContacts.addAll(imported)
                LocalStorageHelper.saveContacts(this, allContacts)
                refreshCategories()
                applyFilter()
                Toast.makeText(this, "تم استيراد ${imported.size} جهة اتصال", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر قراءة ملف النسخة الاحتياطية", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showBackupMenu() {
        val options = arrayOf(
            "تصدير نسخة احتياطية JSON إلى التنزيلات (Download)",
            "استيراد ملف JSON",
            "تصفير علامات (تم الإرسال)"
        )
        AlertDialog.Builder(this)
            .setTitle("إدارة البيانات المحلية")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val jsonStr = buildFullBackupJson()
                        val dlPath = saveBackupToDownloads(jsonStr)
                        if (dlPath != null) {
                            Toast.makeText(this, "تم الحفظ في التنزيلات: $dlPath", Toast.LENGTH_LONG).show()
                        } else {
                            val fallback = LocalStorageHelper.exportToJsonFile(this, allContacts)
                            Toast.makeText(this, "تم الحفظ في: ${fallback.absolutePath}", Toast.LENGTH_LONG).show()
                        }
                    }
                    1 -> importJsonLauncher.launch(arrayOf("application/json", "*/*"))
                    2 -> {
                        allContacts.forEach { it.isSent = false }
                        LocalStorageHelper.saveContacts(this, allContacts)
                        adapter.notifyDataSetChanged()
                        updateStats()
                    }
                }
            }
            .show()
    }

    inner class ContactAdapter(
        private val items: List<ContactItem>,
        private val onSendClick: (ContactItem) -> Unit,
        private val onEditClick: (ContactItem) -> Unit
    ) : RecyclerView.Adapter<ContactAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val cbSelect: CheckBox = view.findViewById(R.id.cbItemSelect)
            val ivThumb: ImageView = view.findViewById(R.id.ivItemThumb)
            val tvName: TextView = view.findViewById(R.id.tvItemName)
            val tvSub: TextView = view.findViewById(R.id.tvItemSub)
            val btnSend: Button = view.findViewById(R.id.btnItemSend)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_contact, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val meta = getMetaFor(item.id)

            holder.cbSelect.setOnCheckedChangeListener(null)
            holder.cbSelect.isChecked = item.isSelected
            holder.cbSelect.setOnCheckedChangeListener { _, isChecked ->
                item.isSelected = isChecked
                if (isChecked) {
                    if (meta.scheduledTime.isBlank()) meta.scheduledTime = currentTimeString()
                    if (meta.day == "الكل") meta.day = currentDayArabic()
                    saveScheduleMeta(item.id, meta)
                }
                LocalStorageHelper.saveContacts(this@MainActivity, allContacts)
                updateStats()
            }

            val firstImg = selectedImageUris.firstOrNull()
            if (firstImg != null) {
                holder.ivThumb.visibility = View.VISIBLE
                safeSetImageUri(holder.ivThumb, firstImg)
            } else {
                holder.ivThumb.visibility = View.GONE
            }

            val pinPrefix = if (meta.isPinned) "📌 " else ""
            val sentPrefix = if (item.isSent) "✓ " else ""
            holder.tvName.text = "$pinPrefix$sentPrefix${item.name}"
            holder.tvSub.visibility = View.GONE

            val textColor = if (isDarkMode) Color.parseColor("#EAEAEA") else Color.parseColor("#111111")
            val btnBg = if (isDarkMode) Color.parseColor("#2A2A2A") else Color.parseColor("#E0E0E0")
            holder.tvName.setTextColor(textColor)
            holder.cbSelect.setTextColor(textColor)
            holder.btnSend.setBackgroundColor(btnBg)
            holder.btnSend.setTextColor(textColor)

            holder.btnSend.setOnClickListener {
                onSendClick(item)
            }

            val editListener = View.OnLongClickListener {
                onEditClick(item)
                true
            }
            holder.itemView.setOnLongClickListener(editListener)
            holder.tvName.setOnLongClickListener(editListener)
        }
    }
}
