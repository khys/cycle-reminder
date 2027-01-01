package io.github.khys.cyclereminder

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 周期リマインダー
 *
 * v1.9 で画面だけ Jetpack Compose 化し、ウィジェットを Glance 化した。
 * 周期判定（CycleLogic）・通知（AlarmHelper / AlarmReceiver）・
 * 同期（SAF の JSON ファイル）・保存（Store）・診断レポート送信の
 * ロジックは従来の Java のまま。保存形式（filesDir/data.json と
 * 同期ファイルの JSON）も従来どおりで、既存データはそのまま読める。
 * 通知の発火条件・時刻（毎日 09:00、00:05 の日付切り替わり）も不変。
 *
 * 画面の状態は下のフィールドに持ち、Compose はその状態を描くだけに
 * する（デイリーチェックリスト v1.9 と同じ型）。データが変わったら
 * render() で uiTick を進めて再描画させる。
 */
class MainActivity : ComponentActivity() {

    companion object {
        private const val VERSION = "1.9"
        private const val REQ_SYNC_OPEN = 1001
        private const val REQ_SYNC_CREATE = 1002
        private const val REQ_POST_NOTIF = 1003
    }

    private var data: CycleLogic.Data = CycleLogic.Data()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var syncBusy = false

    // ---- 画面の状態 (Compose が読む) ----
    private var uiTick by mutableIntStateOf(0)
    private var reportSending by mutableStateOf(false)
    private var undoText by mutableStateOf<String?>(null)
    private var undoAction: (() -> Unit)? = null
    private val hideUndo = Runnable { undoText = null }

    // 新規追加フォームの状態
    private var formName by mutableStateOf("")
    private var formInterval by mutableStateOf("")
    private var formLastDoneDay by mutableStateOf<Long?>(null)
    private var formNeverDone by mutableStateOf(false)

    /** データ・設定が変わったら呼ぶ。Compose が uiTick を読んで描き直す。 */
    private fun render() {
        uiTick++
    }

