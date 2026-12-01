package com.digieye.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager

class PermissionHelper(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "digieye_permission_helper"
        private const val REQUEST_PREFIX = "requested_"
    }

    enum class PermissionStatus {
        GRANTED,
        REQUESTED,
        DENIED
    }

    private val appContext = context.applicationContext

    fun checkAndRequestPermission(permission: String, explanation: String): Boolean {
        return checkAndRequestPermissions(
            permissions = listOf(permission),
            explanation = explanation,
            requestKey = permission
        ) == PermissionStatus.GRANTED
    }

    fun checkAndRequestPermissions(
        permissions: List<String>,
        explanation: String,
        requestKey: String
    ): PermissionStatus {
        val relevantPermissions = permissions
            .distinct()
            .filter { isPermissionRelevant(it) }

        if (relevantPermissions.isEmpty() || relevantPermissions.all { isPermissionGranted(it) }) {
            return PermissionStatus.GRANTED
        }

        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val alreadyRequested = prefs.getBoolean("$REQUEST_PREFIX$requestKey", false)
        if (alreadyRequested) {
            return PermissionStatus.DENIED
        }

        prefs.edit().putBoolean("$REQUEST_PREFIX$requestKey", true).apply()
        launchPermissionRequestActivity(relevantPermissions, explanation)
        return PermissionStatus.REQUESTED
    }

    fun buildStatusMessage(
        status: PermissionStatus,
        requestedMessage: String,
        deniedMessage: String
    ): String? {
        return when (status) {
            PermissionStatus.GRANTED -> null
            PermissionStatus.REQUESTED -> requestedMessage
            PermissionStatus.DENIED -> deniedMessage
        }
    }

    private fun launchPermissionRequestActivity(
        permissions: List<String>,
        explanation: String
    ) {
        val intent = Intent(appContext, PermissionRequestActivity::class.java).apply {
            putStringArrayListExtra(
                PermissionRequestActivity.EXTRA_PERMISSIONS,
                ArrayList(permissions)
            )
            putExtra(PermissionRequestActivity.EXTRA_EXPLANATION, explanation)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    private fun isPermissionRelevant(permission: String): Boolean {
        return when (permission) {
            Manifest.permission.BLUETOOTH_CONNECT -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            else -> true
        }
    }

    private fun isPermissionGranted(permission: String): Boolean {
        if (!isPermissionRelevant(permission)) return true

        return when (permission) {
            Manifest.permission.WRITE_SETTINGS -> Settings.System.canWrite(appContext)
            else -> ContextCompat.checkSelfPermission(
                appContext,
                permission
            ) == PackageManager.PERMISSION_GRANTED
        }
    }
}
