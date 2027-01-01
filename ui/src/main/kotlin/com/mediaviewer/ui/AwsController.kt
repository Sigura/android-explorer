package com.mediaviewer.ui

import androidx.lifecycle.viewModelScope
import com.mediaviewer.data.aws.AwsAccounts
import com.mediaviewer.data.aws.AwsInstance
import com.mediaviewer.data.aws.AwsSsh
import com.mediaviewer.data.ssh.HostColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** AWS profiles on the home screen (spec §5.2 item 10), for [AppViewModel]: sign-in, instances and account colours. */
class AwsController internal constructor(private val vm: AppViewModel) {
    private val aws get() = vm.aws

    val accounts: StateFlow<AwsAccounts> = vm.aws?.accounts ?: MutableStateFlow(AwsAccounts())

    fun refresh(force: Boolean) {
        val a = aws ?: return
        vm.viewModelScope.launch(Dispatchers.IO) {
            a.refresh(force)
            rememberHues()
        }
    }

    fun signIn(profile: String) {
        aws?.signIn(profile)
    }

    fun cancelSignIn(profile: String) {
        aws?.cancelSignIn(profile)
    }

    /** The SSH configuration's entry that points at [i] (`ssh -G`); null when none does. */
    fun sshEntryFor(i: AwsInstance): String? {
        val hosts = vm.remoteHosts ?: return null
        return AwsSsh.entryFor(i, hosts.hosts.value.mapNotNull { h -> hosts.hostName(h.alias)?.let { h.alias to it } })
    }

    /** A tap on an instance: opened through its SSH entry as the SSH section does; nothing without one (the row offers *Copy SSH command*). */
    fun open(i: AwsInstance) {
        sshEntryFor(i)?.let { vm.openHost(it) }
    }

    /** A hue index per AWS account id, as [AppViewModel.hostHues] for SSH hosts: from the account id, or chosen in Settings. */
    val hues: StateFlow<Map<String, Int?>> = combine(
        accounts,
        vm.settings.map { it.awsHues to it.awsAssignedHues }.distinctUntilChanged(),
    ) { a, (chosen, given) ->
        HostColors.assign(accountIds(a), chosen, given)
    }.stateIn(vm.viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Saves the hue each account is first given, so a new account moves no other's colour. */
    private fun rememberHues() {
        val s = vm.settings.value
        val given = HostColors.remember(HostColors.assign(accountIds(accounts.value), s.awsHues, s.awsAssignedHues), s.awsHues, s.awsAssignedHues)
        if (given != s.awsAssignedHues) vm.settingsStore.update { it.copy(awsAssignedHues = given) }
    }

    private fun accountIds(a: AwsAccounts) = a.profiles.mapNotNull { it.account }.distinct().associateWith { it }
}