    // ---------- lifecycle ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        data = Store.load(this)
        formLastDoneDay = Store.todayEpochDay()
        setContent {
            // アプリ色: 紫 #6A1B9A。元の色は#00796B（デイリーと同色）
            // だが見分けのため紫#6A1B9Aを採用（2027-01-01ユーザー決定）。
            // テーマ色ポリシーBの型として FlatTheme の accent に1つ渡す。
            // 「今日」チップもこの色に連動する（遅れ=赤・未来=薄灰との
            // 区別は保たれる）。アイコン地は同系の深い紫 #45165C。
            FlatTheme(accent = Color(0xFF6A1B9A)) {
                HomeScreen()
            }
        }
        AlarmHelper.scheduleAll(this)
        TaskWidgetProvider.requestUpdate(this)
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                REQ_POST_NOTIF,
            )
        }
        syncFromFile()
        // 未送信クラッシュ記録は起動時に自動送信する (失敗時は再送待ちに残る)。
        if (ReportLog.hasUnsentCrash(this)) {
            sendReport(
                "crash",
                ReportLog.buildReport(this, data, reportSyncLine()),
                false,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        render()
        syncFromFile()
    }

    // ---------- persistence + sync ----------
    private fun prefs(): SharedPreferences =
        getSharedPreferences("cycle_reminder", MODE_PRIVATE)

    private fun syncUri(): Uri? {
        val s = prefs().getString("syncUri", null)
        return if (s == null) null else Uri.parse(s)
    }

    /** ローカル保存 → ウィジェット更新 → 同期ファイルへ書き出し、をまとめて行う。 */
    private fun persist() {
        Store.save(this, data)
        TaskWidgetProvider.requestUpdate(this)
        writeSyncFile()
    }

    private fun syncFileName(): String? {
        val name = prefs().getString("syncFileName", null)
        if (!name.isNullOrEmpty()) return name
        val uri = syncUri() ?: return null
        return queryDisplayName(uri)
    }

    private fun queryDisplayName(uri: Uri): String {
        try {
            val c: Cursor? = contentResolver.query(uri, null, null, null, null)
            c?.use {
                if (it.moveToFirst()) {
                    val i = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) {
                        val name = it.getString(i)
                        if (!name.isNullOrEmpty()) return name
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        val seg = uri.lastPathSegment
        return if (!seg.isNullOrEmpty()) seg else "同期ファイル"
    }

    private fun formatSyncTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.JAPAN).format(Date(millis))

    private fun recordSyncOk() {
        prefs().edit().putLong("lastSyncAt", System.currentTimeMillis())
            .remove("lastSyncError").apply()
    }

    private fun recordSyncError(e: Exception) {
        var msg = e.message
        if (msg.isNullOrEmpty()) msg = e.javaClass.simpleName
        if (msg.length > 80) msg = msg.substring(0, 80)
        prefs().edit().putString(
            "lastSyncError",
            formatSyncTime(System.currentTimeMillis()) + " " + msg,
        ).apply()
    }

    /** 状態行2: 最終同期時刻、失敗時は理由を時刻つきで出す。 */
    private fun lastSyncLine(): String {
        val err = prefs().getString("lastSyncError", null)
        if (!err.isNullOrEmpty()) return "最終同期：失敗（$err）"
        val at = prefs().getLong("lastSyncAt", 0)
        if (at <= 0) return "最終同期：まだ同期していません"
        return "最終同期：" + formatSyncTime(at)
    }

    /** レポート本文用の同期状態。エラー詳細 (同期ファイル名等が混じりうる)
     * は含めず、状態と時刻だけにする。 */
    private fun reportSyncLine(): String {
        val err = prefs().getString("lastSyncError", null)
        if (!err.isNullOrEmpty()) return "最終同期：失敗"
        val at = prefs().getLong("lastSyncAt", 0)
        if (at <= 0) return "最終同期：まだ同期していません"
        return "最終同期：" + formatSyncTime(at)
    }

    private fun writeSyncFile() {
        val uri = syncUri() ?: return
        if (syncBusy) return
        syncBusy = true
        val json: String
        try {
            json = Store.toJson(data)
        } catch (e: Exception) {
            syncBusy = false
            recordSyncError(e)
            return
        }
        Thread {
            try {
                val os: OutputStream? =
                    contentResolver.openOutputStream(uri, "wt")
                if (os == null) throw java.io.IOException("ファイルを開けませんでした")
                os.use { it.write(json.toByteArray(StandardCharsets.UTF_8)) }
                recordSyncOk()
            } catch (e: Exception) {
                // Drive 側がオフライン等でもローカル動作は続ける。失敗は状態行に残す
                recordSyncError(e)
            } finally {
                syncBusy = false
            }
        }.start()
    }

    private fun syncFromFile() {
        syncFromFile(false)
    }

    /** 起動/復帰/手動: 同期ファイルを読み、差分があればマージして取り込む。 */
    private fun syncFromFile(manual: Boolean) {
        val uri = syncUri() ?: return
        if (syncBusy) return
        syncBusy = true
        Thread {
            var text: String? = null
            var error: Exception? = null
            try {
                val sb = StringBuilder()
                val input = contentResolver.openInputStream(uri)
                if (input != null) {
                    BufferedReader(
                        InputStreamReader(input, StandardCharsets.UTF_8),
                    ).use { br ->
                        var line = br.readLine()
                        while (line != null) {
                            sb.append(line)
                            line = br.readLine()
                        }
                    }
                }
                text = sb.toString()
            } catch (e: Exception) {
                error = e
            }
            val fileText = text
            val readError = error
            handler.post {
                syncBusy = false
                if (readError != null) {
                    recordSyncError(readError)
                    if (manual) render()
                    return@post
                }
                if (fileText.isNullOrBlank()) {
                    writeSyncFile() // 空ファイルには現状を書き込む
                    if (manual) render()
                    return@post
                }
                try {
                    val remote = Store.fromJson(fileText)
                    val merged = CycleLogic.merge(data, remote)
                    val changed = !CycleLogic.equalsData(merged, data)
                    if (changed) {
                        data = merged
                        Store.save(this@MainActivity, data)
                        TaskWidgetProvider.requestUpdate(this@MainActivity)
                    }
                    recordSyncOk()
                    // マージ結果がリモートと違う場合は書き戻して伝播させる
                    if (!CycleLogic.equalsData(merged, remote)) writeSyncFile()
                    if (changed || manual) render()
                } catch (e: Exception) {
                    recordSyncError(e)
                    if (manual) render()
                }
            }
        }.start()
    }

    // ---------- UI (Compose) ----------
    @Composable
    private fun HomeScreen() {
        // uiTick を読むことで、render() のたびに画面全体を描き直す。
        // データ本体は従来どおり data フィールドが持ち、ここでは読むだけ。
        val tick = uiTick
        val today = Store.todayEpochDay()
        val sorted = CycleLogic.sortedByTarget(data)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(FlatColors.Background)
                .safeDrawingPadding(),
        ) {
            // ヘッダー（白地＋アプリ色のアクセントバー）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(5.dp)
                        .height(30.dp)
                        .background(flatAccent(), RoundedCornerShape(3.dp)),
                )
                Text(
                    "周期リマインダー",
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    color = FlatColors.TextDark,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(FlatColors.Border),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(
                    when {
                        sorted.isEmpty() ->
                            "タスクがありません。下から追加してください"
                        else -> {
                            val due = sorted.count {
                                CycleLogic.targetDay(it) <= today
                            }
                            if (due > 0) {
                                "期限のタスクが $due 件あります" +
                                    "（全 ${sorted.size} 件）"
                            } else {
                                "全 ${sorted.size} 件" +
                                    "（期限のタスクはありません）"
                            }
                        }
                    },
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = FlatColors.TextDark,
                    modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
                )

                for (t in sorted) {
                    Spacer(Modifier.height(10.dp))
                    TaskCard(t, today)
                }

                Spacer(Modifier.height(18.dp))
                AddTaskCard()
                Spacer(Modifier.height(14.dp))
                SyncCard()
                Spacer(Modifier.height(14.dp))
                DiagCard()
                Spacer(Modifier.height(10.dp))
            }

            // undo bar (Snackbar 相当): 完了直後に数秒表示し、
            // 「元に戻す」で記録を取り消せる
            val undo = undoText
            if (undo != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF263238))
                        .padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        undo,
                        fontSize = 14.sp,
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "元に戻す",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF8F00),
                        modifier = Modifier
                            .clickable {
                                undoText = null
                                undoAction?.invoke()
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }

            Text(
                "CycleReminder v$VERSION",
                fontSize = 11.sp,
                color = FlatColors.Grey,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 8.dp),
            )
        }
    }

    @Composable
    private fun TaskCard(t: CycleLogic.TaskData, today: Long) {
        val target = CycleLogic.targetDay(t)
        val kind = CycleLogic.statusKind(target, today)
        FlatCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t.name,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = FlatColors.TextDark,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                // 状態チップ: 遅れ=赤 / 今日=アプリ色 / 未来=薄灰。
                // 今日の色は移行前から主色と同じで、意味の色と
                // アプリ色が重なっている（従来どおり）。
                val chipBg = when (kind) {
                    CycleLogic.STATUS_OVERDUE -> FlatColors.ErrorRed
                    CycleLogic.STATUS_TODAY -> flatAccent()
                    else -> Color(0xFFEEF3F2)
                }
                val chipFg = if (kind == CycleLogic.STATUS_FUTURE) {
                    FlatColors.TextDark
                } else {
                    Color.White
                }
                Text(
                    CycleLogic.relativeStatus(target, today),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = chipFg,
                    modifier = Modifier
                        .background(chipBg, RoundedCornerShape(16.dp))
                        .then(
                            if (kind == CycleLogic.STATUS_FUTURE) {
                                Modifier.border(
                                    1.dp,
                                    FlatColors.Border,
                                    RoundedCornerShape(16.dp),
                                )
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
            val last = CycleLogic.lastCompletionDay(t)
            Text(
                "目標日 " + CycleLogic.formatMonthDay(target) +
                    (if (last != null) {
                        "・前回 " + CycleLogic.formatMonthDay(last)
                    } else {
                        "・前回 なし"
                    }) +
                    "・" + t.intervalDays + "日ごと",
                fontSize = 13.sp,
                color = FlatColors.Grey,
                modifier = Modifier.padding(top = 6.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            ) {
                Spacer(Modifier.weight(1f))
                SmallChip("完了", primary = true) { promptComplete(t) }
                Spacer(Modifier.width(8.dp))
                SmallChip("履歴") { showHistory(t) }
                Spacer(Modifier.width(8.dp))
                SmallChip("編集") { promptEdit(t) }
                Spacer(Modifier.width(8.dp))
                SmallChip("削除", danger = true) { confirmDeleteTask(t) }
            }
        }
    }

    /** タスクカードの小さいピル（デイリーの SmallChip 型）。
     * 主操作（完了）だけアプリ色地・白文字、副操作は薄灰地・紺文字。 */
    @Composable
    private fun SmallChip(
        label: String,
        primary: Boolean = false,
        danger: Boolean = false,
        onClick: () -> Unit,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (primary) FontWeight.Bold else FontWeight.Normal,
            color = when {
                primary -> Color.White
                danger -> FlatColors.ErrorRed
                else -> FlatColors.Navy
            },
            modifier = Modifier
                .background(
                    if (primary) flatAccent() else FlatColors.SecondaryFill,
                    RoundedCornerShape(18.dp),
                )
                .then(
                    if (primary) {
                        Modifier
                    } else {
                        Modifier.border(
                            1.dp,
                            FlatColors.Border,
                            RoundedCornerShape(18.dp),
                        )
                    },
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 7.dp),
        )
    }

    @Composable
    private fun AddTaskCard() {
        FlatCard {
            SectionTitle("タスクを追加")
            Spacer(Modifier.height(10.dp))
            FlatTextField(
                formName,
                { formName = it },
                "タスク名（例：爪切り）",
            )
            // 狭幅・大きいフォントで両側ラベルが折り返さないよう、
            // ラベルを上に出して入力欄＋「日後」の行にする
            Text(
                "完了日から何日後が次の期限",
                fontSize = 15.sp,
                color = FlatColors.TextDark,
                modifier = Modifier.padding(top = 12.dp),
            )
            Row(
                modifier = Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.width(96.dp)) {
                    FlatTextField(
                        formInterval,
                        { formInterval = it },
                        "14",
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    "日後",
                    fontSize = 15.sp,
                    color = FlatColors.TextDark,
                )
            }

            // 「前回やった日」: ラベルの下に幅いっぱいの日付フィールド1つ、
            // その下に「まだやってない」チェック (ONでフィールド無効化)
            Text(
                "前回やった日",
                fontSize = 15.sp,
                color = FlatColors.TextDark,
                modifier = Modifier.padding(top = 12.dp),
            )
            val day = formLastDoneDay ?: Store.todayEpochDay()
            Text(
                formatFullDate(day) + "　▾",
                fontSize = 16.sp,
                color = FlatColors.TextDark,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .alpha(if (formNeverDone) 0.4f else 1f)
                    .background(Color.White, RoundedCornerShape(9.dp))
                    .border(1.dp, FlatColors.Border, RoundedCornerShape(9.dp))
                    .clickable(enabled = !formNeverDone) {
                        pickDate(day) { chosen -> formLastDoneDay = chosen }
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 4.dp),
            ) {
                FlatCheckbox(formNeverDone) { formNeverDone = it }
                Text(
                    "まだやってない（目標日は今日になります）",
                    fontSize = 14.sp,
                    color = FlatColors.TextDark,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { formNeverDone = !formNeverDone }
                        .padding(vertical = 6.dp),
                )
            }
            FlatButton("追加", onClick = { addTask() })
        }
    }

    private fun addTask() {
        val name = formName.trim()
        if (name.isEmpty()) {
            Toast.makeText(this, "タスク名を入力してください", Toast.LENGTH_SHORT)
                .show()
            return
        }
        val interval = formInterval.trim().toIntOrNull()
        if (interval == null) {
            Toast.makeText(this, "日数を入力してください", Toast.LENGTH_SHORT)
                .show()
            return
        }
        if (interval < 1) {
            Toast.makeText(this, "日数は1以上にしてください", Toast.LENGTH_SHORT)
                .show()
            return
        }
        val t = CycleLogic.TaskData()
        t.id = UUID.randomUUID().toString()
        t.name = name
        t.intervalDays = interval
        t.updatedAt = System.currentTimeMillis()
        val lastDone = formLastDoneDay
        if (!formNeverDone && lastDone != null) {
            val c = CycleLogic.Completion()
            c.id = UUID.randomUUID().toString()
            c.dateEpochDay = lastDone
            c.recordedAt = System.currentTimeMillis()
            t.completions.add(c)
            t.baseTargetEpochDay = lastDone + interval
        } else {
            t.baseTargetEpochDay = Store.todayEpochDay()
        }
        data.tasks.add(t)
        data.taskTombstones.remove(t.id)
        formName = ""
        formInterval = ""
        formLastDoneDay = Store.todayEpochDay()
        formNeverDone = false
        persist()
        render()
        Toast.makeText(this, "「$name」を追加しました", Toast.LENGTH_SHORT).show()
    }

    private fun formatFullDate(epochDay: Long): String {
        val ymd = CycleLogic.civilFromDays(epochDay)
        val c = Calendar.getInstance()
        c.set(ymd[0], ymd[1] - 1, ymd[2])
        val wd = arrayOf("日", "月", "火", "水", "木", "金", "土")
        return "${ymd[0]}年${ymd[1]}月${ymd[2]}日" +
            "（${wd[c.get(Calendar.DAY_OF_WEEK) - 1]}）"
    }

    @Composable
    private fun SyncCard() {
        FlatCard {
            SectionTitle("同期")
            val uri = syncUri()
            MutedText(
                if (uri == null) {
                    "同期ファイル：未設定"
                } else {
                    "同期ファイル：" + syncFileName()
                },
                modifier = Modifier.padding(top = 6.dp),
            )
            MutedText(
                lastSyncLine(),
                modifier = Modifier.padding(top = 2.dp),
            )
            // 狭幅・大きいフォントでもラベルが収まるよう縦並びにする
            // （デイリーチェックリストの同期カードと同じ型）
            Column(modifier = Modifier.padding(top = 4.dp)) {
                FlatOutlinedButton("同期ファイルを選ぶ", onClick = {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("同期ファイル")
                        .setItems(arrayOf("既存のファイルを選ぶ", "新しく作る")) { _, which ->
                            if (which == 0) {
                                val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                                i.addCategory(Intent.CATEGORY_OPENABLE)
                                i.type = "application/json"
                                i.addFlags(
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                                )
                                startActivityForResult(i, REQ_SYNC_OPEN)
                            } else {
                                val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                                i.addCategory(Intent.CATEGORY_OPENABLE)
                                i.type = "application/json"
                                i.putExtra(
                                    Intent.EXTRA_TITLE,
                                    "cycle-reminder-sync.json",
                                )
                                i.addFlags(
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                                )
                                startActivityForResult(i, REQ_SYNC_CREATE)
                            }
                        }
                        .setNegativeButton("キャンセル", null)
                        .show()
                })
                FlatOutlinedButton(
                    "今すぐ同期する",
                    onClick = { syncFromFile(true) },
                    enabled = uri != null,
                )
            }
            NoteText(
                "1台目で同期ファイルを作り、2台目では同じファイルを選んで" +
                    "ください。変更は自動で同期されます。",
                modifier = Modifier.padding(top = 10.dp),
            )
            NoteText(
                "通知は毎日 09:00 に期限のタスクをお知らせします（補助）。" +
                    "本命のリマインダーはホーム画面のウィジェットです。",
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }

    // ---------- 診断カード (レポート送信) ----------
    @Composable
    private fun DiagCard() {
        FlatCard {
            SectionTitle("診断")
            val at = ReportLog.lastSendAt(this@MainActivity)
            MutedText(
                when {
                    reportSending -> "レポートを送信中…"
                    at <= 0 -> "最終送信：まだ送信していません"
                    ReportLog.lastSendOk(this@MainActivity) ->
                        "最終送信：" + formatSyncTime(at) + " 成功"
                    else -> "最終送信：" + formatSyncTime(at) + " 失敗（" +
                        ReportLog.lastSendMessage(this@MainActivity) + "）"
                },
                modifier = Modifier.padding(top = 6.dp),
            )
            MutedText(
                "未送信のクラッシュ記録：" +
                    if (ReportLog.hasUnsentCrash(this@MainActivity)) {
                        "あり"
                    } else {
                        "なし"
                    },
                modifier = Modifier.padding(top = 2.dp),
            )
            Column(modifier = Modifier.padding(top = 4.dp)) {
                FlatOutlinedButton(
                    if (reportSending) "送信中…" else "レポートを送信",
                    onClick = {
                        sendReport(
                            "manual",
                            ReportLog.buildReport(
                                this@MainActivity,
                                data,
                                reportSyncLine(),
                            ),
                            true,
                        )
                    },
                    enabled = !reportSending,
                )
                val pending = ReportLog.pendingBody(this@MainActivity)
                if (pending != null && !reportSending) {
                    val kind = ReportLog.pendingKind(this@MainActivity)
                    FlatOutlinedButton(
                        "再送",
                        onClick = { sendReport(kind, pending, true) },
                    )
                }
            }
            NoteText(
                "不具合の調査用に、アプリの状態とログを送信します。" +
                    "タスク名や同期ファイルの中身は含まれません。",
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }

    /** レポートを即送信する。結果は診断カードの状態行に残し、
     * 失敗時は同じ本文を再送待ちとして保存する (共有シートなし)。 */
    private fun sendReport(kind: String, body: String, toastResult: Boolean) {
        if (reportSending) return
        reportSending = true
        render()
        Thread {
            ReportSender.send(this, kind, body) { ok, message ->
                handler.post {
                    reportSending = false
                    ReportLog.recordSendResult(this, ok, message, kind, body)
                    if (toastResult) {
                        Toast.makeText(this, message, Toast.LENGTH_SHORT)
                            .show()
                    }
                    render()
                }
            }
        }.start()
    }

    // ---------- actions ----------
    private fun pickDate(baseEpochDay: Long, cb: (Long) -> Unit) {
        val ymd = CycleLogic.civilFromDays(baseEpochDay)
        val cal = Calendar.getInstance()
        cal.set(ymd[0], ymd[1] - 1, ymd[2])
        val dlg = DatePickerDialog(
            this,
            { _, y, m, d -> cb(CycleLogic.daysFromCivil(y, m + 1, d)) },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH),
        )
        dlg.datePicker.maxDate = System.currentTimeMillis() // 未来日は選べない
        dlg.show()
    }

    private fun promptComplete(t: CycleLogic.TaskData) {
        AlertDialog.Builder(this)
            .setTitle("「" + t.name + "」を完了")
            .setItems(arrayOf("今日完了", "日付を選んで完了")) { _, which ->
                if (which == 0) {
                    addCompletion(t, Store.todayEpochDay())
                } else {
                    pickDate(Store.todayEpochDay()) { day ->
                        addCompletion(t, day)
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun addCompletion(t: CycleLogic.TaskData, dateEpochDay: Long) {
        val c = CycleLogic.Completion()
        c.id = UUID.randomUUID().toString()
        c.dateEpochDay = dateEpochDay
        c.recordedAt = System.currentTimeMillis()
        t.completions.add(c)
        persist()
        render()
        showUndo(
            "「" + t.name + "」を " +
                CycleLogic.formatMonthDay(dateEpochDay) + " に完了しました",
        ) {
            t.completions.remove(c)
            data.completionTombstones[c.id] = System.currentTimeMillis()
            persist()
            render()
        }
    }

    private fun showUndo(msg: String, action: () -> Unit) {
        undoAction = action
        undoText = msg
        handler.removeCallbacks(hideUndo)
        handler.postDelayed(hideUndo, 6000)
    }

    private fun showHistory(t: CycleLogic.TaskData) {
        val scroll = ScrollView(this)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val pad = (20 * resources.displayMetrics.density + 0.5f).toInt()
        val padV = (8 * resources.displayMetrics.density + 0.5f).toInt()
        box.setPadding(pad, padV, pad, padV)
        scroll.addView(box)

        val cs = ArrayList(t.completions)
        cs.sortWith { a, b ->
            if (a.dateEpochDay != b.dateEpochDay) {
                if (a.dateEpochDay > b.dateEpochDay) -1 else 1
            } else {
                if (a.recordedAt > b.recordedAt) -1 else 1
            }
        }
        if (cs.isEmpty()) {
            val empty = TextView(this)
            empty.text = "完了記録はまだありません"
            empty.textSize = 15f
            empty.setTextColor(android.graphics.Color.rgb(117, 117, 117))
            box.addView(empty)
        }
        var holder: AlertDialog? = null
        for (c in cs) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = android.view.Gravity.CENTER_VERTICAL
            val rowPad = (6 * resources.displayMetrics.density + 0.5f).toInt()
            row.setPadding(0, rowPad, 0, rowPad)
            val label = TextView(this)
            label.text = CycleLogic.formatMonthDay(c.dateEpochDay) + " に完了"
            label.textSize = 16f
            label.setTextColor(android.graphics.Color.rgb(33, 37, 41))
            row.addView(
                label,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ),
            )
            val del = TextView(this)
            del.text = "削除"
            del.textSize = 13f
            del.setTextColor(android.graphics.Color.rgb(198, 40, 40))
            val delPadH = (14 * resources.displayMetrics.density + 0.5f).toInt()
            val delPadV = (7 * resources.displayMetrics.density + 0.5f).toInt()
            del.setPadding(delPadH, delPadV, delPadH, delPadV)
            del.setOnClickListener {
                t.completions.remove(c)
                data.completionTombstones[c.id] = System.currentTimeMillis()
                persist()
                render()
                holder?.dismiss()
                Toast.makeText(
                    this,
                    "完了記録を削除しました（目標日を再計算しました）",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            row.addView(del)
            box.addView(row)
        }
        holder = AlertDialog.Builder(this)
            .setTitle("「" + t.name + "」の完了履歴")
            .setView(scroll)
            .setNegativeButton("閉じる", null)
            .show()
    }

    private fun promptEdit(t: CycleLogic.TaskData) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val pad = (20 * resources.displayMetrics.density + 0.5f).toInt()
        val padV = (8 * resources.displayMetrics.density + 0.5f).toInt()
        box.setPadding(pad, padV, pad, 0)
        val nameInput = EditText(this)
        nameInput.setText(t.name)
        nameInput.isSingleLine = true
        nameInput.hint = "タスク名"
        box.addView(nameInput)
        val intervalInput = EditText(this)
        intervalInput.setText(t.intervalDays.toString())
        intervalInput.isSingleLine = true
        intervalInput.inputType = InputType.TYPE_CLASS_NUMBER
        intervalInput.hint = "完了日から何日後か"
        box.addView(intervalInput)
        AlertDialog.Builder(this)
            .setTitle("タスクを編集")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val name = nameInput.text.toString().trim()
                val interval = intervalInput.text.toString().trim()
                    .toIntOrNull() ?: 0
                if (name.isEmpty() || interval < 1) {
                    Toast.makeText(
                        this,
                        "名前と1以上の日数を入力してください",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@setPositiveButton
                }
                t.name = name
                t.intervalDays = interval
                t.updatedAt = System.currentTimeMillis()
                persist()
                render()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun confirmDeleteTask(t: CycleLogic.TaskData) {
        AlertDialog.Builder(this)
            .setTitle("タスクを削除")
            .setMessage("「" + t.name + "」とその完了履歴を削除しますか？")
            .setPositiveButton("削除") { _, _ ->
                data.tasks.remove(t)
                data.taskTombstones[t.id] = System.currentTimeMillis()
                persist()
                render()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    // ---------- SAF result ----------
    @Deprecated("startActivityForResult の型を従来どおり維持する")
    override fun onActivityResult(req: Int, res: Int, intentData: Intent?) {
        super.onActivityResult(req, res, intentData)
        if (res != RESULT_OK || intentData?.data == null) return
        if (req != REQ_SYNC_OPEN && req != REQ_SYNC_CREATE) return
        val uri = intentData.data!!
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (ignored: Exception) {
        }
        prefs().edit().putString("syncUri", uri.toString())
            .putString("syncFileName", queryDisplayName(uri))
            .remove("lastSyncError").apply()
        Toast.makeText(this, "同期ファイルを設定しました", Toast.LENGTH_SHORT)
            .show()
        render()
        if (req == REQ_SYNC_CREATE) {
            writeSyncFile()
        } else {
            syncFromFile()
        }
    }
}
