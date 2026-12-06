package com.laplacelist.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.chrome.LaPlaceEmblem
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceSecondaryButton
import com.laplace.ui.theme.LaPlaceRadius
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.LaPlaceApiClient
import kotlinx.coroutines.launch

@Composable
fun ConnectScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf(uiState.profiles.firstOrNull()?.label ?: "") }
    var serverUrl by remember { mutableStateOf(uiState.profiles.firstOrNull()?.serverUrl ?: "http://192.168.1.100:3721") }
    var apiKey by remember { mutableStateOf(uiState.profiles.firstOrNull()?.apiKey ?: "") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    val canSubmit = serverUrl.isNotBlank() && apiKey.isNotBlank() && !busy

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .consumeWindowInsets(WindowInsets.navigationBars)
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xl)
        ) {
            Spacer(modifier = Modifier.height(LaPlaceSpacing.md))

            LaPlaceEmblem(
                size = 76.dp,
                showContainer = true,
                tint = tokens.accent
            )

            Text(
                text = "LaPlace List",
                style = MaterialTheme.typography.headlineMedium,
                color = tokens.textPrimary
            )

            LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)) {
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("服务器地址") },
                        placeholder = { Text("http://192.168.1.100:3721") },
                        leadingIcon = { Icon(Icons.Rounded.Dns, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("账户密钥") },
                        placeholder = { Text("lp_live_…") },
                        leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("备注名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    message?.let { (text, ok) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.xs)
                        ) {
                            Icon(
                                imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = if (ok) tokens.success else tokens.danger,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ok) tokens.success else tokens.danger
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = LaPlaceSpacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
                    ) {
                        LaPlaceSecondaryButton(
                            label = "测试连接",
                            enabled = canSubmit,
                            onClick = {
                                busy = true
                                message = null
                                scope.launch {
                                    try {
                                        val (ms, verify) = LaPlaceApiClient.testConnection(serverUrl, apiKey)
                                        message = "连接正常 · ${ms}ms · v${verify.serverVersion}" to true
                                    } catch (e: Exception) {
                                        message = (e.message ?: "连接失败") to false
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )

                        LaPlacePrimaryButton(
                            label = if (busy) "连接中…" else "连接",
                            enabled = canSubmit,
                            loading = busy,
                            onClick = {
                                busy = true
                                message = null
                                scope.launch {
                                    try {
                                        repo.connect(label, serverUrl, apiKey)
                                    } catch (e: Exception) {
                                        message = (e.message ?: "连接失败") to false
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1.25f)
                        )
                    }
                }
            }

            if (uiState.profiles.isNotEmpty()) {
                LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "已保存节点",
                        style = MaterialTheme.typography.titleSmall,
                        color = tokens.textSecondary
                    )
                    Spacer(modifier = Modifier.height(LaPlaceSpacing.sm))
                    uiState.profiles.forEachIndexed { idx, profile ->
                        if (idx > 0) {
                            LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.xs))
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(LaPlaceRadius.Chip))
                                .clickable {
                                    label = profile.label
                                    serverUrl = profile.serverUrl
                                    apiKey = profile.apiKey
                                    scope.launch { repo.switchProfile(profile) }
                                }
                                .padding(vertical = LaPlaceSpacing.sm, horizontal = LaPlaceSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = profile.serverUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { repo.deleteProfile(profile.id) }) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "移除",
                                    tint = tokens.danger
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
