package com.snapvault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.snapvault.data.BackupConfig
import com.snapvault.util.DailySchedule

sealed interface TestResult {
    data object Idle : TestResult
    data object Running : TestResult
    data object Success : TestResult
    data class Failure(val message: String) : TestResult
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    initial: BackupConfig,
    /** 정책 토글이 바뀔 때마다 즉시 호출된다. 화면은 그대로 둔다. */
    onPolicyChange: (BackupConfig) -> Unit,
    onOpenServerSettings: () -> Unit,
    /**
     * 실패한 항목이 남아있는지. [BackupConfig.lastError] 는 업로드 루프가 끝나면 개별 실패가
     * 있어도 null 로 지워지므로, 그것만으론 "실패 목록"에 뭔가 떠 있는 상태를 못 잡는다.
     */
    hasFailures: Boolean,
    /** 결과/진행 메시지. 수집 중엔 "수집 중…", 끝나면 저장 경로 또는 오류 메시지. */
    debugReportMessage: String?,
    onCollectDebugReport: () -> Unit,
    onClose: () -> Unit,
) {
    var enabled by remember { mutableStateOf(initial.enabled) }
    var scheduleRealtime by remember { mutableStateOf(initial.scheduleRealtime) }
    var scheduleDaily by remember { mutableStateOf(initial.scheduleDaily) }
    var scheduleCharging by remember { mutableStateOf(initial.scheduleCharging) }
    var backupExisting by remember { mutableStateOf(initial.backupExisting) }

    fun current() = initial.copy(
        enabled = enabled,
        scheduleRealtime = scheduleRealtime,
        scheduleDaily = scheduleDaily,
        scheduleCharging = scheduleCharging,
        backupExisting = backupExisting,
    )

    /** 정책 토글은 저장 버튼 없이 바로 반영한다. */
    fun commitPolicy() = onPolicyChange(current())

    Scaffold(
        containerColor = Ink,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "설정",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                actions = { TextButton(onClick = onClose) { Text("닫기") } },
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
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 자동 백업은 나머지 정책을 모두 좌우하는 상위 스위치라 맨 위에 따로 둔다.
            SectionCard {
                LabeledRow(
                    title = "자동 백업",
                    subtitle = if (enabled) {
                        "백그라운드에서 새 사진을 올립니다"
                    } else {
                        "백그라운드 예약을 중단합니다. \"지금 백업\"은 계속 쓸 수 있습니다"
                    },
                ) {
                    Switch(
                        checked = enabled,
                        onCheckedChange = { enabled = it; commitPolicy() },
                    )
                }
            }

            // 자동 백업이 꺼져 있으면 아래 세부 정책은 의미가 없다 — 음영 처리하고
            // 조작도 막는다. 서버 설정은 이 스위치와 무관하게 항상 쓸 수 있어야 하므로
            // 이 블록 밖에 둔다.
            SectionCard(modifier = Modifier.alpha(if (enabled) 1f else 0.4f)) {
                Text("백업 정책", style = MaterialTheme.typography.titleSmall, color = TextPrimary)

                LabeledRow(
                    title = "과거 사진도 백업",
                    subtitle = "끄면 지금 이후에 추가된 사진만 올립니다",
                ) {
                    Switch(
                        checked = backupExisting,
                        enabled = enabled,
                        onCheckedChange = { backupExisting = it; commitPolicy() },
                    )
                }

                HorizontalDivider(color = Surface2)

                LabeledRow(
                    title = "사진 추가 시",
                    subtitle = "추가되는 즉시 올립니다. 놓친 것은 15분 주기로 확인",
                ) {
                    Switch(
                        checked = scheduleRealtime,
                        enabled = enabled,
                        onCheckedChange = { scheduleRealtime = it; commitPolicy() },
                    )
                }
                LabeledRow(
                    title = "매일 새벽 ${DailySchedule.DEFAULT_HOUR}시",
                    subtitle = "하루에 한 번 모아서 올립니다",
                ) {
                    Switch(
                        checked = scheduleDaily,
                        enabled = enabled,
                        onCheckedChange = { scheduleDaily = it; commitPolicy() },
                    )
                }
                if (scheduleDaily) {
                    Text(
                        "정확한 시각은 보장되지 않습니다 — 그 시각에 Wi-Fi 가 아니거나 기기가 " +
                            "절전 상태면 조건이 맞는 다음 기회로 밀립니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )
                }

                HorizontalDivider(color = Surface2)

                LabeledRow(
                    title = "충전 중일 때",
                    subtitle = "충전 중이면 다른 시점과 별도로 한 번 더 확인해 올립니다",
                ) {
                    Switch(
                        checked = scheduleCharging,
                        enabled = enabled,
                        onCheckedChange = { scheduleCharging = it; commitPolicy() },
                    )
                }

                if (enabled && !scheduleRealtime && !scheduleDaily && !scheduleCharging) {
                    Text(
                        "모두 꺼져 있어 자동으로 올리지 않습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Amber,
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenServerSettings,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("서버 설정") }

            // 업로드 오류가 있을 때만 노출한다 — 평소엔 디버깅용 버튼이 화면을 차지하지 않는다.
            if (initial.lastError != null || hasFailures) {
                OutlinedButton(
                    onClick = onCollectDebugReport,
                    enabled = debugReportMessage != "수집 중…",
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("디버깅 오류 내역 수집") }
                debugReportMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                }
            }
        }
    }
}
