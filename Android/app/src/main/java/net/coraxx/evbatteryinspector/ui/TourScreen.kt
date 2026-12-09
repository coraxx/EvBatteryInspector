package net.coraxx.evbatteryinspector.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ElectricCar
import androidx.compose.material.icons.filled.EvStation
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import net.coraxx.evbatteryinspector.app.AppModel
import net.coraxx.evbatteryinspector.app.Phase
import net.coraxx.evbatteryinspector.i18n.L

/** One page of the tour. [tabs] are lit in the small tab bar (indices into [tabs]); [paths] say where to tap. */
private class TourPage(
    val icon: ImageVector,
    val title: String,
    val text: String,
    val tabs: Set<Int> = emptySet(),
    val paths: List<List<String>> = emptyList(),
)

// Indices into the navigation bar's [tabs].
private const val OVERVIEW = 0
private const val DETAILS = 1
private const val TREND = 2
private const val RECORDINGS = 3
private const val CONNECTION = 4

private val pages get() = listOf(
    TourPage(Icons.Default.ElectricCar, L.tourWelcomeTitle, L.tourWelcomeText),
    TourPage(Icons.Default.Sensors, L.tourConnectTitle, L.tourConnectText,
        setOf(CONNECTION), listOf(listOf(L.connectionTitle, L.connectionProfile, L.connectionAdapter, L.connectionConnect))),
    TourPage(Icons.Default.GridView, L.tourOverviewTitle, L.tourOverviewText,
        setOf(OVERVIEW), listOf(listOf(L.tabOverview))),
    TourPage(Icons.AutoMirrored.Filled.ShowChart, L.tourDetailsTitle, L.tourDetailsText,
        setOf(DETAILS, TREND), listOf(listOf(L.tabDetails), listOf(L.tabTrend))),
    TourPage(Icons.Default.EvStation, L.tourChargeTitle, L.tourChargeText,
        setOf(OVERVIEW, RECORDINGS), listOf(listOf(L.tabOverview, L.chargeModeStart), listOf(L.tabRecordings))),
    TourPage(Icons.Default.Security, L.tourPrivacyTitle, L.tourPrivacyText,
        setOf(CONNECTION), listOf(listOf(L.connectionTitle, L.connectionReport))),
)

/**
 * The app tour: a few pages, each showing where its feature lives with a small copy of the
 * navigation bar (the matching tab lit) and the path to it in the app's own words. No pictures.
 * Shown once at the first start and again from Connection. Same pages as TourView.swift.
 */
@Composable
fun TourScreen(showOverview: () -> Unit) {
    val model = AppModel
    val all = pages
    val pager = rememberPagerState { all.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == all.lastIndex

    BackHandler { model.finishTour() }

    Column(Modifier.fillMaxSize().background(Theme.background).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically) {
            if (!last) TextButton(onClick = { model.finishTour() }) { Text(L.tourSkip) }
        }
        HorizontalPager(pager, Modifier.weight(1f)) { i -> TourPageView(all[i]) }

        // Page dots
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center) {
            all.indices.forEach { i ->
                Box(Modifier.padding(horizontal = 4.dp).size(7.dp)
                    .background(if (i == pager.currentPage) Theme.accent else Theme.neutral, CircleShape))
            }
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Button(
                onClick = { if (last) model.finishTour() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Theme.accent, contentColor = Color.Black),
            ) {
                Text(if (last) L.tourDone else L.tourNext, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            }
            // Without a car the demo shows the app with values straight away.
            TextButton(
                onClick = {
                    if (model.phase == Phase.Idle) model.start(demo = true)
                    showOverview()
                    model.finishTour()
                },
                enabled = last,
                modifier = Modifier.padding(top = 6.dp).alpha(if (last) 1f else 0f),
            ) {
                Icon(Icons.Default.PlayCircle, null)
                Spacer(Modifier.width(8.dp))
                Text(L.connectionDemo)
            }
        }
    }
}

@Composable
private fun TourPageView(page: TourPage) {
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(96.dp).background(Theme.card, CircleShape), contentAlignment = Alignment.Center) {
            Icon(page.icon, null, tint = Theme.accent, modifier = Modifier.size(48.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(page.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(page.text, color = Theme.secondary, textAlign = TextAlign.Center)
        if (page.paths.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                page.paths.forEach { PathChip(it) }
            }
        }
        Spacer(Modifier.weight(1f))
        if (page.tabs.isNotEmpty()) MiniTabBar(page.tabs)
    }
}

/** One way through the app, e.g. "Connection › Report my car". */
@Composable
private fun PathChip(steps: List<String>) {
    Text(
        // Breaks only between the steps, never inside one.
        steps.joinToString(" › ") { it.replace(' ', '\u00A0') },
        color = Theme.accent, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, textAlign = TextAlign.Center,
        modifier = Modifier.background(Theme.accent.copy(alpha = 0.12f), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** A copy of the navigation bar with the tabs of this page lit and pointed at. */
@Composable
private fun MiniTabBar(lit: Set<Int>) {
    val bounce by rememberInfiniteTransition(label = "bounce")
        .animateFloat(-3f, 3f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "arrow")
    // The paths say the same in words, so screen readers skip the picture.
    Row(Modifier.fillMaxWidth().background(Theme.card, RoundedCornerShape(18.dp)).padding(6.dp).clearAndSetSemantics {}) {
        tabs.forEachIndexed { i, item ->
            val on = i in lit
            val color = if (on) Theme.accent else Theme.secondary.copy(alpha = 0.5f)
            Column(
                Modifier.weight(1f)
                    .background(if (on) Theme.accent.copy(alpha = 0.12f) else Color.Transparent, RoundedCornerShape(12.dp))
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Default.ArrowDropDown, null, tint = Theme.accent,
                    modifier = Modifier.size(20.dp).offset { IntOffset(0, bounce.dp.roundToPx()) }.alpha(if (on) 1f else 0f))
                Icon(item.icon, null, tint = color)
                Text(item.title, color = color, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
