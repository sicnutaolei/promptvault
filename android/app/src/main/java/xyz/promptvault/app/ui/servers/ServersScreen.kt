package xyz.promptvault.app.ui.servers

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xyz.promptvault.app.data.ServerProfile
import xyz.promptvault.app.ui.common.EmptyState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    state: ServersUiState,
    onBack: () -> Unit,
    onAdd: (String, Boolean) -> Unit,
    onTest: (String) -> Unit,
    onActivate: (String) -> Unit,
    onRemove: (String) -> Unit,
    onLogin: (String, String, String) -> Unit,
    onLogout: (String) -> Unit,
    onNoticeShown: () -> Unit,
) {
    var showAdd by remember { mutableStateOf(false) }
    var loginTarget by remember { mutableStateOf<ServerProfile?>(null) }
    var pendingRemove by remember { mutableStateOf<ServerProfile?>(null) }
    val snackbarHost = remember { SnackbarHostState() }

    LaunchedEffect(state.message, state.error) {
        val text = state.error ?: state.message ?: return@LaunchedEffect
        snackbarHost.showSnackbar(text)
        onNoticeShown()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        topBar = {
            TopAppBar(
                title = { Text("服务器") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) {
                Icon(Icons.Default.Add, contentDescription = "添加服务器")
            }
        },
    ) { padding ->
        if (state.servers.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = Icons.Default.List,
                    title = "还没有服务器",
                    message = "支持任何实现了 /api/v1 的 PromptVault 站点，填地址即可连接。默认要求 HTTPS。",
                    actionLabel = "添加服务器",
                    onAction = { showAdd = true },
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.servers, key = { it.id }) { server ->
                    ServerCard(
                        server = server,
                        active = server.id == state.activeId,
                        busy = state.busy,
                        testing = state.testingId == server.id,
                        checkResult = state.checks[server.id],
                        onTest = { onTest(server.id) },
                        onActivate = { onActivate(server.id) },
                        onLogin = { loginTarget = server },
                        onLogout = { onLogout(server.id) },
                        onRemove = { pendingRemove = server },
                    )
                }
                item {
                    Text(
                        text = "提示：切换服务器只影响浏览的数据源；各服务器的登录状态、草稿、最近浏览与待上传图片彼此独立。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }

        if (state.busy) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 3.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Text("正在连接服务器…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }

    if (showAdd) {
        AddServerDialog(
            busy = state.busy,
            onDismiss = { showAdd = false },
            onConfirm = { url, allowHttp ->
                showAdd = false
                onAdd(url, allowHttp)
            },
        )
    }

    loginTarget?.let { server ->
        LoginDialog(
            server = server,
            busy = state.busy,
            onDismiss = { loginTarget = null },
            onConfirm = { user, pass ->
                loginTarget = null
                onLogin(server.id, user, pass)
            },
        )
    }

    pendingRemove?.let { server ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text("移除服务器") },
            text = {
                Text(
                    "将删除本机保存的 ${server.name} 地址与登录状态，以及该服务器的本地草稿、最近浏览记录和待上传临时文件；不会影响服务器上的数据。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemove = null
                    onRemove(server.id)
                }) { Text("移除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemove = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ServerCard(
    server: ServerProfile,
    active: Boolean,
    busy: Boolean,
    testing: Boolean,
    checkResult: String?,
    onTest: () -> Unit,
    onActivate: () -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onRemove: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = server.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (active) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = "当前",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                IconButton(onClick = onRemove) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "移除",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = server.baseUrl,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = buildString {
                    append("API v")
                    append(server.apiVersion ?: "?")
                    append(" · ")
                    append(if (server.isLoggedIn) "已登录 ${server.username ?: ""}".trim() else "未登录")
                    if (server.isHttp) {
                        append(" · 明文 HTTP（已授权）")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (server.isLocallyExpired) {
                Text(
                    text = "登录凭证可能已过期，实际有效性以服务端校验为准。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            Row(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onTest, enabled = !testing && !busy) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        Text("测试中…")
                    } else {
                        Text("连接测试")
                    }
                }
                if (!active) {
                    Button(onClick = onActivate, enabled = !busy) { Text("切换到此服务器") }
                }
                if (server.isLoggedIn) {
                    OutlinedButton(onClick = onLogout, enabled = !busy) { Text("退出登录") }
                } else {
                    OutlinedButton(onClick = onLogin, enabled = !busy) { Text("登录") }
                }
            }

            checkResult?.let { result ->
                val failed = result.startsWith("连接失败")
                Text(
                    text = result,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun AddServerDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String, Boolean) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var allowInsecureHttp by remember { mutableStateOf(false) }
    val isHttp = url.trim().startsWith("http://", ignoreCase = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加服务器") },
        text = {
            Column {
                Text(
                    text = "填写站点根地址，例如 https://promptvault.example.com",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    label = { Text("服务器地址") },
                    placeholder = { Text("https://") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                )
                if (isHttp) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Checkbox(
                                checked = allowInsecureHttp,
                                onCheckedChange = { allowInsecureHttp = it },
                            )
                            Text(
                                text = "这是未加密的 HTTP 地址：同一网络内的他人可能看到或篡改传输内容（包括登录凭证）。仅建议在可信局域网使用，我确认已知晓风险。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(top = 10.dp, end = 8.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && url.isNotBlank() && (!isHttp || allowInsecureHttp),
                onClick = { onConfirm(url, isHttp && allowInsecureHttp) },
            ) { Text("连接") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun LoginDialog(
    server: ServerProfile,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    var username by remember { mutableStateOf(server.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("登录 ${server.name}") },
        text = {
            Column {
                Text(
                    text = "登录后可用 Bearer token 读取该服务器上的私有内容并新建/编辑/上传。凭证经系统密钥库加密后保存在本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    label = { Text("用户名") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && username.isNotBlank() && password.isNotBlank(),
                onClick = { onConfirm(username, password) },
            ) { Text("登录") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
