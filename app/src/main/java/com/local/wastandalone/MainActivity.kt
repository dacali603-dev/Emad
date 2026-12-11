package com.local.wastandalone

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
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

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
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
            val pi = PendingIntent.getActivity(
                context,
                (System.currentTimeMillis() % Int.MAX_VALUE).toInt(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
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
        var scheduledTime: String = ""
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

    private var spDayFilter: Spinner? = null
    private var btnDarkMode: Button? = null
    private var btnSchedule: Button? = null
    private var btnPendingNet: Button? = null
    private var isDarkMode: Boolean = false

    private val allContacts = mutableListOf<ContactItem>()
    private val filteredContacts = mutableListOf<ContactItem>()
    private val deviceContactsCache = mutableListOf<DeviceContactEntry>()
    private val messageSchedules = mutableListOf<ScheduledMessageItem>()
    private val pendingOfflineQueue = mutableListOf<PendingOfflineItem>()
    private var selectedImageUri: Uri? = null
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

    private val daysList = listOf(
        "الكل", "السبت", "الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة"
    )
    private val dayFilterOptions = listOf(
        "عرض: كل الأيام",
        "عرض: اليوم الحالي",
        "السبت", "الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة"
    )
    private val repeatList = listOf("مرة واحدة", "يومي", "أسبوعي")

    private val pickImageLauncher = registerForActivityResult(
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
            selectedImageUri = uri
            safeSetImageUri(ivPreview, uri)
            ivPreview.visibility = View.VISIBLE
            btnClearImage.visibility = View.VISIBLE
            tvImageName.text = "صورة مرفقة (إرسال الصورة فقط بدون أي بيان أو نص)"
            adapter.notifyDataSetChanged()
        }
    }

    private val importJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                val imported = LocalStorageHelper.importFromJsonText(
                    text,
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
                Toast.makeText(this, "تعذر قراءة ملف JSON", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val requestContactsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        if (granted) {
            loadDeviceContacts()
            pendingContactDialogCallback?.invoke()
        } else {
            Toast.makeText(this, "يمكنك الإدخال يدوياً أو السماح بالوصول لجهات الاتصال", Toast.LENGTH_SHORT).show()
            pendingContactDialogCallback?.invoke()
        }
        pendingContactDialogCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        isDarkMode = loadDarkModePref()
        loadScheduleMeta()
        loadMessageSchedules()
        loadPendingOfflineQueue()
        bindViews()
        setupData()
        setupListeners()
        registerNetworkWatcher()
        applyThemeMode()
        checkDueSchedulesOnOpen()
    }

    override fun onResume() {
        super.onResume()
        updateStats()
        refreshPendingButtonText()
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
            Toast.makeText(this, "اكتمل الإرسال لجميع المحددين", Toast.LENGTH_SHORT).show()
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
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            updateStats()
                            refreshPendingButtonText()
                            if (pendingOfflineQueue.isNotEmpty() && !netPromptShown && hasWindowFocus()) {
                                promptSendPendingOffline()
                            }
                        }
                    }

                    override fun onLost(network: Network) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            netPromptShown = false
                            updateStats()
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
                .setMessage("لديك $count رسالة/جهة مسجلة أثناء انقطاع النت. هل تريد مراجعتها أو إرسالها الآن؟")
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
        pendingOfflineQueue.removeAt(0)
        savePendingOfflineQueue()
        dispatchToWhatsAppDirect(
            contactName = first.contactName,
            phone = first.phone,
            messageText = first.messageText,
            allowImage = false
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
                val p = pendingOfflineQueue[which]
                pendingOfflineQueue.removeAt(which)
                savePendingOfflineQueue()
                dispatchToWhatsAppDirect(
                    contactName = p.contactName,
                    phone = p.phone,
                    messageText = p.messageText,
                    allowImage = false
                )
            }
            .setPositiveButton("إرسال الأولى الآن") { _, _ ->
                sendPendingOfflineQueue()
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun currentTimeString(): String {
        val sdf = SimpleDateFormat("hh:mm a", Locale("ar"))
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
                scheduleMetaMap[key] = ScheduleMeta(
                    day = parts[0].ifBlank { "الكل" },
                    repeat = parts[1].ifBlank { "مرة واحدة" },
                    scheduledTime = parts[2]
                )
            }
        }
    }

    private fun saveScheduleMeta(contactId: String, meta: ScheduleMeta) {
        scheduleMetaMap[contactId] = meta
        val prefs = getSharedPreferences("wa_schedule_meta", Context.MODE_PRIVATE)
        prefs.edit()
            .putString(contactId, "${meta.day}|${meta.repeat}|${meta.scheduledTime}")
            .apply()
    }

    private fun getMetaFor(contactId: String): ScheduleMeta {
        return scheduleMetaMap.getOrPut(contactId) {
            ScheduleMeta(day = currentDayArabic(), repeat = "مرة واحدة", scheduledTime = "")
        }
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
        val pendingIntent = PendingIntent.getBroadcast(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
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
            allowImage = false
        )
    }

    private fun checkDueSchedulesOnOpen() {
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
                .setMessage("الجهة: ${firstDue.contactName}\nالوقت: ${firstDue.timeFormatted} • ${firstDue.repeat}$msgPreview\n\nسيتم فتح محادثة الشخص في واتساب حتى لو كان الإنترنت مغلقاً.")
                .setPositiveButton("فتح وإرسال الآن") { _, _ ->
                    executeScheduledItem(firstDue)
                }
                .setNegativeButton("لاحقاً", null)
                .show()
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

        (btnBackup.parent as? ViewGroup)?.let { parent ->
            val pendingBtn = Button(this).apply {
                text = "بانتظار النت (${pendingOfflineQueue.size})"
                setOnClickListener {
                    showPendingOfflineDialog()
                }
            }
            val schedBtn = Button(this).apply {
                text = "الجدول (${messageSchedules.count { it.isActive }})"
                setOnClickListener {
                    showSchedulesManagerDialog()
                }
            }
            val darkBtn = Button(this).apply {
                text = if (isDarkMode) "الوضع النهاري" else "الوضع الليلي"
                setOnClickListener {
                    isDarkMode = !isDarkMode
                    saveDarkModePref(isDarkMode)
                    applyThemeMode()
                }
            }
            parent.addView(pendingBtn)
            parent.addView(schedBtn)
            parent.addView(darkBtn)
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
        val bgMain = if (isDarkMode) Color.parseColor("#121212") else Color.parseColor("#FFFFFF")
        val surfaceBg = if (isDarkMode) Color.parseColor("#1E1E1E") else Color.parseColor("#F5F5F5")
        val textPrimary = if (isDarkMode) Color.parseColor("#EAEAEA") else Color.parseColor("#111111")
        val textHint = if (isDarkMode) Color.parseColor("#9E9E9E") else Color.parseColor("#757575")
        val btnBg = if (isDarkMode) Color.parseColor("#2A2A2A") else Color.parseColor("#E0E0E0")

        applyThemeRecursive(rootLayout, bgMain, surfaceBg, textPrimary, textHint, btnBg)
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
            pickImageLauncher.launch(arrayOf("image/*"))
        }

        btnClearImage.setOnClickListener {
            selectedImageUri = null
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
            adapter.notifyDataSetChanged()
            updateStats()
        }

        btnSendNext.setOnClickListener {
            if (isBatchRunning) {
                stopBatchSending()
                Toast.makeText(this, "تم إيقاف الإرسال المتتابع", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val selectedTargets = filteredContacts.filter { it.isSelected }
            val targets = if (selectedTargets.isNotEmpty()) selectedTargets else filteredContacts.toList()

            if (targets.isEmpty()) {
                Toast.makeText(this, "لا توجد جهات اتصال للإرسال", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            batchQueue.clear()
            batchQueue.addAll(targets)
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
            "+ إضافة رسالة مجدولة جديدة (وقت + يوم + تكرار)",
            "عرض / تعديل / إرسال الرسائل المجدولة (${messageSchedules.size})"
        )
        AlertDialog.Builder(this)
            .setTitle("جدولة الرسائل")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> showAddScheduleDialog()
                    1 -> showScheduledListDialog()
                }
            }
            .show()
    }

    private fun showAddScheduleDialog() {
        val hasContactsPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (hasContactsPerm && deviceContactsCache.isEmpty()) {
            loadDeviceContacts()
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 12)
        }

        val etName = AutoCompleteTextView(this).apply {
            hint = "اسم الجهة (اكتب أو اضغط لاقتراح جهات الاتصال)"
            threshold = 0
        }
        val etPhone = EditText(this).apply {
            hint = "رقم الهاتف"
        }
        val etMsg = EditText(this).apply {
            hint = "نص الرسالة المجدولة (يُتجاهل إذا أرفقت صورة)"
            setText(etMessage.text.toString())
        }

        val candidates = mutableListOf<ScheduleContactCandidate>()

        allContacts.groupBy { it.name.trim() }
            .filter { it.key.isNotEmpty() }
            .forEach { (name, list) ->
                val phones = list.map { it.phone }.distinct()
                val label = if (phones.size > 1) "$name (${phones.size} أرقام)" else name
                candidates.add(ScheduleContactCandidate(label, name, phones))
            }

        deviceContactsCache.forEach { dev ->
            if (candidates.none { it.name.equals(dev.name, ignoreCase = true) }) {
                val label = if (dev.phones.size > 1) "${dev.name} (${dev.phones.size} أرقام)" else dev.name
                candidates.add(ScheduleContactCandidate(label, dev.name, dev.phones))
            }
        }

        if (candidates.isNotEmpty()) {
            val suggestions = candidates.map { it.displayLabel }
            val suggestionAdapter = ArrayAdapter(
                this,
                android.R.layout.simple_dropdown_item_1line,
                suggestions
            )
            etName.setAdapter(suggestionAdapter)
            etName.setOnClickListener {
                etName.showDropDown()
            }
            etName.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    etName.post { etName.showDropDown() }
                }
            }
            etName.setOnItemClickListener { _, _, position, _ ->
                val clickedText = etName.adapter.getItem(position)?.toString().orEmpty()
                val matched = candidates.firstOrNull {
                    it.displayLabel == clickedText || it.name == clickedText
                }
                if (matched != null) {
                    etName.setText(matched.name)
                    etName.setSelection(matched.name.length)
                    if (matched.phones.size == 1) {
                        etPhone.setText(matched.phones.first())
                    } else if (matched.phones.size > 1) {
                        showPhoneChooserDialog(matched.name, matched.phones) { chosenPhone ->
                            etPhone.setText(chosenPhone)
                        }
                    }
                }
            }
        }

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

        layout.addView(etName)
        layout.addView(etPhone)
        layout.addView(etMsg)
        layout.addView(TextView(this).apply { text = "اليوم:" })
        layout.addView(spDay)
        layout.addView(TextView(this).apply { text = "التكرار:" })
        layout.addView(spRepeat)
        layout.addView(btnPickTime)

        AlertDialog.Builder(this)
            .setTitle("إضافة رسالة مجدولة")
            .setView(layout)
            .setPositiveButton("حفظ الجدول") { _, _ ->
                val name = etName.text.toString().trim().ifEmpty { "جهة مجدولة" }
                val phone = WhatsAppShareHelper.formatPhone(
                    etPhone.text.toString(),
                    etCountryCode.text.toString().ifBlank { "967" }
                )
                if (phone.isEmpty()) {
                    Toast.makeText(this, "أدخل رقم الهاتف أولاً", Toast.LENGTH_SHORT).show()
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
                Toast.makeText(this, "تمت جدولة الرسالة (${item.day} • ${item.timeFormatted})", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showEditScheduleDialog(item: ScheduledMessageItem, index: Int) {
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

        layout.addView(etName)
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
            }
            .setNegativeButton("إلغاء", null)
            .show()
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
                val target = messageSchedules[which]
                val opts = arrayOf(
                    "تعديل الرسالة والوقت",
                    "إرسال الآن إلى واتساب (حتى بلا نت)",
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
        allowImage: Boolean
    ) {
        if (!isInternetConnected()) {
            enqueuePendingOffline(contactName, phone, messageText)
        }

        val tempContact = ContactItem(
            id = System.currentTimeMillis().toString(),
            name = contactName,
            phone = phone,
            category = "مجدول",
            isSent = true
        )

        val hasImage = allowImage && selectedImageUri != null
        val textToSend = if (hasImage) "" else messageText

        if (hasImage && selectedImageUri != null) {
            try {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/*"
                    putExtra(Intent.EXTRA_STREAM, selectedImageUri)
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
        }

        try {
            WhatsAppShareHelper.sendToContact(
                context = this,
                contact = tempContact,
                countryCode = etCountryCode.text.toString().ifBlank { "967" },
                messageTemplate = textToSend,
                imageUri = if (allowImage) selectedImageUri else null,
                useBusinessApp = cbBusiness.isChecked
            )
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر فتح محادثة واتساب لهذا الرقم", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendNextInBatch() {
        if (!isBatchRunning || batchIndex >= batchQueue.size) {
            stopBatchSending()
            Toast.makeText(this, "اكتمل الإرسال", Toast.LENGTH_SHORT).show()
            return
        }
        val current = batchQueue[batchIndex]
        batchIndex++
        sendSingleContact(current)
    }

    private fun stopBatchSending() {
        isBatchRunning = false
        batchQueue.clear()
        batchIndex = 0
        batchHandler.removeCallbacksAndMessages(null)
    }

    private fun sendSingleContact(contact: ContactItem) {
        val meta = getMetaFor(contact.id)
        meta.scheduledTime = currentTimeString()
        if (meta.day == "الكل") {
            meta.day = currentDayArabic()
        }
        saveScheduleMeta(contact.id, meta)

        val hasImage = selectedImageUri != null
        val textToSend = if (hasImage) "" else etMessage.text.toString()

        contact.isSent = true
        LocalStorageHelper.saveContacts(this, allContacts)
        adapter.notifyDataSetChanged()
        updateStats()

        dispatchToWhatsAppDirect(
            contactName = contact.name,
            phone = contact.phone,
            messageText = textToSend,
            allowImage = true
        )
    }

    private fun openAddContactWithDeviceSuggestions() {
        val hasPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        if (hasPermission) {
            if (deviceContactsCache.isEmpty()) {
                loadDeviceContacts()
            }
            showAddContactDialog()
        } else {
            pendingContactDialogCallback = { showAddContactDialog() }
            requestContactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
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
        initialTime: String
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

        val etName = AutoCompleteTextView(this).apply {
            hint = "الاسم (اكتب للبحث من جهات الاتصال)"
            threshold = 1
        }
        val etPhone = EditText(this).apply {
            hint = "رقم الهاتف (مثال: 77xxxxxxx)"
        }
        val etCat = EditText(this).apply {
            hint = "أو اكتب تصنيفاً جديداً"
            setText("عام")
        }

        if (deviceContactsCache.isNotEmpty()) {
            val suggestions = deviceContactsCache.map { entry ->
                if (entry.phones.size > 1) "${entry.name} (${entry.phones.size} أرقام)" else entry.name
            }
            etName.setAdapter(
                ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, suggestions)
            )
            etName.setOnItemClickListener { _, _, position, _ ->
                val clickedText = etName.adapter.getItem(position)?.toString().orEmpty()
                val matched = deviceContactsCache.firstOrNull { entry ->
                    val label = if (entry.phones.size > 1) {
                        "${entry.name} (${entry.phones.size} أرقام)"
                    } else {
                        entry.name
                    }
                    label == clickedText || entry.name == clickedText
                }
                if (matched != null) {
                    etName.setText(matched.name)
                    etName.setSelection(matched.name.length)
                    if (matched.phones.size == 1) {
                        etPhone.setText(matched.phones.first())
                    } else if (matched.phones.size > 1) {
                        showPhoneChooserDialog(matched.name, matched.phones) { chosenPhone ->
                            etPhone.setText(chosenPhone)
                        }
                    }
                }
            }
        }

        layout.addView(etName)
        layout.addView(etPhone)
        attachCategoryPicker(layout, etCat, "عام")
        val (spDay, spRepeat) = attachDayAndRepeatPickers(layout, currentDayArabic(), "مرة واحدة", "")

        AlertDialog.Builder(this)
            .setTitle("إضافة جهة اتصال")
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
                        ContactItem(
                            id = newId,
                            name = name,
                            phone = phone,
                            category = cat
                        )
                    )
                    saveScheduleMeta(
                        newId,
                        ScheduleMeta(
                            day = spDay.selectedItem?.toString() ?: currentDayArabic(),
                            repeat = spRepeat.selectedItem?.toString() ?: "مرة واحدة",
                            scheduledTime = currentTimeString()
                        )
                    )
                    LocalStorageHelper.saveContacts(this, allContacts)
                    refreshCategories()
                    applyFilter()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showEditContactDialog(contact: ContactItem) {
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

        layout.addView(etName)
        layout.addView(etPhone)
        attachCategoryPicker(layout, etCat, contact.category)
        val (spDay, spRepeat) = attachDayAndRepeatPickers(layout, meta.day, meta.repeat, meta.scheduledTime)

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
                            scheduledTime = meta.scheduledTime.ifBlank { currentTimeString() }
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

        filteredContacts.clear()
        filteredContacts.addAll(
            allContacts.filter { c ->
                val matchCat = selectedCat == "الكل" || c.category == selectedCat
                val matchDay = matchesSelectedDayFilter(c)
                val matchQuery = q.isEmpty() ||
                    c.name.lowercase().contains(q) ||
                    c.phone.contains(q) ||
                    c.category.lowercase().contains(q)
                matchCat && matchDay && matchQuery
            }
        )
        adapter.notifyDataSetChanged()
        updateStats()
    }

    private fun updateStats() {
        val selectedCount = filteredContacts.count { it.isSelected }
        val sentCount = filteredContacts.count { it.isSent }
        val activeSched = messageSchedules.count { it.isActive }
        val netStatus = if (isInternetConnected()) "متصل" else "بلا نت"
        val nowLabel = "${currentDayArabic()} • ${currentTimeString()}"
        tvStats.text = "المعروض: ${filteredContacts.size} | المحدد: $selectedCount | المرسل: $sentCount | مجدول: $activeSched | معلّق: ${pendingOfflineQueue.size} | $netStatus • $nowLabel"
    }

    private fun showBackupMenu() {
        val options = arrayOf(
            "تصدير نسخة احتياطية JSON",
            "استيراد ملف JSON",
            "تصفير علامات (تم الإرسال)"
        )
        AlertDialog.Builder(this)
            .setTitle("إدارة البيانات المحلية")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val file = LocalStorageHelper.exportToJsonFile(this, allContacts)
                        Toast.makeText(this, "تم الحفظ في: ${file.absolutePath}", Toast.LENGTH_LONG).show()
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
                updateStats()
            }

            val imgUri = selectedImageUri
            if (imgUri != null) {
                holder.ivThumb.visibility = View.VISIBLE
                safeSetImageUri(holder.ivThumb, imgUri)
            } else {
                holder.ivThumb.visibility = View.GONE
            }

            holder.tvName.text = if (item.isSent) "✓ ${item.name}" else item.name

            val timePart = if (meta.scheduledTime.isNotBlank()) " • ${meta.scheduledTime}" else ""
            holder.tvSub.text = "${meta.day} • ${meta.repeat}$timePart"

            val textColor = if (isDarkMode) Color.parseColor("#EAEAEA") else Color.parseColor("#111111")
            val btnBg = if (isDarkMode) Color.parseColor("#2A2A2A") else Color.parseColor("#E0E0E0")
            holder.tvName.setTextColor(textColor)
            holder.tvSub.setTextColor(textColor)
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
            holder.tvSub.setOnLongClickListener(editListener)
        }
    }
}
