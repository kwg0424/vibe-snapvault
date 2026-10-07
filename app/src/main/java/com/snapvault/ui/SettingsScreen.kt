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
    onClose: () -> Unit,
) {
    var enabled by remember { mutableStateOf(initial.enabled) }
    var scheduleRealtime by remember { mutableStateOf(initial.scheduleRealtime) }
    var scheduleDaily by remember { mutableStateOf(initial.scheduleDaily) }
    var backupExisting by remember { mutableStateOf(initial.backupExisting) }
    var requireCharging by remember { mutableStateOf(initial.requireCharging) }

    fun current() = initial.copy(
        enabled = enabled,
        scheduleRealtime = scheduleRealtime,
        scheduleDaily = scheduleDaily,
        backupExisting = backupExisting,
        requireCharging = requireCharging,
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
            SectionCard {
                Text("백업 정책", style = MaterialTheme.typography.titleSmall, color = TextPrimary)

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

                LabeledRow(
                    title = "충전 중에만 백업",
                    subtitle = "배터리 소모를 줄입니다",
                ) {
                    Switch(
                        checked = requireCharging,
                        onCheckedChange = { requireCharging = it; commitPolicy() },
                    )
                }
                Text(
                    "Wi-Fi 전용은 고정입니다 — 모바일 데이터에서는 어떤 경우에도 업로드하지 않습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                )

                HorizontalDivider(color = Surface2)

                Text("백업 시점", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                LabeledRow(
                    title = "사진 추가 시",
                    subtitle = "추가되는 즉시 올립니다. 놓친 것은 15분 주기로 확인",
                ) {
                    Switch(
                        checked = scheduleRealtime,
                        onCheckedChange = { scheduleRealtime = it; commitPolicy() },
                    )
                }
                LabeledRow(
                    title = "매일 새벽 ${DailySchedule.DEFAULT_HOUR}시",
                    subtitle = "하루에 한 번 모아서 올립니다",
                ) {
                    Switch(
                        checked = scheduleDaily,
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
                if (!scheduleRealtime && !scheduleDaily) {
                    Text(
                        "둘 다 꺼져 있어 자동으로 올리지 않습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Amber,
                    )
                }

                HorizontalDivider(color = Surface2)

                LabeledRow(
                    title = "과거 사진도 백업",
                    subtitle = "끄면 지금 이후에 추가된 사진만 올립니다",
                ) {
                    Switch(
                        checked = backupExisting,
                        onCheckedChange = { backupExisting = it; commitPolicy() },
                    )
                }

                HorizontalDivider(color = Surface2)

                OutlinedButton(
                    onClick = onOpenServerSettings,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("서버 설정") }
            }
        }
    }
}
