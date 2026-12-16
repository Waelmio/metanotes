package app.metanotes.ui.login

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.metanotes.R
import app.metanotes.ui.common.failureText
import app.metanotes.ui.theme.LocalExtraColors
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The whole login, from the address to "Connected as …" ([LoginViewModel] has the pages). [onClose] is called
 * when it ends (made, renewed or given up) or Back leaves its first page.
 */
@Composable
fun LoginScreen(
    mode: LoginMode,
    onClose: () -> Unit,
    vm: LoginViewModel = hiltViewModel<LoginViewModel, LoginViewModel.Factory>(key = "login-$mode") { it.create(mode) },
) {
    val context = LocalContext.current
    BackHandler { if (!vm.back()) onClose() }
    LaunchedEffect(vm.finished) { if (vm.finished) onClose() }

    val askLocal = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.localNetworkAnswer(it) }
    LaunchedEffect(vm.askLocalNetwork) { if (vm.askLocalNetwork) askLocal.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }

    LaunchedEffect(vm.openBrowser) {
        val url = vm.openBrowser ?: return@LaunchedEffect
        vm.browserOpened()
        if (!openInBrowser(context, url)) vm.noBrowser()
    }

    // The scan page opens either way: without the camera, "Read it from a picture" still works.
    var cameraAllowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraAllowed = granted
        if (!granted) vm.cameraDenied()
    }
    val scan = {
        vm.showScan()
        if (!cameraAllowed) askCamera.launch(Manifest.permission.CAMERA)
    }

    when (vm.step) {
        LoginStep.Address -> AddressPage(vm, onBack = onClose)
        LoginStep.Browser -> BrowserPage(vm)
        LoginStep.AppPassword -> AppPasswordPage(vm, onScan = scan)
        LoginStep.Scan -> QrScanPage(
            cameraAllowed = cameraAllowed,
            problem = vm.problem?.let { problemText(it) },
            onCode = vm::qrCode,
            onNoCodeInPicture = vm::noCodeInPicture,
            onTypeIn = { vm.back() },
        )
        LoginStep.Connected -> ConnectedPage(vm)
    }

    vm.certificate?.let { q ->
        CertificateDialog(q, onTrust = vm::trustCertificate, onCancel = vm::refuseCertificate)
    }
    if (vm.explainLocalNetwork) LocalNetworkDialog(onContinue = vm::continueToLocalNetwork, onCancel = vm::cancelLocalNetwork)
    vm.uploadQuestion?.let { n ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(pluralStringResource(R.plurals.upload_title, n, n)) },
            text = { Text(stringResource(R.string.upload_text)) },
            confirmButton = { TextButton(onClick = vm::upload) { Text(stringResource(R.string.upload)) } },
            dismissButton = { TextButton(onClick = vm::cancelLogin) { Text(stringResource(R.string.upload_cancel)) } },
        )
    }
}

/** Opens [url] in a Custom Tab (the browser, on top of the app). False if the phone has no browser. */
private fun openInBrowser(context: Context, url: String): Boolean = try {
    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, url.toUri())
    true
} catch (e: ActivityNotFoundException) {
    false
}

// ---- pages ----

/** A login page: back arrow, scrolling content, and the buttons kept at the bottom. */
@Composable
private fun Page(onBack: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 24.dp, top = 8.dp, bottom = 24.dp)) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
            else Spacer(Modifier.height(48.dp))
            Column(Modifier.padding(start = 12.dp), content = content)
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp, modifier = Modifier.padding(top = 8.dp, bottom = 10.dp))
}

@Composable
private fun Para(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 15.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

@Composable
private fun Problem(vm: LoginViewModel) {
    vm.problem?.let { Text(problemText(it), color = MaterialTheme.colorScheme.error, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 12.dp)) }
}

@Composable
private fun PrimaryButton(text: String, busyText: String?, busy: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Button(onClick = onClick, enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(26.dp)) {
        if (busy && busyText != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = c.onPrimary)
                Text(busyText, Modifier.padding(start = 10.dp))
            }
        } else Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SecondaryButton(text: String, icon: Int? = null, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(onClick = onClick, modifier = modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(24.dp)) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(20.dp).padding(end = 0.dp), tint = MaterialTheme.colorScheme.onSurface)
        if (icon != null) Spacer(Modifier.size(8.dp))
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, enabled: Boolean, keyboard: KeyboardOptions, password: Boolean = false, onDone: (() -> Unit)? = null) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = keyboard,
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }, onGo = { onDone?.invoke() }),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
    )
}

