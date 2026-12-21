package com.xxtcracked.neo.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.xxtcracked.neo.runtime.CliPluginManager

/**
 * Configuration dialog for entering a CLI plugin download URL (e.g. GitHub Releases)
 * and opening it in the system browser (zero in-app installer permission).
 */
@Composable
fun CliPluginInstallDialog(
    target: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val spec = CliPluginManager.specs[target.trim().lowercase()] ?: return
    var urlInput by remember(target) {
        mutableStateOf(CliPluginManager.getSavedUrlForTarget(context, target))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "下载 ${spec.displayName} 插件",
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "主软件不内嵌插件且不申请安装权限。请填写 ${spec.apkFileName} 的 GitHub Releases 下载地址，点击后将在系统浏览器中下载并安装。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("插件下载地址（直链或发布目录基址）") },
                    placeholder = { Text("https://github.com/.../releases/latest/download") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            val trimmed = urlInput.trim()
            val valid = trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            Button(
                enabled = valid,
                onClick = {
                    CliPluginManager.saveCustomUrl(context, spec.target, trimmed)
                    val resolved = CliPluginManager.getSavedUrlForTarget(context, spec.target)
                    onDismiss()
                    CliPluginManager.openDownloadInBrowser(context, spec.target, resolved)
                },
            ) {
                Text("保存并在浏览器打开")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
