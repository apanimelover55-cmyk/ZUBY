package com.zuby.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.zuby.app.data.SecretStore
import com.zuby.app.service.SpaceJumpService

object Setup {
    const val TOTAL = 3

    fun accessibilityOn() = SpaceJumpService.instance != null

    fun micAllowed(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun keySaved(secrets: SecretStore) = secrets.openRouterKey.isNotBlank()

    fun missing(context: Context, secrets: SecretStore): List<String> = buildList {
        if (!accessibilityOn()) add("turn on Accessibility")
        if (!micAllowed(context)) add("allow the microphone")
        if (!keySaved(secrets)) add("add your OpenRouter key")
    }
}
