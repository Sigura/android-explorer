package com.mediaviewer.ui.root

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.aws.AwsInstance
import com.mediaviewer.data.aws.AwsSignIn
import com.mediaviewer.data.aws.AwsSsh
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.common.TipIconButton
import com.mediaviewer.ui.theme.hostColor

/** The colour of [account] ([hues] by account id), as SSH hosts have theirs; null when the account isn't known. */
@Composable
internal fun accountTint(account: String?, hues: Map<String, Int?>): Color? = account?.let { hostColor(hues[it]) }

/** A profile's name over its instances, in its account's colour, when the home screen shows several profiles. */
@Composable
internal fun AwsProfileTitle(name: String, tint: Color?) {
    Text(
        name,
        style = MaterialTheme.typography.labelLarge,
        color = tint ?: MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = 4.dp),
    )
}

/** A running instance (spec §5.2 item 10): opened through its SSH entry when there is one, else its SSH command is copied ([copy]). */
@Composable
internal fun AwsInstanceRow(vm: AppViewModel, i: AwsInstance, tint: Color?, copy: (String) -> Unit) {
    val entry = vm.awsUi.sshEntryFor(i)
    val copyCommand: (() -> Unit)? = AwsSsh.command(i)?.let { c -> { copy(c) } }
    val refresh = { vm.refreshAws(true) }
    RootRow(
        Icons.Rounded.Cloud, i.label,
        if (entry != null) "${i.id} · SSH: $entry" else listOfNotNull(i.id, i.publicIp ?: i.privateIp).joinToString(" · "),
        onClick = { if (entry != null) vm.awsUi.open(i) else copyCommand?.invoke() },
        leading = { Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(36.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant) },
        menu = if (entry != null) listOf("Open" to { vm.awsUi.open(i) }, "Refresh" to refresh)
        else listOfNotNull(copyCommand?.let { "Copy SSH command" to it }, "Refresh" to refresh),
        action = if (entry == null && copyCommand != null) ({
            TipIconButton("Copy SSH command", onClick = copyCommand) { Icon(Icons.Rounded.Terminal, contentDescription = null) }
        }) else null,
    )
}

/**
 * *Sign in to <profile>* for an SSO profile whose session expired (spec §5.2 item 10): a tap runs `aws sso login`, which opens
 * the AWS sign-in page in the browser; while it runs the row shows the page and the code, to open by hand, and Cancel.
 */
@Composable
internal fun AwsSignInRow(vm: AppViewModel, profile: String, s: AwsSignIn?) {
    val platform = LocalUiPlatform.current
    val uri = LocalUriHandler.current
    val subtitle = when {
        s == null -> "SSO session expired: opens the AWS sign-in page in the browser"
        s.error != null -> "Sign-in failed: ${s.error}"
        s.url == null -> "Starting the sign-in…"
        else -> "Confirm in the browser: ${s.url}" + (s.code?.let { " · code $it" } ?: "")
    }
    val running = s != null && s.error == null
    RootRow(
        Icons.Rounded.Lock, "Sign in to $profile", subtitle,
        onClick = { if (running) s?.url?.let { uri.openUri(it) } else vm.awsUi.signIn(profile) },
        menu = listOfNotNull(
            if (running) null else "Sign in" to { vm.awsUi.signIn(profile) },
            s?.url?.let { u -> "Copy link" to { platform.copyPath(u) } },
            s?.code?.let { c -> "Copy code" to { platform.copyPath(c) } },
            if (running) "Cancel" to { vm.awsUi.cancelSignIn(profile) } else null,
        ),
        action = if (running) ({
            Row {
                s?.url?.let { u ->
                    TipIconButton("Copy link", onClick = { platform.copyPath(u) }) { Icon(Icons.Rounded.ContentCopy, contentDescription = null) }
                }
                TipIconButton("Cancel", onClick = { vm.awsUi.cancelSignIn(profile) }) { Icon(Icons.Rounded.Close, contentDescription = null) }
            }
        }) else null,
    )
}
