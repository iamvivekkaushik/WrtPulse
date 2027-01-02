package com.vivekkaushik.wrtpulse.ui.screens

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.Demo
import com.vivekkaushik.wrtpulse.data.Router
import com.vivekkaushik.wrtpulse.data.RouterStatus
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.ui.FilterChip
import com.vivekkaushik.wrtpulse.ui.FlexSpacer
import com.vivekkaushik.wrtpulse.ui.HorizontalHairline
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.RouterTile
import com.vivekkaushik.wrtpulse.ui.StatusDot
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.LocalWindowLayout
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import androidx.compose.ui.window.Dialog
import com.vivekkaushik.wrtpulse.ui.SwipeToReveal
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.RevealAction
import com.vivekkaushik.wrtpulse.ui.SectionLabel

/** "just now", "4 min ago", "3 h ago", "2 d ago" */
fun agoLabel(epoch: Long, nowEpoch: Long = System.currentTimeMillis() / 1000): UiText {
    val d = (nowEpoch - epoch).coerceAtLeast(0)
    return when {
        d < 90 -> UiText.res(R.string.routers_just_now)
        d < 3600 -> UiText.plural(R.plurals.common_age_min, (d / 60).toInt())
        d < 86_400 -> UiText.plural(R.plurals.common_age_h, (d / 3600).toInt())
        else -> UiText.plural(R.plurals.common_age_d, (d / 86_400).toInt())
    }
}

/**
 * A saved row as the list's card shows it. [resources] word the card's third line
 * ("key · connected", "4 min ago"): [Router] is the design-time model and holds it as text.
 */
fun RouterEntity.asRouter(connectedIdentity: String?, connectingIdentity: String?, resources: Resources): Router {
    // By identity, not address: two saved routers can share 192.168.1.1, and only one of
    // them is the one the session is on.
    val status = when (identity) {
        connectingIdentity -> RouterStatus.Reconnecting
        connectedIdentity -> RouterStatus.Online
        else -> RouterStatus.Saved
    }
    return Router(
        name = name,
        model = model.ifEmpty { host },
        tag = host,
        status = status,
        wanIp = null,
        detail = run {
            val seen = if (status == RouterStatus.Online) UiText.res(R.string.routers_detail_connected) else agoLabel(lastSeenEpoch)
            if (privateKey != null) UiText.res(R.string.common_list_dot, UiText.res(R.string.routers_detail_key), seen) else seen
        }.resolve(resources),
        meshNode = isMeshNode,
        switcherDetail = listOf(host, summary.substringBefore(" · ")).filter { it.isNotBlank() }.joinToString(" · "),
        latencyMs = null,
    )
}

/**
 * Whether a saved router answers to [query]. Every whitespace-separated word has to appear
 * somewhere — display name, host, host:port, model or the OpenWrt summary — so "openwrt 2.1"
 * narrows the way a person expects. Case does not matter; a blank query matches everything.
 */
fun routerMatches(e: RouterEntity, query: String): Boolean {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() } // i18n-keep: a regex
    if (words.isEmpty()) return true
    val haystack = listOf(e.name, e.host, "${e.host}:${e.port}", e.username, e.model, e.summary)
        .joinToString("\n").lowercase()
    return words.all { it in haystack }
}

/** A section of the list: the routers filed under one group name, or under none. */
internal data class RouterSection(val group: String?, val routers: List<RouterEntity>)

/**
 * A group name as typed → as stored: trimmed, inner runs of space collapsed, at most 24
 * characters, and null when nothing is left — blank is how a router leaves its group.
 */
internal fun routerGroupName(input: String): String? =
    input.trim().replace(Regex("\\s+"), " ").take(24).trim().ifEmpty { null } // i18n-keep: a regex

/**
 * Where a router is filed. Its own group first; a mesh node with none sits with its primary,
 * so tagging the primary is enough to keep a mesh together. [all] is the whole saved list,
 * so the primary is found even when a search has hidden it.
 */
