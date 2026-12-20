package com.badminton.wear.mobile.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddChart
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.badminton.wear.mobile.data.db.MobileSessionDao
import com.badminton.wear.mobile.data.db.MobileSessionEntity
import com.badminton.wear.mobile.sync.SessionPayloadParser
import com.badminton.wear.mobile.sync.WatchConnectionStatus
import com.badminton.wear.mobile.sync.WatchSyncManager
import com.badminton.wear.mobile.ui.theme.MobileColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    dao: MobileSessionDao,
    syncManager: WatchSyncManager,
    onOpenSession: (Long) -> Unit
) {
    val sessions by dao.observeAllSessions().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()

    var watchStatus by remember {
        mutableStateOf(WatchConnectionStatus(isConnected = false, lastSyncMessage = "Kontrolujem pripojenie..."))
    }
    var isSyncing by remember { mutableStateOf(false) }

    fun triggerSync() {
        if (isSyncing) return
        scope.launch {
            isSyncing = true
            watchStatus = syncManager.refreshConnectionAndSync()
            isSyncing = false
        }
    }

    LaunchedEffect(Unit) {
        triggerSync()
    }

    Scaffold(
        containerColor = MobileColors.Background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Badminton Companion",
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp
                        )
                        Text(
                            text = "Telemetria z Wear OS hodiniek",
                            color = MobileColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                },
                actions = {
                    IconButton(onClick = {
                        scope.launch(Dispatchers.IO) {
                            val (demoSession, demoShots) = SessionPayloadParser.createDemoSession()
                            dao.upsertSessionWithShots(demoSession, demoShots)
                        }
                    }) {
                        Icon(
                            imageVector = Icons.Default.AddChart,
                            contentDescription = "Pridať ukážkový zápas",
                            tint = MobileColors.ElectricCyan
                        )
                    }
                    IconButton(onClick = { triggerSync() }) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Synchronizovať s hodinkami",
                            tint = MobileColors.NeonLime
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MobileColors.Background,
                    titleContentColor = MobileColors.TextPrimary
                )
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Watch Connection Banner
            item {
                WatchStatusCard(
                    status = watchStatus,
                    isSyncing = isSyncing,
                    onSyncClick = { triggerSync() }
                )
            }

            // Career Aggregate Stats
            if (sessions.isNotEmpty()) {
                item {
                    CareerStatsCard(sessions = sessions)
                }
            }

            item {
                Text(
                    text = "ZÁPASY A TRÉNINGY (${sessions.size})",
                    color = MobileColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (sessions.isEmpty()) {
                item {
                    EmptySessionsCard(
                        onLoadDemo = {
                            scope.launch(Dispatchers.IO) {
                                val (demoSession, demoShots) = SessionPayloadParser.createDemoSession()
                                dao.upsertSessionWithShots(demoSession, demoShots)
                            }
                        }
                    )
                }
            } else {
                items(sessions, key = { it.id }) { session ->
                    SessionListCard(
                        session = session,
                        onClick = { onOpenSession(session.id) },
                        onDelete = {
                            scope.launch(Dispatchers.IO) {
                                dao.deleteSession(session.id)
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun WatchStatusCard(
    status: WatchConnectionStatus,
    isSyncing: Boolean,
    onSyncClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MobileColors.Surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (status.isConnected) MobileColors.NeonLime.copy(alpha = 0.16f)
                            else MobileColors.SurfaceElevated
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Watch,
                        contentDescription = null,
                        tint = if (status.isConnected) MobileColors.NeonLime else MobileColors.TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = if (status.isConnected) status.watchName ?: "Wear OS Hodinky" else "Wear OS Sync",
                        color = MobileColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = if (isSyncing) "Synchronizujem dáta..." else status.lastSyncMessage ?: "",
                        color = MobileColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
            OutlinedButton(
                onClick = onSyncClick,
                enabled = !isSyncing,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Sync", fontSize = 12.sp, color = MobileColors.NeonLime)
            }
        }
    }
}

@Composable
private fun CareerStatsCard(sessions: List<MobileSessionEntity>) {
    val totalShots = sessions.sumOf { it.totalShots }
    val totalFh = sessions.sumOf { it.forehandCount }
    val fhPct = if (totalShots > 0) (totalFh * 100f / totalShots) else 0f
    val allTimeMax = sessions.maxOfOrNull { it.maxSwingSpeedKmh } ?: 0f

    Card(
        colors = CardDefaults.cardColors(containerColor = MobileColors.SurfaceElevated),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            StatColumn(label = "Zápasy", value = "${sessions.size}", accent = MobileColors.TextPrimary)
            StatColumn(label = "Údery spolu", value = "$totalShots", accent = MobileColors.TextPrimary)
            StatColumn(
                label = "Rekord švihu",
                value = String.format(Locale.US, "%.0f km/h", allTimeMax),
                accent = MobileColors.NeonLime
            )
            StatColumn(
                label = "FH pomer",
                value = String.format(Locale.US, "%.0f%%", fhPct),
                accent = MobileColors.ElectricCyan
            )
        }
    }
}

@Composable
private fun StatColumn(label: String, value: String, accent: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = value, color = accent, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = label, color = MobileColors.TextSecondary, fontSize = 11.sp)
    }
}

@Composable
private fun SessionListCard(
    session: MobileSessionEntity,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val dateStr = remember(session.startedAtEpochMs) {
        SimpleDateFormat("d. MMM yyyy • HH:mm", Locale.getDefault()).format(Date(session.startedAtEpochMs))
    }
    val total = session.totalShots.coerceAtLeast(1)
    val fhPct = (session.forehandCount * 100f / total)

    Card(
        colors = CardDefaults.cardColors(containerColor = MobileColors.Surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = dateStr,
                        color = MobileColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = "${formatDuration(session.durationSeconds)} • ${session.racketHand} • r=${String.format(Locale.US, "%.2fm", session.sweetSpotRadiusMeters)}",
                        color = MobileColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!session.receivedCsvPath.isNullOrBlank()) {
                        Text(
                            text = "RAW CSV",
                            color = MobileColors.WarmAmber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .background(MobileColors.WarmAmber.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Zmazať zápas",
                            tint = MobileColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = null,
                        tint = MobileColors.NeonLime,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = String.format(Locale.US, "Max %.0f / Avg %.0f km/h", session.maxSwingSpeedKmh, session.avgSwingSpeedKmh),
                        color = MobileColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Favorite,
                        contentDescription = null,
                        tint = MobileColors.HeartRed,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (session.avgHeartRateBpm > 0) "${session.avgHeartRateBpm} bpm" else "--",
                        color = MobileColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${session.totalShots} úderov",
                    color = MobileColors.TextSecondary,
                    fontSize = 12.sp
                )
                Text(
                    text = String.format(Locale.US, "FH %.0f%% (%d)  •  BH %.0f%% (%d)", fhPct, session.forehandCount, 100f - fhPct, session.backhandCount),
                    color = MobileColors.ElectricCyan,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun EmptySessionsCard(onLoadDemo: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MobileColors.Surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Zatiaľ žiadne synchronizované zápasy",
                color = MobileColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Po ukončení tréningu na Pixel Watch 3 sa všetky údery, rýchlosti a tep automaticky prenesú sem. Môžeš si tiež načítať ukážkový zápas.",
                color = MobileColors.TextSecondary,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onLoadDemo,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MobileColors.NeonLime,
                    contentColor = Color.Black
                )
            ) {
                Text("Načítať ukážkový zápas", fontWeight = FontWeight.Bold)
            }
        }
    }
}

fun formatDuration(totalSeconds: Long): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) String.format(Locale.US, "%dh %02dm", h, m)
    else String.format(Locale.US, "%02d:%02d", m, s)
}
