package com.snapvault.ui

import android.content.ContentUris
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.SubcomposeAsyncImage
import com.snapvault.data.BackupConfig
import com.snapvault.data.Ledger
import com.snapvault.util.DailySchedule
import com.snapvault.util.NetworkState

data class HomeState(
    val cfg: BackupConfig,
    val stats: Ledger.Stats,
    val networkKind: NetworkState.Kind,
    val networkLabel: String,
    val networkHint: String,
    val hasMediaPermission: Boolean,
    val hasPartialPermission: Boolean,
    /** 최근 업로드 이동평균 속도(bytes/s). 0 이면 업로드 중이 아니거나 아직 샘플이 없다. */
    val uploadSpeedBps: Long,
    /** 지금 업로드 루프가 돌고 있는지 — true 면 "지금 백업" 대신 "중지" 버튼을 보여준다. */
    val isBackingUp: Boolean,
    val recent: List<Ledger.Entry>,
    val failures: List<Ledger.Entry>,
    val pending: List<Ledger.Entry>,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeState,
    onOpenSettings: () -> Unit,
    onBackupNow: () -> Unit,
    onStopBackup: () -> Unit,
    onRetryFailed: () -> Unit,
    onRequestPermission: () -> Unit,
) {
    // "최근 업로드" 목록의 시간 표시를 상대 시간/절대 시각으로 전환한다.
    var useAbsoluteTime by remember { mutableStateOf(false) }
    // "대기" 통계를 누르면 지금 큐에 있는 항목 목록을 펼쳐 보여준다.
    var showPendingList by remember { mutableStateOf(false) }
    // 목록에서 파일명을 누르면 그 사진/동영상을 미리본다.
    var previewId by remember { mutableStateOf<Long?>(null) }
    // "실패 목록"에서 항목을 누르면 전체 오류 메시지를 보여준다.
    var errorDetail by remember { mutableStateOf<Ledger.Entry?>(null) }

    Scaffold(
        containerColor = Ink,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "SnapVault",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                actions = {
                    TextButton(onClick = onOpenSettings) { Text("설정") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Ink,
                    titleContentColor = TextPrimary,
                ),
            )
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!state.hasMediaPermission) {
                PermissionCard(state.hasPartialPermission, onRequestPermission)
            }

            ProgressCard(
                stats = state.stats,
                uploadSpeedBps = state.uploadSpeedBps,
                onPendingClick = { showPendingList = !showPendingList },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.isBackingUp) {
                    Button(
                        onClick = onStopBackup,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Danger),
                    ) { Text("중지") }
                } else {
                    Button(
                        onClick = onBackupNow,
                        modifier = Modifier.weight(1f),
                        // 자동 백업과 무관하게 동작한다 — 예약을 꺼둔 채 수동으로만 쓸 수 있다.
                        // Wi-Fi 전용 정책은 고정이라, 데이터(셀룰러) 등 Wi-Fi 가 아닌 상태에서는
                        // 눌러도 결국 업로드되지 않으므로 아예 버튼을 막는다.
                        enabled = state.cfg.isConfigured &&
                            state.hasMediaPermission &&
                            state.networkKind == NetworkState.Kind.WIFI_UNMETERED,
                    ) { Text("지금 백업") }
                }

                if (state.stats.failed > 0) {
                    OutlinedButton(onClick = onRetryFailed) {
                        Text("실패 ${state.stats.failed}건 재시도")
                    }
                }
            }

            NetworkCard(state)

            // 서버 주소·계정·경로는 설정 화면에만 둔다 — 첫 화면에는 "언제 돌았는지"만 남긴다.
            SectionCard {
                LabeledRow(
                    title = "마지막 백업",
                    subtitle = relativeTime(state.cfg.lastRunAt),
                ) {}
            }

            state.cfg.lastError?.let { error ->
                SectionCard(containerColor = Surface2) {
                    Text("최근 오류", style = MaterialTheme.typography.titleSmall, color = Danger)
                    Text(error, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                }
            }

            if (showPendingList && state.pending.isNotEmpty()) {
                SectionCard {
                    Text("대기 목록", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    state.pending.forEach { entry ->
                        EntryRow(entry.filename, entry.detail, Amber, onClick = { previewId = entry.id })
                    }
                }
            }

            if (state.failures.isNotEmpty()) {
                SectionCard {
                    Text("실패 목록", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    state.failures.forEach { entry ->
                        // 오류 메시지가 길어 한 줄에 다 넣으면 줄바꿈으로 뒤섞여 보인다 —
                        // 짧은 안내만 보이고, 누르면 전체 메시지를 팝업으로 보여준다.
                        EntryRow(entry.filename, "오류 보기", Danger, onClick = { errorDetail = entry })
                    }
                }
            }

            if (state.recent.isNotEmpty()) {
                SectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "최근 업로드",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { useAbsoluteTime = !useAbsoluteTime }) {
                            Text(if (useAbsoluteTime) "상대 시간" else "시간 변환")
                        }
                    }
                    state.recent.forEach { entry ->
                        val timeText = if (useAbsoluteTime) {
                            absoluteTime(entry.at)
                        } else {
                            relativeTime(entry.at)
                        }
                        EntryRow(entry.filename, timeText, TealSoft, onClick = { previewId = entry.id })
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    previewId?.let { id ->
        ImagePreviewDialog(id = id, onDismiss = { previewId = null })
    }

    errorDetail?.let { entry ->
        AlertDialog(
            onDismissRequest = { errorDetail = null },
            title = { Text(entry.filename) },
            text = { Text(entry.detail) },
            confirmButton = {
                TextButton(onClick = { errorDetail = null }) { Text("확인") }
            },
        )
    }
}

/** 목록에서 파일명을 눌렀을 때 뜨는 이미지/동영상 미리보기 팝업. */
@Composable
private fun ImagePreviewDialog(id: Long, onDismiss: () -> Unit) {
    val uri = remember(id) {
        ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id)
    }
    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .size(320.dp)
                .background(Surface1, RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) {
            SubcomposeAsyncImage(
                model = uri,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                loading = { CircularProgressIndicator(color = Teal) },
                error = {
                    Text(
                        "미리볼 수 없습니다\n(동영상이거나 이미 삭제됨)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMuted,
                    )
                },
            )
        }
    }
}