internal fun effectiveGroup(e: RouterEntity, all: List<RouterEntity>): String? =
    e.groupName ?: e.meshPrimary?.let { p -> all.firstOrNull { it.identity == p }?.groupName }

/**
 * Every group in use, once each, in a fixed order — the filter chips and the edit dialog's
 * shortcuts. Pinned groups come first, then the rest, each run alphabetical. A pin on a name
 * no router carries any more changes nothing; it simply waits for the name to come back.
 */
internal fun groupNames(all: List<RouterEntity>, pinned: Set<String> = emptySet()): List<String> =
    all.mapNotNull { effectiveGroup(it, all) }.distinct()
        .sortedWith(compareBy<String> { it !in pinned }.thenBy { it.lowercase() })

/**
 * The list in sections: pinned groups first, then the other named groups, each run in
 * alphabetical order, then whatever is in none, last. With no groups at all there is one
 * unnamed section and the list looks as it always did. Inside a section the incoming order
 * holds, except that a mesh node moves to sit right after its primary when both are there,
 * so a mesh reads as one thing.
 */
internal fun routerSections(
    shown: List<RouterEntity>,
    all: List<RouterEntity> = shown,
    pinned: Set<String> = emptySet(),
): List<RouterSection> {
    val byGroup = shown.groupBy { effectiveGroup(it, all) }
    fun ordered(list: List<RouterEntity>): List<RouterEntity> {
        val here = list.map { it.identity }.toSet()
        val placed = mutableSetOf<Long>()
        val out = mutableListOf<RouterEntity>()
        for (e in list) {
            if (e.id in placed || (e.isMeshNode && e.meshPrimary in here)) continue
            out += e; placed += e.id
            list.filter { it.isMeshNode && it.meshPrimary == e.identity && it.id !in placed }
                .forEach { out += it; placed += it.id }
        }
        return out
    }
    val named = byGroup.keys.filterNotNull()
        .sortedWith(compareBy<String> { it !in pinned }.thenBy { it.lowercase() })
        .map { RouterSection(it, ordered(byGroup.getValue(it))) }
    val rest = byGroup[null].orEmpty()
    return if (rest.isEmpty()) named else named + RouterSection(null, ordered(rest))
}

/** The same for the design-time list, which has no entity behind it. */
fun demoRouterMatches(r: Router, query: String): Boolean {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() } // i18n-keep: a regex
    if (words.isEmpty()) return true
    val haystack = listOf(r.name, r.model, r.tag, r.wanIp.orEmpty(), r.switcherDetail).joinToString("\n").lowercase()
    return words.all { it in haystack }
}

