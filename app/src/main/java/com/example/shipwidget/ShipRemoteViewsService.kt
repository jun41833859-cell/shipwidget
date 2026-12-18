package com.example.shipwidget

import android.content.Intent
import android.widget.RemoteViewsService

class ShipRemoteViewsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val widgetId = intent.getIntExtra(ShipWidget.EXTRA_WIDGET_ID, -1)
        return ShipRemoteViewsFactory(applicationContext, widgetId)
    }
}