@Composable
private fun ProgressCard(
    stats: Ledger.Stats,
    uploadSpeedBps: Long,
    onPendingClick: () -> Unit,
) {
    SectionCard {
        Text("백업 진행률", style = MaterialTheme.typography.labelLarge, color = TextMuted)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "${(stats.progress * 100).toInt()}",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
            )
            Text(
                text = "%",
                style = MaterialTheme.typography.titleMedium,
                color = TextMuted,
                modifier = Modifier.padding(bottom = 6.dp, start = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            if (uploadSpeedBps > 0) {
                Text(
                    text = formatSpeed(uploadSpeedBps),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Teal,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
        LinearProgressIndicator(
            progress = { stats.progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp),
            color = Teal,
            trackColor = Surface2,
        )
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // "전체"만 업로드 대상이 존재할 때만 노출 — 대기/완료/실패는 0건이라도 항상 보여준다.
            if (stats.total > 0) {
                StatPill("전체", stats.total, TextPrimary, Modifier.weight(1f))
            }
            StatPill(
                "대기",
                stats.pending + stats.failed,
                Amber,
                Modifier.weight(1f),
                onClick = onPendingClick,
            )
            StatPill("완료", stats.uploaded, TealSoft, Modifier.weight(1f))
            StatPill("실패", stats.failed, Danger, Modifier.weight(1f))
        }
    }
}

private fun formatSpeed(bytesPerSecond: Long): String {
    val kb = bytesPerSecond / 1024.0
    return if (kb >= 1024.0) "%.1f MB/s".format(kb / 1024.0) else "%.0f KB/s".format(kb)
}

@Composable
private fun NetworkCard(state: HomeState) {
    val tint = when (state.networkKind) {
        NetworkState.Kind.WIFI_UNMETERED -> Teal
        NetworkState.Kind.OFFLINE -> Danger
        else -> Amber
    }
    SectionCard(containerColor = Surface1) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(tint)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    state.networkLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary,
                )
                Text(
                    state.networkHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(partial: Boolean, onRequest: () -> Unit) {
    SectionCard(containerColor = Surface2) {
        Text("사진 접근 권한 필요", style = MaterialTheme.typography.titleSmall, color = Amber)
        Text(
            text = if (partial) {
                "현재 \"일부만 선택\" 상태입니다. 백업 앱은 라이브러리 전체 접근이 필요합니다 — " +
                    "설정에서 \"전체 허용\"으로 변경해 주세요."
            } else {
                "사진을 읽을 수 없으면 백업할 대상을 찾지 못합니다."
            },
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Button(onClick = onRequest) { Text("권한 허용") }
        }
    }
}

@Composable
private fun EntryRow(
    name: String,
    detail: String,
    tint: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // 긴 오류 메시지라도 파일명 칸을 밀어내지 못하게 폭을 고정한다 —
            // 이게 없으면 이름과 상세가 한 줄에서 서로 밀고 당기며 뒤섞여 보인다.
            modifier = Modifier.widthIn(max = 120.dp),
        )
    }
}
