package io.github.khys.cyclereminder

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * ホーム画面ウィジェット（本命）: 残っている全タスクを目標日順に
 * 「名前　目標日　相対ステータス」で表示する（前回日は出さない）。
 * 通知と違い、完了するまで残り続けるのが目的。
 * 行数は最大 MAX_ROWS 行まで、それ以上はフッターに「他 N 件」。
 *
 * v1.9 で RemoteViews から Glance 化した（文字行中心のため）。
 * プロバイダのクラス名は TaskWidgetProvider のまま。配置済み
 * ウィジェットはプロバイダの ComponentName で紐づくので、クラス名を
 * 変えなければ更新しても配置は残る（設定画面は元々無い）。
 * 見た目は従来どおり白地・黒文字（ダーク化はしていない）。
 * 更新契機も従来どおり: データ変更のたび（requestUpdate）＋
 * 30分間隔（widget_tasks_info の updatePeriodMillis）＋
 * 日付切り替わり 00:05（AlarmReceiver）。
 */
class TaskWidgetProvider : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TaskGlanceWidget()

    companion object {
        /** 全配置の再描画（Java の呼び出し元からも使う従来の入口）。 */
        @JvmStatic
        fun requestUpdate(ctx: Context) {
            val appContext = ctx.applicationContext
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                try {
                    val mgr = AppWidgetManager.getInstance(appContext)
                    val ids = mgr.getAppWidgetIds(
                        ComponentName(appContext, TaskWidgetProvider::class.java),
                    )
                    for (id in ids) {
                        updateTaskWidget(appContext, id)
                    }
                } catch (error: Exception) {
                    ReportLog.log(
                        appContext,
                        "widget glance updateAll failed " +
                            error.javaClass.simpleName,
                    )
                }
            }
        }
    }
}

class TaskGlanceWidget : GlanceAppWidget() {

    // データ自体は従来どおり filesDir/data.json（Store）が持ち、
    // Glance 状態には再描画を促すリビジョンだけを持つ（外部の
    // データを読むだけだと、保存後に表示が古いままになることが
    // あるため。ホームウィジェット／スキャンで確認済みの型）。
    override val stateDefinition: GlanceStateDefinition<*> =
        PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            TaskWidgetContent()
        }
    }
}

private val RevisionKey = intPreferencesKey("taskRevision")

/** 1配置分の再描画。 */
suspend fun updateTaskWidget(context: Context, appWidgetId: Int) {
    try {
        val glanceId =
            GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId)
        updateAppWidgetState(
            context,
            PreferencesGlanceStateDefinition,
            glanceId,
        ) { prefs ->
            prefs.toMutablePreferences().apply {
                this[RevisionKey] = (prefs[RevisionKey] ?: 0) + 1
            }
        }
        TaskGlanceWidget().update(context, glanceId)
    } catch (error: Exception) {
        ReportLog.log(
            context,
            "widget glance update id=" + appWidgetId +
                " failed " + error.javaClass.simpleName,
        )
    }
}

private const val MAX_ROWS = 8

// ウィジェットの色。「今日」だけアプリ色の紫 #6A1B9A に連動させる
// （元の色は#00796B（デイリーと同色）だが見分けのため紫#6A1B9Aを
// 採用（2027-01-01ユーザー決定）。遅れ=赤・未来=濃灰との区別は不変）。
private val WidgetBackground = Color.White
private val TitleColor = Color(0xFF212529)
private val OverdueColor = Color(0xFFC62828)
private val TodayColor = Color(0xFF6A1B9A)
private val NormalColor = Color(0xFF212529)
private val FooterColor = Color(0xFF757575)

@Composable
private fun TaskWidgetContent() {
    // リビジョンを読むことで、保存のたびに再描画される。
    currentState<Preferences>()[RevisionKey]
    val context = LocalContext.current
    val data = Store.load(context)
    val today = Store.todayEpochDay()
    val sorted = CycleLogic.sortedByTarget(data)

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(WidgetBackground))
            .clickable(actionStartActivity<MainActivity>())
            .padding(12.dp),
    ) {
        Text(
            text = if (sorted.isEmpty()) {
                "周期リマインダー"
            } else {
                "周期リマインダー（" + sorted.size + "件）"
            },
            maxLines = 1,
            style = TextStyle(
                color = ColorProvider(TitleColor),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
        val shown = minOf(sorted.size, MAX_ROWS)
        for (i in 0 until shown) {
            val t = sorted[i]
            val target = CycleLogic.targetDay(t)
            val kind = CycleLogic.statusKind(target, today)
            Spacer(modifier = GlanceModifier.height(3.dp))
            Text(
                text = t.name + "　" + CycleLogic.formatMonthDay(target) +
                    "　" + CycleLogic.relativeStatus(target, today),
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(
                        when (kind) {
                            CycleLogic.STATUS_OVERDUE -> OverdueColor
                            CycleLogic.STATUS_TODAY -> TodayColor
                            else -> NormalColor
                        },
                    ),
                    fontSize = 14.sp,
                ),
            )
        }
        if (sorted.isEmpty()) {
            Spacer(modifier = GlanceModifier.height(4.dp))
            Text(
                text = "タスクがありません",
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(FooterColor),
                    fontSize = 12.sp,
                ),
            )
        } else if (sorted.size > MAX_ROWS) {
            Spacer(modifier = GlanceModifier.height(4.dp))
            Text(
                text = "他 " + (sorted.size - MAX_ROWS) + " 件（タップで開く）",
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(FooterColor),
                    fontSize = 12.sp,
                ),
            )
        }
    }
}
