package io.github.bitpirate.companion

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class BoardWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { id ->
            val text = context.getSharedPreferences("widget", Context.MODE_PRIVATE)
                .getString("status", "No recorded session")
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val view = RemoteViews(context.packageName, R.layout.board_widget)
            view.setTextViewText(R.id.widget_status, text)
            view.setOnClickPendingIntent(R.id.widget_status, open)
            view.setOnClickPendingIntent(R.id.widget_root, open)
            manager.updateAppWidget(id, view)
        }
    }
    companion object {
        fun update(context: Context, status: String) {
            context.getSharedPreferences("widget", Context.MODE_PRIVATE).edit().putString("status", status).apply()
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, BoardWidget::class.java))
            if (ids.isNotEmpty()) BoardWidget().onUpdate(context, manager, ids)
        }
    }
}
