package com.local.wastandalone

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : AppCompatActivity() {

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

    private val allContacts = mutableListOf<ContactItem>()
    private val filteredContacts = mutableListOf<ContactItem>()
    private var selectedImageUri: Uri? = null
    private lateinit var adapter: ContactAdapter

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupData()
        setupListeners()
    }

    private fun bindViews() {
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
    }

    private fun setupData() {
        etCountryCode.setText(LocalStorageHelper.loadCountryCode(this))
        allContacts.clear()
        allContacts.addAll(LocalStorageHelper.loadContacts(this))

        adapter = ContactAdapter(filteredContacts) { contact ->
            sendSingleContact(contact)
        }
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
            val next = filteredContacts.firstOrNull { it.isSelected && !it.isSent }
                ?: filteredContacts.firstOrNull { it.isSelected }
            if (next == null) {
                Toast.makeText(this, "حدد جهة اتصال أولاً", Toast.LENGTH_SHORT).show()
            } else {
                sendSingleContact(next)
            }
        }

        btnAddContact.setOnClickListener {
            showAddContactDialog()
        }

        btnBackup.setOnClickListener {
            showBackupMenu()
        }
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

    private fun refreshCategories() {
        val cats = mutableListOf("الكل")
        cats.addAll(allContacts.map { it.category }.distinct().sorted())
        val catAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, cats)
        spCategory.adapter = catAdapter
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

    private fun showAddContactDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 12)
        }
        val etName = EditText(this).apply { hint = "الاسم" }
        val etPhone = EditText(this).apply { hint = "رقم الهاتف (مثال: 77xxxxxxx)" }
        val etCat = EditText(this).apply { hint = "التصنيف (مثال: عملاء، محصلين)" }
        layout.addView(etName)
        layout.addView(etPhone)
        layout.addView(etCat)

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
        private val onSendClick: (ContactItem) -> Unit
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

            holder.btnSend.setOnClickListener {
                onSendClick(item)
            }
        }
    }
}