@Composable
fun RouterListScreen(
    saved: List<RouterEntity>?,
    connectedIdentity: String?,
    connectingIdentity: String?,
    error: UiText?,
    onOpenRouter: (Router) -> Unit,
    onOpenSaved: (RouterEntity) -> Unit,
    onAdd: () -> Unit,
    /** Terminal snippets kept for one router alone, by its identity — they go when it is forgotten. */
    snippetCounts: Map<String, Int> = emptyMap(),
    onDelete: (RouterEntity) -> Unit = {},
    /** Name, address and group together: all live on the same card and all are local-only edits. */
    onEdit: (RouterEntity, String, String, Int, String?) -> Unit = { _, _, _, _, _ -> },
    /** The About screen: version and libraries. Reachable here so it needs no router. */
    onAbout: () -> Unit = {},
    /** Groups kept at the top of the list; a tap on a section's pin toggles it. */
    pinned: Set<String> = emptySet(),
    onTogglePin: (String) -> Unit = {},
) {
    var confirmDelete by remember { mutableStateOf<RouterEntity?>(null) }
    var renaming by remember { mutableStateOf<RouterEntity?>(null) }
    var filter by remember { mutableIntStateOf(0) }
    val filters = listOf(
        stringResource(R.string.routers_filter_all),
        stringResource(R.string.routers_filter_home),
        stringResource(R.string.routers_filter_office),
        stringResource(R.string.routers_filter_parents),
    )
    val resources = LocalResources.current
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    /** The chip in force on the saved list; null is All. */
    var selectedGroup by remember { mutableStateOf<String?>(null) }
    val groups = saved?.let { groupNames(it, pinned) }.orEmpty()
    // A group that was renamed or emptied away leaves its chip behind: fall back to All.
    if (selectedGroup != null && selectedGroup !in groups) selectedGroup = null
    val shownSaved = saved
        ?.filter { routerMatches(it, query) }
        ?.filter { selectedGroup == null || effectiveGroup(it, saved) == selectedGroup }
    val shownDemo = when (filter) {
        1 -> Demo.routers(resources).filter { it.tag == "HOME" } // i18n-keep: the demo data's tag
        2 -> Demo.routers(resources).filter { it.tag == "OFFICE" } // i18n-keep: the demo data's tag
        3 -> Demo.routers(resources).filter { it.tag == "PARENTS" } // i18n-keep: the demo data's tag
        else -> Demo.routers(resources)
    }.filter { demoRouterMatches(it, query) }
    val count = shownSaved?.size ?: shownDemo.size
    val tablet = LocalWindowLayout.current.tablet
    val twoPanes = LocalWindowLayout.current.twoPanes
    val focus = LocalFocusManager.current
    val groupChips: @Composable () -> Unit = {
        FilterChip(stringResource(R.string.routers_filter_all), selected = selectedGroup == null, onClick = { selectedGroup = null })
        groups.forEach { g -> FilterChip(g, selected = g == selectedGroup, onClick = { selectedGroup = g }) }
    }
    // A tablet always shows the search, so there it is open once something is typed.
    val searchOpen = if (tablet) query.isNotEmpty() else searching
    // Back closes the search before it does anything else on this screen.
    BackHandler(enabled = searchOpen) { searching = false; query = "" }
    Box(Modifier.fillMaxSize().background(Wrt.BgScreen)) {
        Column(Modifier.fillMaxSize()) {
            // On a phone the search opens in the title's place; a tablet has room for both.
            Row(
                Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                if (tablet || !searching) {
                    Text(stringResource(R.string.routers_title), style = sans(17f, 650))
                    Text("$count", style = mono(11.5f, 500, Wrt.TextDim))
                }
                if (tablet) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) { if (twoPanes && groups.isNotEmpty()) groupChips() }
                }
                if (tablet || searching) {
                    SearchBar(
                        query = query,
                        onQuery = { query = it; if (tablet) searching = it.isNotEmpty() },
                        onClose = { searching = false; query = ""; focus.clearFocus() },
                        modifier = if (tablet) Modifier
                            .width(240.dp)
                            .height(38.dp)
                            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
                            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp)
                        else Modifier.weight(1f),
                        open = searchOpen,
                    )
                } else {
                    FlexSpacer()
                    Icon(
                        WrtIcons.Search, stringResource(R.string.routers_cd_search),
                        Modifier.size(19.dp).clickable { searching = true },
                        tint = Wrt.TextTertiary,
                    )
                    Spacer(Modifier.width(10.dp))
                }
                if (tablet || !searching) {
                    Icon(
                        WrtIcons.Info, stringResource(R.string.routers_cd_about),
                        Modifier.padding(horizontal = if (twoPanes) 9.dp else 0.dp).size(19.dp).clickable(onClick = onAbout),
                        tint = Wrt.TextTertiary,
                    )
                }
                if (tablet) PrimaryButton(stringResource(R.string.switcher_add), Modifier.width(IntrinsicSize.Max).height(38.dp), onClick = onAdd)
            }
            if (twoPanes) {
                Spacer(Modifier.height(8.dp))
            } else if (saved == null) {
                Row(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    filters.forEachIndexed { i, f ->
                        FilterChip(f, selected = i == filter, onClick = { filter = i })
                    }
                }
            } else if (groups.isNotEmpty()) {
                Row(
                    Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) { groupChips() }
            } else {
                Spacer(Modifier.height(6.dp))
            }
            if (error != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .border(1.dp, Wrt.Red.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
                        .background(Wrt.Red.copy(alpha = 0.07f), RoundedCornerShape(11.dp))
                        .padding(horizontal = 13.dp, vertical = 10.dp),
                ) {
                    Text(error.resolve(), style = sans(12f, 500, Wrt.Red))
                }
                Spacer(Modifier.height(10.dp))
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                if (saved != null && shownSaved != null) {
                    val sections = routerSections(shownSaved, saved, pinned)
                    val header: @Composable (RouterSection, Boolean) -> Unit = { section, first ->
                        // Headers only once there is more than one place to be: a list with no
                        // groups is one unnamed section and gets none.
                        if (sections.size > 1 || section.group != null) {
                            val g = section.group
                            GroupHeader(
                                g ?: stringResource(R.string.routers_ungrouped), section.routers.size, first,
                                // Only a real group can be pinned; the remainder has no name to keep.
                                pinned = g?.let { it in pinned },
                                onTogglePin = g?.let { { onTogglePin(it) } },
                            )
                        }
                    }
                    val actions: @Composable (RouterEntity) -> List<RevealAction> = { e ->
                        listOf(
                            RevealAction(stringResource(R.string.common_action_edit), WrtIcons.Pencil, Wrt.AccentInk) { renaming = e },
                            RevealAction(stringResource(R.string.common_action_delete), WrtIcons.Trash, Wrt.Red) { confirmDelete = e },
                        )
                    }
                    if (tablet) BoxWithConstraints {
                        // As many cards across as fit without one under 320 dp, each a dp short of
                        // its share so rounding cannot push the last one out. A section is as wide
                        // as its cards, so small ones share a row.
                        val columns = ((maxWidth + 12.dp) / 332.dp).toInt().coerceAtLeast(1)
                        val cardWidth = (maxWidth + 12.dp) / columns - 13.dp
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(20.dp), itemVerticalAlignment = Alignment.Bottom) {
                            sections.forEach { section ->
                                Column(Modifier.width(IntrinsicSize.Max), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    header(section, true)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        section.routers.forEach { e ->
                                            RouterCard(
                                                e.asRouter(connectedIdentity, connectingIdentity, resources),
                                                onClick = { onOpenSaved(e) },
                                                modifier = Modifier.width(cardWidth),
                                                release = e.summary.substringBefore(" · "),
                                                actions = actions(e),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else sections.forEachIndexed { i, section ->
                        header(section, i == 0)
                        section.routers.forEach { e ->
                            SwipeToReveal(actions(e), resetKey = e.id, corner = 14.dp) { swipe ->
                                RouterCard(
                                    e.asRouter(connectedIdentity, connectingIdentity, resources),
                                    onClick = { onOpenSaved(e) },
                                    modifier = swipe,
                                )
                            }
                        }
                    }
                    if (saved.isEmpty()) {
                        Text(
                            stringResource(R.string.routers_empty),
                            style = mono(11f, 500, Wrt.TextDim),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 16.dp),
                        )
                    } else if (shownSaved.isEmpty()) {
                        Text(
                            stringResource(R.string.routers_no_match, query.trim()),
                            style = mono(11f, 500, Wrt.TextDim),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 16.dp),
                        )
                    }
                } else {
                    shownDemo.forEach { r -> RouterCard(r, onClick = { onOpenRouter(r) }) }
                    if (shownDemo.isEmpty() && query.isNotBlank()) {
                        Text(
                            stringResource(R.string.common_no_match, query.trim()),
                            style = mono(11f, 500, Wrt.TextDim),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 16.dp),
                        )
                    }
                }
                Spacer(Modifier.height(90.dp))
            }
        }
        renaming?.let { entity ->
            EditRouterDialog(
                entity = entity,
                connectedIdentity = connectedIdentity,
                groups = groups,
                onDismiss = { renaming = null },
                onConfirm = { name, host, port, group ->
                    renaming = null
                    onEdit(entity, name, host, port, group)
                },
            )
        }
        confirmDelete?.let { entity ->
            ForgetRouterDialog(
                entity = entity,
                connectedIdentity = connectedIdentity,
                snippets = snippetCounts[entity.identity] ?: 0,
                onDismiss = { confirmDelete = null },
                onConfirm = { onDelete(entity); confirmDelete = null },
            )
        }
        // FAB
        if (!tablet) Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 18.dp, bottom = 22.dp)
                .shadow(14.dp, RoundedCornerShape(17.dp), ambientColor = Wrt.Accent, spotColor = Wrt.Accent)
                .size(56.dp)
                .background(Wrt.Accent, RoundedCornerShape(17.dp))
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center,
        ) {
            Icon(WrtIcons.Plus, stringResource(R.string.routers_cd_add), Modifier.size(24.dp), tint = Wrt.OnAccent)
        }
    }
}

