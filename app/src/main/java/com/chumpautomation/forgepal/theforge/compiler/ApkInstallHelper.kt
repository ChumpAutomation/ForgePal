package com.chumpautomation.forgepal.theforge.compiler

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

sealed class ApkInstallAction {
    data class LaunchInstaller(val intent: Intent) : ApkInstallAction()
    data class RequestUnknownSources(val settingsIntent: Intent) : ApkInstallAction()
    data class Error(val message: String) : ApkInstallAction()
}

object ApkInstallHelper {
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun buildInstallIntent(
        context: Context,
        apkFile: File,
        canInstallOverride: Boolean? = null,
        uriOverride: ((File) -> Uri)? = null,
    ): ApkInstallAction {
        if (!apkFile.isFile || apkFile.length() == 0L) {
            return ApkInstallAction.Error("APK file does not exist or is empty: ${apkFile.name}")
        }

        val canInstall = canInstallOverride ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

        if (!canInstall && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return ApkInstallAction.RequestUnknownSources(settingsIntent)
        }

        return runCatching {
            val authority = "${context.packageName}.fileprovider"
            val contentUri = uriOverride?.invoke(apkFile)
                ?: FileProvider.getUriForFile(context, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ApkInstallAction.LaunchInstaller(intent)
        }.getOrElse { err ->
            ApkInstallAction.Error("Could not build installer intent: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    fun buildShareIntent(
        context: Context,
        apkFile: File,
    ): Result<Intent> = runCatching {
        require(apkFile.isFile && apkFile.length() > 0L) { "APK file not found: ${apkFile.name}" }
        val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        Intent(Intent.ACTION_SEND).apply {
            type = APK_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