/** "Sync with Nextcloud": the server address, Connect (browser login), and the app-password link under the box. */
@Composable
private fun AddressPage(vm: LoginViewModel, onBack: () -> Unit) {
    val relogin = vm.mode == LoginMode.RELOGIN
    Page(onBack) {
        if (relogin) {
            Heading(stringResource(R.string.relogin_title))
            Para(stringResource(R.string.relogin_text, vm.account?.userName.orEmpty(), hostOf(vm.address)))
            Text(stringResource(R.string.login_server_address), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 28.dp, bottom = 6.dp))
            Text(vm.address, fontSize = 16.sp)
        } else {
            Heading(stringResource(R.string.login_title))
            Para(stringResource(R.string.login_text))
            Spacer(Modifier.height(18.dp))
            Field(
                stringResource(R.string.login_server_address), vm.address, { vm.address = it }, !vm.busy,
                KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                onDone = vm::connect,
            )
            Text(stringResource(R.string.login_https_hint), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
        TextButton(onClick = vm::showAppPassword, enabled = !vm.busy, modifier = Modifier.padding(top = 4.dp).padding(start = 0.dp)) {
            Text(stringResource(R.string.login_with_app_password), fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        Problem(vm)
        Spacer(Modifier.height(32.dp))
        PrimaryButton(stringResource(if (relogin) R.string.login_in_browser else R.string.login_connect), stringResource(R.string.login_checking), vm.busy, vm::connect)
        Text(
            stringResource(R.string.setup_privacy),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
        )
    }
}

/** "Approve in your browser", with the small picture of Nextcloud's page from the mockup. */
@Composable
private fun BrowserPage(vm: LoginViewModel) {
    val c = MaterialTheme.colorScheme
    Page(onBack = null) {
        Column(Modifier.fillMaxWidth().border(1.dp, c.outlineVariant, RoundedCornerShape(18.dp))) {
            Row(
                Modifier.fillMaxWidth().height(36.dp).background(c.surfaceContainer, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(14.dp), tint = c.onSurfaceVariant)
                Text(hostOf(vm.address) + "/login/v2/flow", fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.browser_card_title), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.browser_card_text), fontSize = 13.sp, color = c.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp, bottom = 14.dp))
                Box(Modifier.fillMaxWidth().height(40.dp).background(Color(0xFF3A3A40), RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.browser_card_grant), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Heading(stringResource(R.string.browser_title))
        Para(stringResource(R.string.browser_text))
        Para(stringResource(R.string.browser_text_revoke), Modifier.padding(top = 12.dp))
        if (vm.browserMayWarn) Para(stringResource(R.string.browser_self_signed), Modifier.padding(top = 12.dp))
        Row(Modifier.padding(top = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp, color = c.primary, trackColor = c.primaryContainer)
            Text(
                stringResource(if (vm.busy) R.string.login_checking else R.string.browser_waiting),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        if (vm.waitingOffline) Para(stringResource(R.string.browser_offline), Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(40.dp))
        SecondaryButton(stringResource(R.string.browser_again), onClick = vm::openBrowserAgain)
        TextButton(onClick = vm::cancelWaiting, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(stringResource(R.string.cancel), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant)
        }
    }
}

/** "Log in with an app password": Scan QR code on top, then server, user name and app password. */
@Composable
private fun AppPasswordPage(vm: LoginViewModel, onScan: () -> Unit) {
    val relogin = vm.mode == LoginMode.RELOGIN
    Page({ vm.back() }) {
        Heading(stringResource(R.string.app_password_title))
        Para(stringResource(if (vm.fromCode) R.string.app_password_filled else R.string.app_password_text))
        Spacer(Modifier.height(18.dp))
        SecondaryButton(stringResource(R.string.scan_qr), R.drawable.ic_scan, onClick = onScan)
        Spacer(Modifier.height(10.dp))
        val next = KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false)
        Field(stringResource(R.string.login_server_address), vm.address, { vm.address = it }, !vm.busy && !relogin, next.copy(keyboardType = KeyboardType.Uri))
        Field(stringResource(R.string.login_user), vm.user, { vm.user = it }, !vm.busy && !relogin, next.copy(keyboardType = KeyboardType.Email))
        Field(
            stringResource(R.string.login_app_password), vm.password, { vm.password = it }, !vm.busy,
            KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
            password = true,
            onDone = vm::logInWithPassword,
        )
        Problem(vm)
        Spacer(Modifier.height(28.dp))
        PrimaryButton(stringResource(R.string.login_log_in), stringResource(R.string.login_checking), vm.busy, vm::logInWithPassword)
    }
}

/** "Connected as alex": what was found, and Start. */
@Composable
private fun ConnectedPage(vm: LoginViewModel) {
    val c = MaterialTheme.colorScheme
    val ok = LocalExtraColors.current.synced
    val found = vm.connected ?: return
    Page({ vm.back() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_check_circle), null, tint = ok)
            Text(stringResource(R.string.connected_as, found.credentials.loginName), color = ok, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
        }
        Heading(stringResource(R.string.connected_title))
        Column(Modifier.fillMaxWidth().background(c.surfaceContainer, RoundedCornerShape(14.dp)).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.connected_notes), fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.connected_found), fontSize = 13.sp, color = ok, fontWeight = FontWeight.Bold)
            }
            val info = found.info
            val count = found.noteCount?.let { pluralStringResource(R.plurals.connected_count, it, it) }
            val parts = buildList {
                add(stringResource(R.string.connected_api, info.apiVersion) + (count?.let { ": $it" } ?: ""))
                info.fileSuffix?.let { add(stringResource(R.string.connected_ending, it)) }
            }
            Text(parts.joinToString(". ") + ".", fontSize = 14.sp, lineHeight = 20.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }
        // An old Notes app doesn't tell its folder, and can't change it.
        if (found.info.notesPath != null) {
            Spacer(Modifier.height(12.dp))
            Field(
                stringResource(R.string.connected_folder), vm.folder, { vm.folder = it }, !vm.busy,
                KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            )
            Text(stringResource(R.string.connected_folder_help), fontSize = 13.sp, lineHeight = 18.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
        Para(stringResource(R.string.connected_server, hostOf(found.credentials.server)), Modifier.padding(top = 16.dp))
        Problem(vm)
        Spacer(Modifier.height(32.dp))
        PrimaryButton(stringResource(R.string.connected_start), stringResource(R.string.login_checking), vm.busy, vm::start)
    }
}

/** "cloud.example.org" or "10.0.2.2:8444" from an address. */
fun hostOf(address: String): String = address.toHttpUrlOrNull()?.let { u ->
    (if (u.port == 443) u.host else "${u.host}:${u.port}") + u.encodedPath.trimEnd('/')
} ?: address.substringAfter("://")

@Composable
fun problemText(p: LoginProblem): String = when (p) {
    LoginProblem.PlainHttp -> stringResource(R.string.login_http_refused)
    LoginProblem.BadAddress -> stringResource(R.string.login_bad_address)
    LoginProblem.Missing -> stringResource(R.string.login_missing)
    LoginProblem.AccountExists -> stringResource(R.string.login_account_exists)
    LoginProblem.LocalNetworkDenied -> stringResource(R.string.local_network_denied)
    LoginProblem.CertificateRefused -> stringResource(R.string.login_certificate_refused)
    LoginProblem.NoNextcloud -> stringResource(R.string.login_no_nextcloud)
    LoginProblem.NoBrowser -> stringResource(R.string.login_no_browser)
    LoginProblem.Expired -> stringResource(R.string.login_expired)
    LoginProblem.CameraDenied -> stringResource(R.string.login_camera_denied)
    LoginProblem.NotALoginCode -> stringResource(R.string.qr_not_login)
    LoginProblem.IncompleteCode -> stringResource(R.string.qr_incomplete)
    LoginProblem.NoCodeInPicture -> stringResource(R.string.qr_none_in_picture)
    is LoginProblem.WrongAccount -> stringResource(R.string.login_wrong_account, p.expected)
    is LoginProblem.Folder -> stringResource(R.string.connected_folder_failed, failureText(p.failure))
    is LoginProblem.Server -> failureText(p.failure).replaceFirstChar { it.uppercase() } + "."
}