/**
 * Replaces the title row while a search is open. Focused on open, so typing starts at once.
 * A tablet's title row always has it, [open] once something is typed.
 */
@Composable
private fun SearchBar(
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
    open: Boolean,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (open) focus.requestFocus() }
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(WrtIcons.Search, null, Modifier.size(17.dp), tint = if (open) Wrt.AccentInk else Wrt.TextDim)
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(stringResource(R.string.routers_search_hint), style = sans(14f, 500, Wrt.TextFaint))
            }
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                textStyle = sans(14f, 500),
                singleLine = true,
                cursorBrush = SolidColor(Wrt.AccentInk),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        if (open) Icon(
            WrtIcons.Close, stringResource(R.string.routers_cd_close_search),
            Modifier.size(18.dp).clickable(onClick = onClose),
            tint = Wrt.TextTertiary,
        )
    }
}

/**
 * A typed router name, or null when there is nothing usable in it.
 *
 * The name is the only thing identifying a card once several routers are saved, so a blank
 * one is refused rather than accepted and rendered as an empty row.
 */
internal fun routerName(input: String): String? =
    input.trim().take(48).ifBlank { null }

/**
 * A typed address, normalised, or null when there is nothing usable in it.
 *
 * Accepts what people actually paste: a bare address, one with a scheme or trailing slash
 * from a browser bar, or `host:port`. IPv6 keeps its colons — only a single trailing
 * `:digits` is read as a port, which is the one case that is unambiguous.
 */
