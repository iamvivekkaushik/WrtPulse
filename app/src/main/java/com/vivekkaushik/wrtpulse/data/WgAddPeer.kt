package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.ops.WgAdd
import com.vivekkaushik.wrtpulse.ops.WgPeerDraft
import com.vivekkaushik.wrtpulse.ops.WgPeerPrep
import com.vivekkaushik.wrtpulse.ops.WgPrivateKey
import com.vivekkaushik.wrtpulse.text.UiText
import kotlinx.coroutines.delay

/** Where one Add peer is, from the form opening to Done. */
sealed interface WgAddStep {
    val iface: String

    /** The router is making the keys. */
    data class Making(override val iface: String) : WgAddStep

    /** It didn't: nothing was made, or what was made has been deleted. */
    data class Failed(override val iface: String, val message: UiText) : WgAddStep

    /** The form, with the keys made and waiting on the router. */
    data class Form(val prep: WgPeerPrep, val draft: WgPeerDraft) : WgAddStep {
        override val iface: String get() = prep.iface
    }

    /** Applied: the QR page. */
    class Added(val added: WgAdded) : WgAddStep {
        override val iface: String get() = added.prep.iface
        override fun toString(): String = "Added(${added.section})"
    }
}

/**
 * A peer that is in uci now, as the QR page shows it. [key] is the one copy of its private key,
 * on this phone, for as long as the page is open; null when it couldn't be fetched (then
 * [fetchError] says why, and [canRetry] whether the router still has it). Not a data class, and
 * [toString] names no key.
 */
class WgAdded(
    val prep: WgPeerPrep,
    val draft: WgPeerDraft,
    val section: String,
    /** The interface's public key and port, as the read after Apply has them. */
    val serverKey: String,
    val port: Int,
    /** `read back: wg0 has 3 peers · no handshake yet`. */
    val readBack: UiText,
    /** wg runs the peer now. */
    val live: Boolean,
    /** What didn't go as planned but left the peer in place: a restart that didn't show, say. */
    val warnings: List<UiText>,
    val key: WgPrivateKey?,
    /** The router's copy is gone, as the fetch checked. */
    val routerCopyGone: Boolean,
    val fetchError: UiText?,
    val canRetry: Boolean,
) {
    /** The config with the private key: for the QR code and Share, and nothing else. */
    fun payload(): String? = key?.let { WgAdd.conf(prep, draft, it, serverKey, port) }

    /** The config as the page prints it, the private key masked. */
    fun shown(): String = WgAdd.conf(prep, draft, null, serverKey, port)

    fun with(
        key: WgPrivateKey?,
        routerCopyGone: Boolean,
        fetchError: UiText?,
        canRetry: Boolean,
    ) = WgAdded(prep, draft, section, serverKey, port, readBack, live, warnings, key, routerCopyGone, fetchError, canRetry)

    override fun toString(): String = "WgAdded($section, key ${if (key == null) "absent" else "held"})"
}

/**
 * What the Add peer form and the QR page drive: the live router ([WireGuardStore]) or the demo
 * one ([DemoWgPeers]).
 */
interface WgPeerHost {
    val addStep: WgAddStep?

    /** Apply or a fetch is running. */
    val addBusy: Boolean

    /** Why the last Apply didn't add the peer; shown on the form. */
    val addOutcome: UiText?

    /** Makes the keys on the router and opens the form. */
    suspend fun openAdd(iface: String)

    fun editAdd(change: (WgPeerDraft) -> WgPeerDraft)

    /** Closes the form and deletes its keys on the router. */
    suspend fun cancelAdd()

    /** Writes the peer, re-reads, then fetches the key and deletes the router's copy. */
    suspend fun applyAdd(): Boolean

    /** Tries the fetch again after it failed. */
    suspend fun retryFetch()

    /** Done: the key goes from the phone, and from the router if it was never fetched. */
    suspend fun finishAdd()

    /** Why the form can't be applied yet; empty when it can. */
    fun problems(): List<UiText> = (addStep as? WgAddStep.Form)?.let { WgAdd.problems(it.prep, it.draft) }.orEmpty()
}

/**
 * Add peer on the demo router: the form, the review and the QR page as on a real router, with
 * a key pair made on the phone (the demo router has no wg). Nothing is sent anywhere.
 */
class DemoWgPeers : WgPeerHost {
    override var addStep by mutableStateOf<WgAddStep?>(null); private set
    override var addBusy by mutableStateOf(false); private set
    override var addOutcome by mutableStateOf<UiText?>(null); private set
    private var key: WgPrivateKey? = null

    override suspend fun openAdd(iface: String) {
        if (addStep != null) return
        val making = WgAddStep.Making(iface)
        addStep = making
        delay(400)
        // Back while the keys were made: the form doesn't open after all.
        if (addStep !== making) return
        val (priv, pub) = WgAdd.demoKeys()
        key = WgPrivateKey(priv)
        val prep = Demo.wgPrep(pub)
        addStep = if (prep == null) WgAddStep.Failed(iface, UiText.res(R.string.wgadd_demo_no_iface, iface)) else WgAddStep.Form(prep, WgAdd.blank(prep))
    }

    override fun editAdd(change: (WgPeerDraft) -> WgPeerDraft) {
        val f = addStep as? WgAddStep.Form ?: return
        if (addBusy) return
        addStep = f.copy(draft = change(f.draft))
    }

    override suspend fun cancelAdd() {
        addStep = null
        addOutcome = null
        key = null
    }

    override suspend fun applyAdd(): Boolean {
        val f = addStep as? WgAddStep.Form ?: return false
        if (addBusy || WgAdd.problems(f.prep, f.draft).isNotEmpty()) return false
        addBusy = true
        try {
            delay(700)
            val peers = Demo.wg.interfaces.firstOrNull { it.name == f.prep.iface }?.peers?.size ?: 0
            addStep = WgAddStep.Added(
                WgAdded(
                    prep = f.prep,
                    draft = f.draft,
                    section = WgAdd.section(f.prep, f.draft.name),
                    serverKey = f.prep.serverKey.orEmpty(),
                    port = f.prep.listenPort ?: 0,
                    readBack = UiText.plural(
                        R.plurals.wgadd_read_back, peers + 1, f.prep.iface, peers + 1, UiText.res(R.string.wgadd_state_no_handshake),
                    ),
                    live = true,
                    warnings = emptyList(),
                    key = key,
                    routerCopyGone = true,
                    fetchError = null,
                    canRetry = false,
                )
            )
            key = null
            return true
        } finally {
            addBusy = false
        }
    }

    override suspend fun retryFetch() {}

    override suspend fun finishAdd() {
        addStep = null
        key = null
    }
}
