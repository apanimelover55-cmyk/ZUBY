package com.zuby.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.zuby.app.data.AppSettings
import com.zuby.app.data.SecretStore
import com.zuby.app.service.ZubyService

object Setup {
    const val TOTAL = 3

    fun accessibilityOn() = ZubyService.instance != null

    fun micAllowed(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun keySaved(context: Context, secrets: SecretStore): Boolean =
        secrets.openRouterKey.isNotBlank() || (AppSettings(context).freeBrain && secrets.geminiKey.isNotBlank())

    fun missing(context: Context, secrets: SecretStore): List<String> = buildList {
        if (!accessibilityOn()) add("turn on Accessibility")
        if (!micAllowed(context)) add("allow the microphone")
        if (!keySaved(context, secrets)) add("add your OpenRouter key or free Google AI key")
    }
}