internal fun routerAddress(input: String): Pair<String, Int?>? {
    val text = input.trim()
        .removePrefix("ssh://") // i18n-keep: a URL scheme
        .removePrefix("http://") // i18n-keep: a URL scheme
        .removePrefix("https://") // i18n-keep: a URL scheme
        .trimEnd('/')
        .trim()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    val colons = text.count { it == ':' }
    if (colons == 1) {
        val host = text.substringBefore(':')
        val port = text.substringAfter(':').toIntOrNull()
        if (host.isNotEmpty() && port != null) {
            return if (port in 1..65535) host to port else null
        }
    }
    return text.take(255) to null
}

/**
 * Why an edited entry cannot be saved, or null when it can.
 *
 * Another entry on the same address is not a reason. Two routers on two networks can both
 * answer at 192.168.1.1; each row is opened on its own, carries its own credential and its
 * own pinned host key, and the key is what tells them apart at connect time.
 */
internal fun routerEditBlock(name: String, address: String): UiText? {
    if (routerName(name) == null) return UiText.res(R.string.routers_block_name)
    routerAddress(address) ?: return UiText.res(R.string.routers_block_address)
    return null
}

/**
 * What changing a saved entry's address does and does not do.
 *
 * The first line is the one worth having: this moves where the app looks, not where the
 * router answers. Someone reading "change router IP" can reasonably expect the opposite,
 * and the screen that does the opposite is one tab away.
 */
