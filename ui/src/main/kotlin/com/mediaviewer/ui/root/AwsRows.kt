package com.mediaviewer.ui.root

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Eject
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.aws.AwsBucket
import com.mediaviewer.data.aws.AwsInstance
import com.mediaviewer.data.aws.AwsMounts
import com.mediaviewer.data.aws.AwsRules
import com.mediaviewer.data.aws.AwsSignIn
import com.mediaviewer.data.aws.AwsSsh
import com.mediaviewer.data.ssh.RemoteHost
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.common.TipIconButton
import com.mediaviewer.ui.theme.hostColor

/** The colour of [account] ([hues] by account id), as SSH hosts have theirs; null when the account isn't known. */
@Composable
internal fun accountTint(account: String?, hues: Map<String, Int?>): Color? = account?.let { hostColor(hues[it]) }

/**
 * A profile's name over its instances, in its account's colour, when the home screen shows several profiles, and
 * whether its list is an earlier check's.
 */
@Composable
internal fun AwsProfileTitle(text: String, tint: Color?) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = tint ?: MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = 4.dp),
    )
}

/** While AWS profiles are checked with nothing earlier to show: a check takes some seconds per profile. */
@Composable
internal fun AwsCheckingHint() {
    Text(
        "Checking AWS profiles…",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = 4.dp, bottom = 4.dp),
    )
}

/**
 * A running instance (spec §5.2 item 10): opened through its SSH entry when there is one, else its SSH command is copied
 * ([copy]). [hosts] are the SSH section's: the entry's says whether it is connected, as the host's own row does.
 * Dimmed while its profile is [checking]: it is an earlier check's, and may be gone.
 */
@Composable
internal fun AwsInstanceRow(vm: AppViewModel, i: AwsInstance, tint: Color?, hosts: List<RemoteHost>, checking: Boolean, copy: (String) -> Unit) {
    val entry = vm.awsUi.sshEntryFor(i)
    val host = entry?.let { e -> hosts.firstOrNull { it.alias == e } }
    val mounted = host?.mounted == true
    val disconnect = { entry?.let { vm.disconnectHost(it) } }
    val copyCommand: (() -> Unit)? = AwsSsh.command(i)?.let { c -> { copy(c) } }
    val refresh = { vm.refreshAws(true) }
    RootRow(
        Icons.Rounded.Cloud, i.label,
        if (entry != null) "${i.id} · SSH: $entry" + when {
            !mounted -> ""
            host?.responding == false -> " · not responding"
            else -> " · connected"
        }
        else listOfNotNull(i.id, i.publicIp ?: i.privateIp, copyCommand?.let { "click to copy the SSH command" }).joinToString(" · "),
        onClick = { if (entry != null) vm.awsUi.open(i) else copyCommand?.invoke() },
        dimmed = checking,
        leading = { Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(36.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant) },
        // With an SSH entry, the entry's own command, as the SSH section copies it.
        menu = if (entry != null) listOfNotNull(
            "Open" to { vm.awsUi.open(i) },
            vm.remoteHosts?.let { h -> "Copy SSH command" to { copy(h.sshCommand(entry)) } },
            if (mounted) "Disconnect" to { disconnect() } else null,
            "Refresh" to refresh,
        )
        else listOfNotNull(copyCommand?.let { "Copy SSH command" to it }, "Refresh" to refresh),
        action = when {
            entry == null && copyCommand != null -> ({ CopySshButton(copyCommand) })
            mounted -> ({ TipIconButton("Disconnect $entry", onClick = { disconnect() }) { Icon(Icons.Rounded.Eject, contentDescription = null) } })
            else -> null
        },
    )
}

/**
 * A bucket (spec §5.2 item 10): a tap mounts it beside the SSH hosts and opens its top; once mounted it says so and has
 * Disconnect, as a container does ([connected]: mount names), and "read-only" after S3 refused a change in it. Dimmed
 * while its profile is [checking].
 */
@Composable
internal fun AwsBucketRow(vm: AppViewModel, profile: String, b: AwsBucket, tint: Color?, connected: Set<String>, checking: Boolean, copy: (String) -> Unit) {
    val mount = AwsMounts.name(profile, b.name)
    val mounted = mount in connected
    val readOnly = mount in vm.awsUi.accounts.collectAsState().value.readOnlyBuckets
    val open = { vm.openHost(mount) }
    val disconnect = { vm.disconnectHost(mount) }
    RootRow(
        Icons.Rounded.Storage, b.name,
        listOfNotNull(b.region, if (mounted) "connected" else null, if (mounted && readOnly) "read-only" else null).joinToString(" · "),
        onClick = open,
        dimmed = checking,
        leading = { Icon(Icons.Rounded.Storage, contentDescription = null, modifier = Modifier.size(36.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant) },
        menu = listOfNotNull(
            "Open" to open,
            "Copy S3 URI" to { copy(AwsMounts.label(b.name)) },
            if (mounted) "Disconnect" to disconnect else null,
            "Refresh" to { vm.refreshAws(true) },
        ),
        action = if (mounted) ({
            TipIconButton("Disconnect ${AwsMounts.label(b.name)}", onClick = disconnect) { Icon(Icons.Rounded.Eject, contentDescription = null) }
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
    val subtitle = AwsRules.signInText(s)
    val running = s != null && s.error == null && !s.signedIn
    val checking = s?.signedIn == true
    val copyLink = s?.url?.let { u -> { platform.copyPath(u) } }
    val cancel = { vm.awsUi.cancelSignIn(profile) }
    RootRow(
        Icons.Rounded.Lock, "Sign in to $profile", subtitle,
        onClick = { if (running) s?.url?.let { uri.openUri(it) } else if (!checking) vm.awsUi.signIn(profile) },
        menu = listOfNotNull(
            if (running || checking) null else "Sign in" to { vm.awsUi.signIn(profile) },
            copyLink?.let { "Copy link" to it },
            s?.code?.let { c -> "Copy code" to { platform.copyPath(c) } },
            if (running) "Cancel" to cancel else null,
            "Refresh" to { vm.refreshAws(true) },
        ),
        subtitleLines = 3,
        action = if (running) ({
            Row {
                copyLink?.let { TipIconButton("Copy link", onClick = it) { Icon(Icons.Rounded.ContentCopy, contentDescription = null) } }
                TipIconButton("Cancel", onClick = cancel) { Icon(Icons.Rounded.Close, contentDescription = null) }
            }
        }) else null,
    )
}
