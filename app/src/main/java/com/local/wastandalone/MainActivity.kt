package com.local.wastandalone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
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
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : AppCompatActivity() {

    private data class DeviceContactEntry(
        val name: String,
        val phones: List<String>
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

    private var btnDarkMode: Button? = null
    private var isDarkMode: Boolean = false

    private val allContacts = mutableListOf<ContactItem>()
    private val filteredContacts = mutableListOf<ContactItem>()
    private val deviceContactsCache = mutableListOf<DeviceContactEntry>()
    private var selectedImageUri: Uri? = null
    private lateinit var adapter: ContactAdapter

    private val batchQueue = mutableListOf<ContactItem>()
    private var batchIndex = 0
    private var isBatchRunning = false

    private var pendingContactDialogCallback: (() -> Unit)? = null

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
            ivPreview.setImageURI(uri)
            ivPreview.visibility = View.VISIBLE
            btnClearImage.visibility = View.VISIBLE
            tvImageName.text = "تم إرفاق صورة جاهزة للإرسال"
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
        bindViews()
        setupData()
        setupListeners()
        applyThemeMode()
    }

    override fun onResume() {
        super.onResume()
        if (isBatchRunning && batchIndex < batchQueue.size) {
            val remaining = batchQueue.size - batchIndex
            AlertDialog.Builder(this)
                .setTitle("إرسال جماعي مستمر")
                .setMessage("متبقي $remaining جهة اتصال. هل تريد إرسال التالي الآن؟")
                .setPositiveButton("إرسال التالي") { _, _ ->
                    sendNextInBatch()
                }
                .setNegativeButton("إيقاف") { _, _ ->
                    stopBatchSending()
                }
                .setCancelable(false)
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

        (btnBackup.parent as? ViewGroup)?.let { parent ->
            val darkBtn = Button(this).apply {
                text = if (isDarkMode) "الوضع النهاري" else "الوضع الليلي"
                setOnClickListener {
                    isDarkMode = !isDarkMode
                    saveDarkModePref(isDarkMode)
                    applyThemeMode()
                }
            }
            parent.addView(darkBtn)
            btnDarkMode = darkBtn
        }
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
            filteredContacts.forEach { it.isSelected = !allSelected }
            adapter.notifyDataSetChanged()
            updateStats()
        }

        btnSendNext.setOnClickListener {
            val selectedTargets = filteredContacts.filter { it.isSelected }
            val targets = if (selectedTargets.isNotEmpty()) selectedTargets else filteredContacts.toList()

            if (targets.isEmpty()) {
                Toast.makeText(this, "لا توجد جهات اتصال للإرسال", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val modeLabel = if (selectedTargets.isNotEmpty()) {
                "حسب الاختيار (${targets.size} جهة)"
            } else {
                "إرسال جماعي للقائمة المعروضة (${targets.size} جهة)"
            }

            AlertDialog.Builder(this)
                .setTitle("تأكيد الإرسال")
                .setMessage("سيتم البدء بـ $modeLabel. سيتم فتح واتساب لكل جهة بالترتيب.")
                .setPositiveButton("بدء الإرسال") { _, _ ->
                    batchQueue.clear()
                    batchQueue.addAll(targets)
                    batchIndex = 0
                    isBatchRunning = true
                    sendNextInBatch()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }

        btnAddContact.setOnClickListener {
            openAddContactWithDeviceSuggestions()
        }

        btnBackup.setOnClickListener {
            showBackupMenu()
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
    }

    private fun sendSingleContact(contact: ContactItem) {
        contact.isSent = true
        LocalStorageHelper.saveContacts(this, allContacts)
        adapter.notifyDataSetChanged()
        updateStats()

        WhatsAppShareHelper.sendToContact(
            context = this,
            contact = contact,
            countryCode = etCountryCode.text.toString().ifBlank { "967" },
            messageTemplate = etMessage.text.toString(),
            imageUri = selectedImageUri,
            useBusinessApp = cbBusiness.isChecked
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
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val rawPhone = cursor.getString(phoneIdx)?.trim().orEmpty()
                    if (name.isNotEmpty() && rawPhone.isNotEmpty()) {
                        val set = grouped.getOrPut(name) { linkedSetOf() }
                        set.add(rawPhone)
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
            hint = "أو اكتب تصنيفاً جديداً (مثال: عملاء، محصلين)"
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
                    allContacts.add(
                        ContactItem(
                            id = System.currentTimeMillis().toString(),
                            name = name,
                            phone = phone,
                            category = cat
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

        AlertDialog.Builder(this)
            .setTitle("تعديل جهة الاتصال والتصنيف")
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
                    LocalStorageHelper.saveContacts(this, allContacts)
                    refreshCategories()
                    applyFilter()
                    Toast.makeText(this, "تم تحديث البيانات والتصنيف", Toast.LENGTH_SHORT).show()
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
    }

    private fun applyFilter() {
        val q = etSearch.text.toString().trim().lowercase()
        val selectedCat = spCategory.selectedItem?.toString() ?: "الكل"

        filteredContacts.clear()
        filteredContacts.addAll(
            allContacts.filter { c ->
                val matchCat = selectedCat == "الكل" || c.category == selectedCat
                val matchQuery = q.isEmpty() ||
                    c.name.lowercase().contains(q) ||
                    c.phone.contains(q) ||
                    c.category.lowercase().contains(q)
                matchCat && matchQuery
            }
        )
        adapter.notifyDataSetChanged()
        updateStats()
    }

    private fun updateStats() {
        val selectedCount = filteredContacts.count { it.isSelected }
        val sentCount = filteredContacts.count { it.isSent }
        tvStats.text = "المعروض: ${filteredContacts.size} | المحدد: $selectedCount | المرسل: $sentCount"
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
            holder.cbSelect.setOnCheckedChangeListener(null)
            holder.cbSelect.isChecked = item.isSelected
            holder.cbSelect.setOnCheckedChangeListener { _, isChecked ->
                item.isSelected = isChecked
                updateStats()
            }

            if (selectedImageUri != null) {
                holder.ivThumb.visibility = View.VISIBLE
                holder.ivThumb.setImageURI(selectedImageUri)
            } else {
                holder.ivThumb.visibility = View.GONE
            }

            holder.tvName.text = if (item.isSent) "✓ ${item.name}" else item.name
            holder.tvSub.text = "${item.phone} • ${item.category}"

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