internal fun routerAddressNotes(
    entity: RouterEntity,
    address: String,
    connectedIdentity: String?,
): List<UiText> = buildList {
    val host = routerAddress(address)?.first ?: return@buildList
    if (host == entity.host) return@buildList
    add(UiText.res(R.string.routers_note_address))
    add(UiText.res(R.string.routers_note_host_key, host))
    if (connectedIdentity != null && connectedIdentity == entity.identity) {
        add(UiText.res(R.string.routers_note_session, entity.host))
    }
}

/**
 * What forgetting a saved router costs, beyond the row itself.
 *
 * Deleting the entry is local — it never touches the router — so the things worth saying are
 * the ones the app cannot undo for you: a key it installed stays installed, and a live
 * session outlives its entry.
 */
internal fun forgetRouterNotes(
    entity: RouterEntity,
    connectedIdentity: String?,
    /** Terminal snippets kept only for this router. */
    snippets: Int = 0,
): List<UiText> = buildList {
    if (entity.isMeshNode) add(UiText.res(R.string.routers_forget_mesh))
    if (entity.privateKey != null) add(UiText.res(R.string.routers_forget_key))
    if (connectedIdentity != null && connectedIdentity == entity.identity) {
        add(UiText.res(R.string.routers_forget_connected))
    }
    add(
        if (snippets == 0) UiText.res(R.string.routers_forget_deleted)
        else UiText.plural(R.plurals.routers_forget_deleted_snippets, snippets),
    )
}

/** With [actions] it is a tablet's card: taller, its address on a line with the [release], the actions under that. */
@Composable
private fun RouterCard(
    r: Router,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    release: String = "",
    actions: List<RevealAction> = emptyList(),
) {
    val tall = actions.isNotEmpty()
    val offline = r.status == RouterStatus.Offline
    val borderColor = when {
        r.status == RouterStatus.Online -> Wrt.AccentInk.copy(alpha = 0.4f)
        offline -> Wrt.BorderHair
        else -> Wrt.BorderCard
    }
    val (dotColor, statusLabel, pulse, periodMs) = when (r.status) {
        RouterStatus.Online -> Quad(Wrt.Green, R.string.routers_status_online, true, 2400)
        RouterStatus.Reconnecting -> Quad(Wrt.Amber, R.string.routers_status_connecting, true, 1600)
        RouterStatus.Offline -> Quad(Wrt.DotOff, R.string.routers_status_offline, false, 0)
        RouterStatus.Saved -> Quad(Wrt.TextTertiary, R.string.routers_status_saved, false, 0)
    }
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .background(if (offline) Wrt.BgCardDim else Wrt.BgCard, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = if (tall) 4.dp else 14.dp)
            .alpha(if (offline) 0.72f else 1f),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RouterTile(
                ledColor = when (r.status) {
                    RouterStatus.Online -> Wrt.AccentInk
                    RouterStatus.Reconnecting -> Wrt.Amber
                    RouterStatus.Offline -> Wrt.TextDim
                    RouterStatus.Saved -> Wrt.TextTertiary
                },
                dim = offline,
            )
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        r.name,
                        style = sans(14.5f, 650, if (offline) Wrt.TextSecondary else Wrt.TextPrimary),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // An address never wraps: the column it sits in gives way to the name instead.
                    if (!tall) MonoTag(r.tag, color = if (offline) Wrt.TextDim else Wrt.TextTertiary, border = if (offline) Wrt.BorderFaint else Wrt.BorderInput, size = 8.5f)
                    if (r.meshNode) MonoTag(stringResource(R.string.routers_tag_node), color = Wrt.AccentInk, border = Wrt.AccentInk.copy(alpha = 0.45f), size = 8f)
                }
                Text(
                    r.model,
                    style = sans(11.5f, 400, Wrt.TextDim),
                    modifier = Modifier.padding(top = 4.dp),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusDot(dotColor, 7.dp, pulse = pulse, periodMs = periodMs)
                    Text(
                        stringResource(statusLabel),
                        style = sans(11f, 600, when (r.status) {
                            RouterStatus.Online -> Wrt.Green
                            RouterStatus.Reconnecting -> Wrt.Amber
                            else -> Wrt.TextDim
                        }),
                    )
                }
                if (r.wanIp != null) Text(r.wanIp, style = mono(11f, 500, Wrt.TextTertiary))
                if (!tall) Text(r.detail, style = sans(11f, 400, Wrt.TextDim), maxLines = 1)
            }
        }
        if (tall) {
            Row(Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(r.tag, style = mono(12f, 500, Wrt.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(release, style = mono(12f, 500, Wrt.TextSecondary), maxLines = 1)
            }
            HorizontalHairline()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.detail, style = sans(11f, 400, Wrt.TextDim), maxLines = 1, modifier = Modifier.weight(1f))
                // Into the card's padding, so the last icon and not its touch area ends the row.
                actions.forEach { a ->
                    Icon(
                        a.icon, a.label,
                        Modifier.offset(x = 12.dp).clickable(onClick = a.onAction).padding(12.dp).size(16.dp),
                        tint = Wrt.TextTertiary,
                    )
                }
            }
        }
    }
}

