package com.ioszhuyin.keyboard

import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var store: UserDictionaryStore
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var zhuyinInput: EditText
    private lateinit var wordInput: EditText
    private lateinit var searchInput: EditText
    private lateinit var listView: ListView
    private lateinit var statusText: TextView
    private lateinit var learningStatusText: TextView
    private lateinit var learningToggleButton: Button
    private val dictionaryIo = Executors.newSingleThreadExecutor { task ->
        Thread(task, "user-dictionary-io")
    }

    private var entries: List<UserDictionaryEntry> = emptyList()
    private var totalEntries: Int = 0
    private var selectedEntry: UserDictionaryEntry? = null
    private var listRefreshGeneration: Long = 0
    private var learningStatusGeneration: Long = 0
    private var listLoading = false
    private lateinit var palette: SettingsPalette
    private val metricRefreshers = linkedMapOf<String, () -> Unit>()
    private val metricsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (KeyboardMetrics.isKeyboardMetricKey(key)) metricRefreshers.values.forEach { it() }
    }
    private val learningPreferencesListener =
        SharedPreferences.OnSharedPreferenceChangeListener listener@ { _, key ->
            if (CandidateLearningSettings.isRecordsChange(key)) {
                if (isFinishing || isDestroyed) return@listener
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (::learningStatusText.isInitialized) refreshLearningStatus()
                    if (::adapter.isInitialized && ::searchInput.isInitialized) refreshList()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = ThemePalette.settings(this)
        store = UserDictionaryStore(this)
        buildLayout()
        refreshList()
    }

    override fun onDestroy() {
        if (::store.isInitialized) {
            runCatching {
                dictionaryIo.execute { store.close() }
            }.onFailure {
                store.close()
            }
        }
        dictionaryIo.shutdown()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        KeyboardMetrics.prefs(this).registerOnSharedPreferenceChangeListener(metricsListener)
        metricRefreshers.values.forEach { it() }
        CandidateLearningSettings.registerListener(this, learningPreferencesListener)
        if (::adapter.isInitialized && ::searchInput.isInitialized) refreshList()
    }

    override fun onStop() {
        KeyboardMetrics.prefs(this).unregisterOnSharedPreferenceChangeListener(metricsListener)
        CandidateLearningSettings.unregisterListener(this, learningPreferencesListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        applySystemThemeIfNeeded()
        if (::learningStatusText.isInitialized && ::learningToggleButton.isInitialized) {
            refreshLearningStatus()
        }
        refreshRerankModelStatus()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemThemeIfNeeded()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::learningStatusText.isInitialized && ::learningToggleButton.isInitialized) {
            refreshLearningStatus()
        }
    }

    @Deprecated("Used for simple document import/export on older AndroidX setup.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_FONT -> importFont(uri)
            REQUEST_RERANK_MODEL -> importRerankModel(uri)
            REQUEST_IMPORT -> importDictionary(uri)
            REQUEST_EXPORT_DICTIONARY -> exportDictionary(uri, includeLearning = false)
            REQUEST_EXPORT_WITH_LEARNING -> exportDictionary(uri, includeLearning = true)
        }
    }

    private fun buildLayout() {
        metricRefreshers.clear()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            setBackgroundColor(palette.background)
        }

        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            setTextColor(palette.title)
            gravity = Gravity.CENTER
        }
        root.addView(title, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        val subtitle = TextView(this).apply {
            text = "鍵盤設定與字典"
            textSize = 15f
            setTextColor(palette.subtitle)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(16))
        }
        root.addView(subtitle, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        TypingLog.settingsView(this)?.let {
            root.addView(it, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        root.addView(
            button("啟用鍵盤", palette.primary) {
                startActivity(Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        )
        root.addView(
            button("切換鍵盤", palette.secondary) {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        )

        val fontRow = row()
        fontRow.addView(button("匯入鍵盤字型", palette.primary) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }, REQUEST_FONT)
        }, rowWeight())
        fontRow.addView(button("還原預設字型", palette.neutral) {
            runDictionaryTask("還原失敗", operation = { KeyboardFont.reset(this) }) {
                refreshKeyboardFontPreview()
                toast("已還原預設字型")
            }
        }, rowWeight())
        root.addView(fontRow)
        root.addView(rerankModelSettings())
        val appearance = keyboardMetricsPanel().apply { visibility = android.view.View.GONE }
        root.addView(button("字體大小、鍵盤高度與外觀", palette.primary) {
            appearance.visibility = if (appearance.visibility == android.view.View.VISIBLE)
                android.view.View.GONE else android.view.View.VISIBLE
        })
        root.addView(appearance)

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(palette.status)
            setPadding(0, dp(14), 0, dp(8))
        }
        root.addView(statusText, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        learningStatusText = TextView(this).apply {
            textSize = 14f
            setTextColor(palette.status)
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(
            learningStatusText,
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        val learningRow = row()
        learningToggleButton = button("", palette.learning) { toggleLearning() }
        learningRow.addView(learningToggleButton, rowWeight())
        learningRow.addView(
            button("清除學習紀錄", palette.danger) { confirmClearLearning() },
            rowWeight()
        )
        root.addView(learningRow)
        refreshLearningStatus()

        zhuyinInput = editText("注音，例如 ㄇㄚ˙")
        wordInput = editText("詞彙，例如 嗎")
        root.addView(zhuyinInput)
        root.addView(zhuyinPad())
        root.addView(wordInput)

        val editRow = row()
        editRow.addView(button("新增", palette.primary) { addEntry() }, rowWeight())
        editRow.addView(button("更新", palette.learning) { updateEntry() }, rowWeight())
        editRow.addView(button("清空", palette.neutral) { clearSelection() }, rowWeight())
        root.addView(editRow)

        searchInput = editText("搜尋注音或詞彙")
        root.addView(searchInput)

        val searchRow = row()
        searchRow.addView(button("搜尋", palette.search) { refreshList() }, rowWeight())
        searchRow.addView(button("顯示全部", palette.neutral) {
            searchInput.setText("")
            refreshList()
        }, rowWeight())
        searchRow.addView(button("刪除", palette.danger) { confirmDelete() }, rowWeight())
        root.addView(searchRow)

        val fileRow = row()
        fileRow.addView(button("匯入", palette.importAccent) { openImportFile() }, rowWeight())
        fileRow.addView(button("匯出", palette.secondary) { chooseExportContent() }, rowWeight())
        root.addView(fileRow)


        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_activated_1, mutableListOf())
        listView = ListView(this).apply {
            adapter = this@MainActivity.adapter
            choiceMode = ListView.CHOICE_MODE_SINGLE
            setOnItemClickListener { _, _, position, _ ->
                selectedEntry = entries.getOrNull(position)
                selectedEntry?.let {
                    zhuyinInput.setText(it.zhuyin)
                    wordInput.setText(it.word)
                    statusText.text = "正在編輯：${it.zhuyin} → ${it.word}"
                }
            }
        }
        root.addView(listView, LinearLayout.LayoutParams.MATCH_PARENT, dp(260))

        val info = TextView(this).apply {
            text = "匯入支援 JSON，或每行「注音<TAB>詞彙」的 TSV；" +
                "檔案上限 16 MB、總筆數上限 50,000。一般匯出只包含手動新增詞彙；" +
                "候選學習紀錄必須另外選擇並確認風險。"
            textSize = 13f
            setTextColor(palette.muted)
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(info)
        root.addView(button("開放原始碼授權", palette.neutral) { showOpenSourceLicenses() })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun showOpenSourceLicenses() {
        val body = TextView(this).apply {
            text = OpenSourceNotices.text(this@MainActivity)
            textSize = 12f
            setTextColor(palette.title)
            setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("開放原始碼授權")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("關閉", null)
            .show()
    }

    private fun addEntry() {
        val zhuyin = zhuyinInput.text.toString()
        val word = wordInput.text.toString()
        runDictionaryTask("新增失敗", operation = {
            store.addEntry(zhuyin, word)
        }) {
            toast("已新增詞彙")
            if (
                selectedEntry == null &&
                zhuyinInput.text.toString() == zhuyin &&
                wordInput.text.toString() == word
            ) {
                clearSelection()
            }
            refreshList()
        }
    }

    private fun updateEntry() {
        if (listLoading) {
            toast("字典正在載入，請稍候")
            return
        }
        val entry = selectedEntry
        if (entry == null) {
            toast("請先點選要編輯的詞彙")
            return
        }
        val zhuyin = zhuyinInput.text.toString()
        val word = wordInput.text.toString()
        runDictionaryTask("更新失敗", operation = {
            check(store.updateEntry(entry.id, zhuyin, word)) { "找不到要更新的詞彙" }
        }) {
            toast("已更新詞彙")
            if (
                selectedEntry?.id == entry.id &&
                zhuyinInput.text.toString() == zhuyin &&
                wordInput.text.toString() == word
            ) {
                clearSelection()
            }
            refreshList()
        }
    }

    private fun confirmDelete() {
        if (listLoading) {
            toast("字典正在載入，請稍候")
            return
        }
        val entry = selectedEntry
        if (entry == null) {
            toast("請先點選要刪除的詞彙")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("刪除詞彙")
            .setMessage("確定刪除「${entry.zhuyin} → ${entry.word}」嗎？")
            .setPositiveButton("刪除") { _, _ ->
                if (listLoading || selectedEntry != entry) {
                    toast("字典內容已更新，請重新選取詞彙")
                    return@setPositiveButton
                }
                runDictionaryTask("刪除失敗", operation = {
                    check(store.deleteEntry(entry)) { "詞彙已更新或不存在，請重新選取" }
                }) {
                    if (selectedEntry?.id == entry.id) clearSelection()
                    refreshList()
                    toast("已刪除詞彙")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshList() {
        val query = searchInputOrEmpty()
        val generation = ++listRefreshGeneration
        listLoading = true
        entries = emptyList()
        listView.clearChoices()
        adapter.clear()
        adapter.notifyDataSetChanged()
        statusText.text = "使用者字典：載入中…"
        runCatching {
            dictionaryIo.execute {
                val result = runCatching {
                    store.search(query, MAX_VISIBLE_ENTRIES) to store.entryCount(query)
                }
                postToUi {
                    if (generation == listRefreshGeneration) {
                        result.onSuccess { (visibleEntries, total) ->
                            listLoading = false
                            entries = visibleEntries
                            totalEntries = total
                            selectedEntry = selectedEntry?.let { selected ->
                                visibleEntries.firstOrNull { it.id == selected.id }
                            }
                            adapter.clear()
                            adapter.addAll(entries.map { "${it.zhuyin}    ${it.word}" })
                            adapter.notifyDataSetChanged()
                            listView.clearChoices()
                            selectedEntry?.let { selected ->
                                val position = entries.indexOfFirst { it.id == selected.id }
                                if (position >= 0) listView.setItemChecked(position, true)
                            }
                            statusText.text = dictionaryStatusText()
                        }.onFailure {
                            listLoading = false
                            selectedEntry = null
                            statusText.text = "使用者字典：載入失敗"
                            toast(it.message ?: "載入字典失敗")
                        }
                    }
                }
            }
        }.onFailure {
            listLoading = false
            selectedEntry = null
            statusText.text = "使用者字典：載入失敗"
            toast(it.message ?: "載入字典失敗")
        }
    }

    private var rerankSwitch: android.widget.Switch? = null
    private var rerankStatus: TextView? = null

    private fun rerankModelSettings(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(sectionTitle("整句選字"))
        addView(android.widget.Switch(this@MainActivity).apply {
            text = "參考前面的文字挑選整句"
            setTextColor(palette.title)
            isChecked = ContextModel.enabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> ContextModel.setEnabled(this@MainActivity, checked) }
        })
        addView(TextView(this@MainActivity).apply {
            setTextColor(palette.status)
            textSize = 12f
            text = "內建小模型，只在手機上計算，不會記錄或上傳文字。" +
                if (ContextModel.lastMillis >= 0) "最近一次計算：${ContextModel.lastMillis} 毫秒。" else ""
        })
        addView(sectionTitle("匯入選字模型（實驗）"))
        if (!BuildConfig.RERANK_ENGINE) {
            addView(TextView(this@MainActivity).apply {
                setTextColor(palette.status)
                textSize = 12f
                text = "這是一般版，不含模型引擎。想用選字模型，請到 GitHub 下載「完整版」APK 直接覆蓋安裝，設定與詞庫都會保留。"
            })
            return@apply
        }
        rerankStatus = TextView(this@MainActivity).apply {
            setTextColor(palette.status)
            textSize = 12f
        }
        addView(rerankStatus)
        rerankSwitch = android.widget.Switch(this@MainActivity).apply {
            text = "用模型依前文重排候選字"
            setTextColor(palette.title)
            setOnCheckedChangeListener { _, checked ->
                RerankModelPack.setEnabled(this@MainActivity, checked)
            }
        }
        addView(rerankSwitch)
        val modelRow = row()
        modelRow.addView(button("匯入模型包", palette.primary) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }, REQUEST_RERANK_MODEL)
        }, rowWeight())
        modelRow.addView(button("移除模型", palette.neutral) {
            runDictionaryTask("移除失敗", operation = { RerankModelPack.remove(this@MainActivity) }) {
                refreshRerankModelStatus()
                toast("已移除選字模型")
            }
        }, rowWeight())
        addView(modelRow)
        refreshRerankModelStatus()
    }

    private fun refreshRerankModelStatus() {
        val installed = RerankModelPack.installed(this)
        rerankStatus?.text = if (installed) {
            listOf(
                "已安裝模型。重新開啟鍵盤後生效。",
                RerankModelPack.status(this, RerankModelPack.KEY_LOAD_STATUS),
                RerankModelPack.status(this, RerankModelPack.KEY_LAST_CHOICE)
            ).filter { it.isNotEmpty() }.joinToString("\n")
        } else {
            "未安裝。模型包（.zip）需另外下載後匯入；App 不會連網。"
        }
        rerankSwitch?.apply {
            isEnabled = installed
            isChecked = installed && RerankModelPack.enabled(this@MainActivity)
        }
    }

    private fun importRerankModel(uri: Uri) {
        runDictionaryTask("模型匯入失敗", operation = { RerankModelPack.install(this, uri) }) {
            RerankModelPack.setEnabled(this, true)
            refreshRerankModelStatus()
            toast("已匯入選字模型")
        }
    }

    private fun importFont(uri: Uri) {
        runDictionaryTask("字型匯入失敗", operation = { KeyboardFont.stage(this, uri) }) { staged ->
            val preview = TextView(this).apply {
                text = KeyboardFont.preview(this@MainActivity, android.graphics.Typeface.createFromFile(staged))
                textSize = 24f
                setPadding(dp(20), dp(16), dp(20), dp(16))
            }
            val dialog = AlertDialog.Builder(this)
                .setTitle("鍵盤字型預覽")
                .setMessage("缺少的字元會使用內建注音或系統字型。套用後不需保留來源檔案。")
                .setView(preview)
                .setPositiveButton("套用", null)
                .setNegativeButton("取消", null)
                .create()
            dialog.setOnDismissListener { staged.delete() }
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    // Keep the staging file alive until the background copy finishes.
                    dialog.setOnDismissListener(null)
                    runDictionaryTask("字型套用失敗", operation = {
                        try { KeyboardFont.apply(this, staged) } finally { staged.delete() }
                    }) {
                        refreshKeyboardFontPreview()
                        toast("已套用鍵盤字型")
                    }
                    dialog.dismiss()
                }
            }
            dialog.show()
        }
    }

    private fun refreshLearningStatus() {
        if (!::learningStatusText.isInitialized || !::learningToggleButton.isInitialized) return
        val enabled = CandidateLearningSettings.isEnabled(this)
        learningToggleButton.text = if (enabled) "暫停學習" else "繼續學習"
        learningStatusText.text = if (enabled) {
            "候選學習：開啟（載入中…）"
        } else {
            "候選學習：暫停（載入中…）"
        }
        val generation = ++learningStatusGeneration
        runCatching {
            dictionaryIo.execute {
                val result = runCatching { store.learningEntryCount() }
                postToUi {
                    if (generation != learningStatusGeneration) return@postToUi
                    result.onSuccess { count ->
                        learningStatusText.text = learningStatusCopy(enabled, count)
                    }.onFailure {
                        learningStatusText.text = if (enabled) {
                            "候選學習：開啟（無法讀取筆數）"
                        } else {
                            "候選學習：暫停（無法讀取筆數）"
                        }
                    }
                }
            }
        }.onFailure {
            learningStatusText.text = if (enabled) {
                "候選學習：開啟（無法讀取筆數）"
            } else {
                "候選學習：暫停（無法讀取筆數）"
            }
        }
    }

    private fun toggleLearning() {
        val enabled = !CandidateLearningSettings.isEnabled(this)
        CandidateLearningSettings.setEnabled(this, enabled)
        refreshLearningStatus()
        toast(if (enabled) "已繼續候選學習" else "已暫停新增候選學習")
    }

    private fun confirmClearLearning() {
        runCatching {
            dictionaryIo.execute {
                val result = runCatching { store.learningEntryCount() }
                postToUi {
                    result.onSuccess { count ->
                        if (count == 0) {
                            toast("目前沒有候選學習紀錄")
                            return@onSuccess
                        }
                        AlertDialog.Builder(this)
                            .setTitle("清除候選學習紀錄")
                            .setMessage("確定清除 $count 筆候選排序紀錄嗎？手動新增的使用者詞彙不會被刪除。")
                            .setPositiveButton("清除") { _, _ ->
                                runDictionaryTask("清除失敗", operation = store::clearLearning) { deleted ->
                                    refreshLearningStatus()
                                    toast("已清除 $deleted 筆候選學習紀錄")
                                }
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }.onFailure {
                        toast(it.message ?: "讀取學習紀錄失敗")
                    }
                }
            }
        }.onFailure {
            toast(it.message ?: "讀取學習紀錄失敗")
        }
    }

    private fun clearSelection() {
        selectedEntry = null
        if (::listView.isInitialized) {
            listView.clearChoices()
            listView.invalidateViews()
        }
        zhuyinInput.setText("")
        wordInput.setText("")
        statusText.text = dictionaryStatusText()
    }

    private fun openImportFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQUEST_IMPORT)
    }

    private fun chooseExportContent() {
        AlertDialog.Builder(this)
            .setTitle("匯出內容")
            .setItems(
                arrayOf(
                    "只匯出手動新增詞彙（建議）",
                    "包含候選學習紀錄"
                )
            ) { _, selected ->
                if (selected == 0) {
                    openExportFile(includeLearning = false)
                } else {
                    confirmLearningExport()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmLearningExport() {
        AlertDialog.Builder(this)
            .setTitle("學習紀錄可能包含私人資訊")
            .setMessage(
                "候選學習紀錄可能包含人名、地址、公司名稱或其他私人用詞。" +
                    "匯出檔不會加密，請妥善保管並避免分享給他人。"
            )
            .setPositiveButton("了解，繼續匯出") { _, _ ->
                openExportFile(includeLearning = true)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openExportFile(includeLearning: Boolean) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(
                Intent.EXTRA_TITLE,
                if (includeLearning) {
                    "zhuyin_user_dictionary_with_learning.json"
                } else {
                    "zhuyin_user_dictionary.json"
                }
            )
        }
        startActivityForResult(
            intent,
            if (includeLearning) {
                REQUEST_EXPORT_WITH_LEARNING
            } else {
                REQUEST_EXPORT_DICTIONARY
            }
        )
    }

    private fun importDictionary(uri: Uri) {
        toast("正在匯入…")
        dictionaryIo.execute {
            val result = runCatching { store.importFromUri(contentResolver, uri) }
            if (result.isSuccess) {
                CandidateLearningSettings.notifyRecordsChanged(applicationContext)
            }
            val resultMessage = result.fold(
                onSuccess = { imported ->
                    if (imported.learning > 0) {
                        "已匯入 ${imported.entries} 筆詞彙、${imported.learning} 筆學習紀錄"
                    } else {
                        "已匯入 ${imported.entries} 筆詞彙"
                    }
                },
                onFailure = { it.message ?: "匯入失敗" }
            )
            postToUi(fallbackMessage = resultMessage) {
                result.onSuccess {
                    refreshList()
                    refreshLearningStatus()
                    toast(resultMessage)
                }.onFailure {
                    toast(resultMessage)
                }
            }
        }
    }

    private fun exportDictionary(uri: Uri, includeLearning: Boolean) {
        toast("正在匯出…")
        dictionaryIo.execute {
            val result = runCatching {
                store.exportToUri(contentResolver, uri, includeLearning)
            }
            val resultMessage = result.fold(
                onSuccess = {
                    if (includeLearning) {
                        "已匯出使用者字典與學習紀錄"
                    } else {
                        "已匯出使用者字典"
                    }
                },
                onFailure = { it.message ?: "匯出失敗" }
            )
            postToUi(fallbackMessage = resultMessage) {
                result.onSuccess {
                    toast(resultMessage)
                }.onFailure {
                    toast(resultMessage)
                }
            }
        }
    }

    private fun postToUi(fallbackMessage: String? = null, action: () -> Unit) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                action()
            } else if (fallbackMessage != null) {
                Toast.makeText(applicationContext, fallbackMessage, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun <T> runDictionaryTask(
        fallbackError: String,
        operation: () -> T,
        onSuccess: (T) -> Unit
    ) {
        runCatching {
            dictionaryIo.execute {
                val result = runCatching(operation)
                if (result.isSuccess) {
                    CandidateLearningSettings.notifyRecordsChanged(applicationContext)
                }
                val fallbackMessage = result.fold(
                    onSuccess = { "字典變更已完成" },
                    onFailure = { it.message ?: fallbackError }
                )
                postToUi(fallbackMessage = fallbackMessage) {
                    result.onSuccess(onSuccess).onFailure {
                        toast(it.message ?: fallbackError)
                    }
                }
            }
        }.onFailure {
            toast(it.message ?: fallbackError)
        }
    }

    private fun learningStatusCopy(enabled: Boolean, count: Int): String =
        if (enabled) {
            "候選學習：開啟（$count 筆排序／下一詞紀錄）"
        } else {
            "候選學習：暫停（保留 $count 筆排序／下一詞紀錄）"
        }

    private fun dictionaryStatusText(): String =
        if (totalEntries > entries.size) {
            "使用者字典：$totalEntries 筆（顯示前 ${entries.size} 筆）"
        } else {
            "使用者字典：$totalEntries 筆"
        }

    private fun searchInputOrEmpty(): String =
        if (::searchInput.isInitialized) searchInput.text.toString() else ""

    private fun keyboardMetricsPanel(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(8))
            addView(sectionTitle("鍵盤版面調整"))
            addView(TextView(this@MainActivity).apply {
                text = "調整會自動儲存，立即套用到鍵盤按鍵上的注音與聲調。點試打欄即可查看；字形超出按鍵時才會縮小。下方留白可把鍵盤往上移。"
                setTextColor(palette.status)
            })
            addView(editText("點此試打，檢查字體與鍵盤高度"))
            addView(metricSlider("注音字大小", KeyboardMetrics.KEY_ZHUYIN_FONT_SIZE, 16f, 40f))
            addView(TextView(this@MainActivity).apply {
                text = "字級示意（實際大小請看下方鍵盤）"
                setTextColor(palette.status)
                textSize = 12f
            })
            val previewFallback = KeyboardFont.defaultTypeface(this@MainActivity)
            val preview = TextView(this@MainActivity).apply {
                text = "ㄅ ㄆ ㄇ ㄈ　ㄧ ㄨ ㄩ　ˊ ˇ ˋ ˙"
                setTextColor(palette.title)
                setPadding(0, dp(8), 0, dp(8))
            }
            metricRefreshers["zhuyin_preview"] = {
                preview.typeface = KeyboardFont.choose(preview.text.toString(),
                    KeyboardFont.load(this@MainActivity), previewFallback)
                preview.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,
                    KeyboardMetrics.current(this@MainActivity).zhuyinFontSize)
            }
            metricRefreshers.getValue("zhuyin_preview").invoke()
            addView(preview)

            val presetRow = row()
            presetRow.addView(button("Pixel 預設", palette.debugPixel) {
                KeyboardMetrics.applyPreset(this@MainActivity, KeyboardMetrics.PRESET_PIXEL)
                toast("已套用 Pixel 預設")
            }, rowWeight())
            presetRow.addView(button("iOS 預設", palette.debugIos) {
                KeyboardMetrics.applyPreset(this@MainActivity, KeyboardMetrics.PRESET_IOS)
                toast("已套用 iOS 預設")
            }, rowWeight())
            addView(presetRow)

            addView(metricSlider("按鍵高度", KeyboardMetrics.KEY_KEY_HEIGHT, 34f, 70f))
            addView(metricSlider("水平間距", KeyboardMetrics.KEY_HORIZONTAL_GAP, 0f, 14f))
            addView(metricSlider("垂直間距", KeyboardMetrics.KEY_VERTICAL_GAP, 0f, 14f))
            addView(metricSlider("左右內距", KeyboardMetrics.KEY_HORIZONTAL_PADDING, 0f, 20f))
            addView(metricSlider("下方留白（鍵盤往上移）", KeyboardMetrics.KEY_BOTTOM_PADDING, 0f, 50f))
            addView(metricSlider("功能鍵寬度", KeyboardMetrics.KEY_FUNCTION_KEY_WIDTH, 0.7f, 2.4f))
            addView(metricSlider("空白鍵寬度比例", KeyboardMetrics.KEY_SPACEBAR_RATIO, 2.5f, 7f))
            addView(metricSlider("候選列高度", KeyboardMetrics.KEY_CANDIDATE_BAR_HEIGHT, 24f, 64f))
            addView(metricSlider("候選字大小", KeyboardMetrics.KEY_CANDIDATE_FONT_SIZE, 14f, 28f))
            addView(oneHandedSettings())
            addView(hapticSettings())
            addView(keySoundSettings())
            addView(returnKeySettings())
            addView(keyPredictionSettings())
        }
    }

    private fun keySoundSettings(): LinearLayout {
        val volumeLabel = TextView(this).apply {
            setTextColor(palette.status)
            textSize = 13f
            text = "按鍵音音量: ${KeyboardSound.volume(this@MainActivity)}"
        }
        val volume = SeekBar(this).apply {
            max = 100
            progress = KeyboardSound.volume(this@MainActivity)
            isEnabled = KeyboardSound.enabled(this@MainActivity)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    KeyboardSound.setVolume(this@MainActivity, progress)
                    volumeLabel.text = "按鍵音音量: $progress"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    KeyboardSound.play(this@MainActivity, android.media.AudioManager.FX_KEYPRESS_STANDARD)
                }
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle("按鍵音"))
            addView(android.widget.Switch(this@MainActivity).apply {
                text = "按鍵時播放聲音"
                setTextColor(palette.title)
                isChecked = KeyboardSound.enabled(this@MainActivity)
                setOnCheckedChangeListener { _, checked ->
                    KeyboardSound.setEnabled(this@MainActivity, checked)
                    volume.isEnabled = checked
                    if (checked) {
                        KeyboardSound.play(this@MainActivity, android.media.AudioManager.FX_KEYPRESS_STANDARD)
                    }
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "獨立於系統「觸控音效」設定。手機在靜音或震動模式時不會發出聲音。"
                setTextColor(palette.status)
                textSize = 12f
            })
            addView(volumeLabel)
            addView(volume)
        }
    }

    private fun hapticSettings(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle("按鍵震動"))
            @Suppress("DEPRECATION")
            val vibrator = getSystemService(VIBRATOR_SERVICE) as? android.os.Vibrator
            val current = KeyHaptics.level(this@MainActivity)
            addView(android.widget.RadioGroup(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                KeyHaptics.LABELS.forEachIndexed { level, label ->
                    addView(android.widget.RadioButton(this@MainActivity).apply {
                        id = android.view.View.generateViewId()
                        text = label
                        setTextColor(palette.title)
                        isChecked = level == current
                        setOnClickListener {
                            KeyHaptics.setLevel(this@MainActivity, level)
                            KeyHaptics.play(this@MainActivity, vibrator)
                        }
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "點一下就會震給你感覺，再點一次可重試。都很弱的話，請看手機設定裡「觸控震動」的強度是否太低或關閉。"
                setTextColor(palette.status)
                textSize = 12f
            })
        }

    private fun oneHandedSettings(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle("單手鍵盤"))
            val choices = listOf(
                OneHandedLayout.OFF to "關閉",
                OneHandedLayout.LEFT to "靠左",
                OneHandedLayout.RIGHT to "靠右"
            )
            val current = KeyboardMetrics.oneHandedSide(this@MainActivity)
            addView(android.widget.RadioGroup(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                choices.forEach { (side, label) ->
                    addView(android.widget.RadioButton(this@MainActivity).apply {
                        id = android.view.View.generateViewId()
                        text = label
                        setTextColor(palette.title)
                        isChecked = side == current
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) KeyboardMetrics.setOneHandedSide(this@MainActivity, side)
                        }
                    })
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "按鍵縮到一邊，方便單手打字。打字時在空白鍵上快速往左或往右滑，鍵盤就移到那一邊；往回滑一次回到全寬。長按空白鍵再滑仍是移動游標。"
                setTextColor(palette.status)
                textSize = 12f
            })
        }

    private fun returnKeySettings(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle("換行鍵"))
            addView(android.widget.Switch(this@MainActivity).apply {
                text = "注音未選完時，換行鍵選字後同時換行"
                setTextColor(palette.title)
                isChecked = ReturnKeyOptions.confirmThenNewline(this@MainActivity)
                setOnCheckedChangeListener { _, checked ->
                    ReturnKeyOptions.setConfirmThenNewline(this@MainActivity, checked)
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "關閉時（預設），打完聲調後右下角顯示「選定」，按下只選字；開啟時顯示「換行」，按下選第一個候選字並換行。"
                setTextColor(palette.status)
                textSize = 12f
            })
        }

    private fun keyPredictionSettings(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle("按鍵預測"))
            addView(android.widget.Switch(this@MainActivity).apply {
                text = "按在兩個注音鍵之間時，判給比較可能的那一個"
                setTextColor(palette.title)
                isChecked = KeyPredictionOptions.enabled(this@MainActivity)
                setOnCheckedChangeListener { _, checked ->
                    KeyPredictionOptions.setEnabled(this@MainActivity, checked)
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "依你正在打的注音，猜下一個最可能的鍵，暗中放大它的感應範圍，按鍵外觀不變。按在鍵的正中間一定是那個鍵。"
                setTextColor(palette.status)
                textSize = 12f
            })
            addView(sectionTitle("手指學習"))
            addView(android.widget.Switch(this@MainActivity).apply {
                text = "記住我按鍵時習慣偏哪邊"
                setTextColor(palette.title)
                isChecked = TouchLearningStore.enabled(this@MainActivity)
                setOnCheckedChangeListener { _, checked ->
                    TouchLearningStore.setEnabled(this@MainActivity, checked)
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "打注音時，鍵與鍵交界的判定會慢慢往你習慣的方向移，按鍵外觀不變，按在鍵的正中間一定是那個鍵。" +
                    "只記每個鍵平均偏多少，不記你打了什麼；資料只留在手機裡。"
                setTextColor(palette.status)
                textSize = 12f
            })
            addView(button("清除手指學習", palette.danger) {
                TouchLearningStore.clear(this@MainActivity)
                toast("已清除手指學習，重新開始記")
            })
            addView(sectionTitle("按鍵放大預覽"))
            addView(android.widget.Switch(this@MainActivity).apply {
                text = "按下按鍵時，在上方顯示放大的字"
                setTextColor(palette.title)
                isChecked = KeyPreviewOptions.enabled(this@MainActivity)
                setOnCheckedChangeListener { _, checked ->
                    KeyPreviewOptions.setEnabled(this@MainActivity, checked)
                }
            })
        }

    private fun sectionTitle(textValue: String): TextView =
        TextView(this).apply {
            text = textValue
            textSize = 16f
            setTextColor(palette.title)
            setPadding(0, dp(10), 0, dp(8))
        }

    private fun refreshKeyboardFontPreview() {
        metricRefreshers["zhuyin_preview"]?.invoke()
    }

    private fun metricSlider(labelText: String, key: String, min: Float, max: Float): LinearLayout {
        val prefs = KeyboardMetrics.prefs(this)
        val current = KeyboardMetrics.current(this)
        val initial = prefs.getFloat(key, metricValue(current, key)).coerceIn(min, max)
        val label = TextView(this).apply {
            setTextColor(palette.status)
            textSize = 13f
        }
        val seek = SeekBar(this).apply {
            this.max = ((max - min) * SLIDER_SCALE).toInt()
            progress = ((initial - min) * SLIDER_SCALE).toInt()
            setOnSeekBarChangeListener(simpleSeekBarListener { progressValue ->
                val value = min + progressValue / SLIDER_SCALE
                prefs.edit().putFloat(key, value).apply()
                label.text = "$labelText: ${formatMetric(value)}"
            })
        }
        label.text = "$labelText: ${formatMetric(initial)}"
        metricRefreshers[key] = {
            val value = metricValue(KeyboardMetrics.current(this), key).coerceIn(min, max)
            seek.progress = ((value - min) * SLIDER_SCALE).toInt()
            label.text = "$labelText: ${formatMetric(value)}"
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(seek)
        }
    }

    private fun simpleSeekBarListener(onChange: (Int) -> Unit): SeekBar.OnSeekBarChangeListener =
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChange(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

    private fun metricValue(metrics: KeyboardLayoutMetrics, key: String): Float = when (key) {
        KeyboardMetrics.KEY_ZHUYIN_FONT_SIZE -> metrics.zhuyinFontSize
        KeyboardMetrics.KEY_KEY_HEIGHT -> metrics.keyHeight
        KeyboardMetrics.KEY_HORIZONTAL_GAP -> metrics.horizontalGap
        KeyboardMetrics.KEY_VERTICAL_GAP -> metrics.verticalGap
        KeyboardMetrics.KEY_ROW_OFFSET_1 -> metrics.rowOffset1
        KeyboardMetrics.KEY_ROW_OFFSET_2 -> metrics.rowOffset2
        KeyboardMetrics.KEY_ROW_OFFSET_3 -> metrics.rowOffset3
        KeyboardMetrics.KEY_HORIZONTAL_PADDING -> metrics.keyboardHorizontalPadding
        KeyboardMetrics.KEY_TOP_PADDING -> metrics.keyboardTopPadding
        KeyboardMetrics.KEY_BOTTOM_PADDING -> metrics.keyboardBottomPadding
        KeyboardMetrics.KEY_FUNCTION_KEY_WIDTH -> metrics.functionKeyWidth
        KeyboardMetrics.KEY_SPACEBAR_RATIO -> metrics.spacebarWidthRatio
        KeyboardMetrics.KEY_CANDIDATE_BAR_HEIGHT -> metrics.candidateBarHeight
        KeyboardMetrics.KEY_CANDIDATE_FONT_SIZE -> metrics.candidateFontSize
        else -> 0f
    }

    private fun formatMetric(value: Float): String =
        String.format(java.util.Locale.US, "%.1f", value)

    private fun zhuyinPad(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(8))
            // Eight equal columns so every key stays visible; no horizontal scrolling.
            addView(symbolRow(listOf("ㄅ", "ㄆ", "ㄇ", "ㄈ", "ㄉ", "ㄊ", "ㄋ", "ㄌ")))
            addView(symbolRow(listOf("ㄍ", "ㄎ", "ㄏ", "ㄐ", "ㄑ", "ㄒ", "ㄓ", "ㄔ")))
            addView(symbolRow(listOf("ㄕ", "ㄖ", "ㄗ", "ㄘ", "ㄙ", "ㄧ", "ㄨ", "ㄩ")))
            addView(symbolRow(listOf("ㄚ", "ㄛ", "ㄜ", "ㄝ", "ㄞ", "ㄟ", "ㄠ", "ㄡ")))
            addView(symbolRow(listOf("ㄢ", "ㄣ", "ㄤ", "ㄥ", "ㄦ", "ˉ", "ˊ", "ˇ")))
            addView(symbolRow(listOf("ˋ", "˙", "退格", "清注音")))
        }

    private fun symbolRow(symbols: List<String>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            symbols.forEach { addView(symbolButton(it)) }
        }

    private fun symbolButton(symbol: String): Button =
        Button(this).apply {
            text = symbol
            textSize = if (symbol.length == 1) 18f else 13f
            isAllCaps = false
            setTextColor(palette.inputText)
            setBackgroundColor(palette.chipBackground)
            setOnClickListener {
                when (symbol) {
                    "退格" -> {
                        val current = zhuyinInput.text.toString()
                        if (current.isNotEmpty()) {
                            zhuyinInput.setText(current.dropLast(1))
                            zhuyinInput.setSelection(zhuyinInput.text.length)
                        }
                    }
                    "清注音" -> zhuyinInput.setText("")
                    else -> {
                        zhuyinInput.append(symbol)
                        zhuyinInput.setSelection(zhuyinInput.text.length)
                    }
                }
            }
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), if (symbol.length == 1) 1f else 3f).apply {
                marginEnd = dp(6)
                bottomMargin = dp(6)
            }
        }

    private fun editText(hintText: String): EditText =
        EditText(this).apply {
            hint = hintText
            textSize = 16f
            setTextColor(palette.inputText)
            setHintTextColor(palette.inputHint)
            backgroundTintList = ColorStateList.valueOf(palette.inputUnderline)
            setSingleLine(true)
            setPadding(dp(12), 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
            ).apply {
                bottomMargin = dp(8)
            }
        }

    private fun button(label: String, color: Int, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            setTextColor(palette.buttonText)
            setBackgroundColor(color)
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(50)
            ).apply {
                bottomMargin = dp(8)
            }
        }

    private fun row(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

    private fun rowWeight(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, dp(50), 1f).apply {
            marginEnd = dp(6)
            bottomMargin = dp(8)
        }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun applySystemThemeIfNeeded() {
        val next = ThemePalette.settings(this)
        if (::palette.isInitialized && next == palette) return
        palette = next
        if (::store.isInitialized) {
            val previousReading = if (::zhuyinInput.isInitialized) zhuyinInput.text.toString() else ""
            val previousWord = if (::wordInput.isInitialized) wordInput.text.toString() else ""
            val previousSearch = if (::searchInput.isInitialized) searchInput.text.toString() else ""
            buildLayout()
            zhuyinInput.setText(previousReading)
            wordInput.setText(previousWord)
            searchInput.setText(previousSearch)
            refreshList()
            if (::learningStatusText.isInitialized && ::learningToggleButton.isInitialized) {
                refreshLearningStatus()
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_FONT = 1005
        private const val REQUEST_RERANK_MODEL = 1006
        private const val REQUEST_IMPORT = 1001
        private const val REQUEST_EXPORT_DICTIONARY = 1002
        private const val REQUEST_EXPORT_WITH_LEARNING = 1004
        private const val SLIDER_SCALE = 10f
        private const val MAX_VISIBLE_ENTRIES = 500
    }
}