private data class Quad(val c: Color, @param:StringRes val s: Int, val p: Boolean, val ms: Int)

/**
 * A section's name over its cards, with how many it holds, and its pin: lit when the group is
 * kept at the top, faint otherwise, a tap either way. [pinned] is null for the unnamed
 * remainder, which has nothing to pin.
 */
@Composable
private fun GroupHeader(name: String, count: Int, first: Boolean, pinned: Boolean?, onTogglePin: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = if (first) 2.dp else 10.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionLabel(name.uppercase(), color = if (pinned == true) Wrt.AccentInk else Wrt.TextDim)
        Text("$count", style = mono(10f, 500, Wrt.TextFaint))
        if (pinned != null && onTogglePin != null) {
            FlexSpacer()
            Icon(
                WrtIcons.Pin, stringResource(if (pinned) R.string.routers_cd_unpin else R.string.routers_cd_pin, name),
                Modifier.size(15.dp).clickable(onClick = onTogglePin),
                tint = if (pinned) Wrt.AccentInk else Wrt.TextFaint,
            )
        }
    }
}

/** Forgetting a router is local and reversible only by adding it again, so it is confirmed. */
/**
 * Name and address for a saved router — design screen 04's swipe action, widened.
 *
 * Both are local: the name is what the card says, and the address is where the app knocks.
 * Neither reaches the router, which the dialog says outright, because "change the router's
 * IP" is a sentence that can mean either this or the LAN screen's version of it.
 */
@Composable
private fun EditRouterDialog(
    entity: RouterEntity,
    connectedIdentity: String?,
    /** Groups already in use, offered as one-tap shortcuts under the field. */
    groups: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Int, String?) -> Unit,
) {
    var name by remember(entity.id) { mutableStateOf(entity.name) }
    var group by remember(entity.id) { mutableStateOf(entity.groupName.orEmpty()) }
    var address by remember(entity.id) {
        mutableStateOf(if (entity.port == 22) entity.host else "${entity.host}:${entity.port}")
    }
    val block = routerEditBlock(name, address)
    val notes = routerAddressNotes(entity, address, connectedIdentity)
    val parsed = routerAddress(address)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(stringResource(R.string.routers_edit_title), style = sans(15f, 650))
            Text(
                entity.model.ifBlank { entity.summary }.ifBlank { stringResource(R.string.routers_edit_saved_router) },
                style = mono(10.5f, 500, Wrt.TextDim),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
            Spacer(Modifier.height(14.dp))
            SectionLabel(stringResource(R.string.routers_label_name))
            DialogField(name) { name = it }
            Spacer(Modifier.height(12.dp))
            SectionLabel(stringResource(R.string.routers_label_address))
            DialogField(address) { address = it }
            Text(
                parsed?.let { (host, port) ->
                    "ssh ${entity.username}@$host" + (port ?: entity.port).let { p -> // i18n-keep: the ssh command
                        if (p == 22) "" else " -p $p" // i18n-keep: the ssh command
                    }
                } ?: stringResource(R.string.routers_address_hint),
                style = mono(10f, 500, if (parsed == null) Wrt.Red else Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
            notes.forEach { note ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .border(1.dp, Wrt.Amber.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
                        .background(Wrt.Amber.copy(alpha = 0.06f), RoundedCornerShape(11.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Icon(WrtIcons.Warning, null, Modifier.padding(top = 1.dp).size(14.dp), tint = Wrt.Amber)
                    Text(note.resolve(), style = sans(11.5f, 400, Wrt.AmberText, lineHeight = 17.sp))
                }
            }
            Spacer(Modifier.height(12.dp))
            SectionLabel(stringResource(R.string.routers_label_group))
            DialogField(group) { group = it }
            val chosen = routerGroupName(group)
            Text(
                if (chosen == null) stringResource(R.string.routers_group_hint)
                else stringResource(R.string.routers_group_filed, chosen),
                style = mono(10f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 6.dp),
            )
            if (groups.isNotEmpty()) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    groups.forEach { g ->
                        // Tapping the one already chosen clears it, so a group is one tap either way.
                        FilterChip(g, selected = g == chosen, size = 11f, padH = 10.dp, padV = 4.dp) {
                            group = if (g == chosen) "" else g
                        }
                    }
                }
            }
            if (block != null) {
                Text(
                    block.resolve(),
                    style = sans(11.5f, 500, Wrt.Red, lineHeight = 17.sp),
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            if (block == null) {
                PrimaryButton(stringResource(R.string.common_save)) {
                    val (host, port) = routerAddress(address)!!
                    onConfirm(routerName(name)!!, host, port ?: entity.port, routerGroupName(group))
                }
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(Wrt.BgDeep, RoundedCornerShape(12.dp))
                        .border(1.dp, Wrt.BorderInput, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.common_save), style = sans(13.5f, 600, Wrt.TextDim))
                }
            }
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}

/** The dialog's one-line input, in the shape [WrtInputDialog] uses. */
@Composable
internal fun DialogField(value: String, onChange: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .height(44.dp)
            .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
            .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = mono(13f, 500),
            singleLine = true,
            cursorBrush = SolidColor(Wrt.AccentInk),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ForgetRouterDialog(
    entity: RouterEntity,
    connectedIdentity: String?,
    snippets: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, Wrt.BorderCard, RoundedCornerShape(16.dp))
                .background(Wrt.BgBar, RoundedCornerShape(16.dp))
                .padding(18.dp)
        ) {
            Text(stringResource(R.string.routers_forget_title), style = sans(15f, 650))
            Text(
                entity.name,
                style = sans(12.5f, 600, Wrt.TextSecondary),
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                "${entity.username}@${entity.host}:${entity.port}",
                style = mono(10.5f, 500, Wrt.TextDim),
                modifier = Modifier.padding(top = 3.dp),
            )
            forgetRouterNotes(entity, connectedIdentity, snippets).forEach {
                Text(it.resolve(), style = sans(10.5f, 500, Wrt.AmberText), modifier = Modifier.padding(top = 10.dp))
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(stringResource(R.string.routers_forget), color = Wrt.RedFill, textColor = Wrt.OnRed, onClick = onConfirm)
            Spacer(Modifier.height(6.dp))
            GhostButton(stringResource(R.string.common_cancel), border = Wrt.TextTertiary, onClick = onDismiss)
        }
    }
}
