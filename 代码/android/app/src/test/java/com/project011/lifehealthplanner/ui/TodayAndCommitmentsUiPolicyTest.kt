package com.project011.lifehealthplanner.ui

import com.project011.lifehealthplanner.data.command.DeferralReason
import com.project011.lifehealthplanner.data.local.CommitmentEntity
import com.project011.lifehealthplanner.domain.ledger.CommitmentKind
import com.project011.lifehealthplanner.domain.ledger.CommitmentProgress
import com.project011.lifehealthplanner.domain.ledger.CommitmentUnit
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayAndCommitmentsUiPolicyTest {
    @Test
    fun timeAndWeekdayMaskFormattingCoversPresetsAndCustomMasks() {
        assertEquals("09:00", TodayUiPolicy.formatMinuteOfDay(9 * 60))
        assertEquals("24:00", TodayUiPolicy.formatMinuteOfDay(24 * 60))
        assertEquals("14:00–16:30", TodayUiPolicy.formatMinuteRange(14 * 60, 16 * 60 + 30))
        assertEquals(14 * 60 + 30, TodayUiPolicy.parseHhMm("14:30"))
        assertEquals(14 * 60 + 30, TodayUiPolicy.parseHhMm("14：30"))
        assertEquals(24 * 60, TodayUiPolicy.parseHhMm("24:00"))
        assertNull(TodayUiPolicy.parseHhMm("24:30"))
        assertNull(TodayUiPolicy.parseHhMm("bad"))

        assertEquals("工作日", TodayUiPolicy.formatDayMask(TodayUiPolicy.WEEKDAYS_MASK))
        assertEquals("周末", TodayUiPolicy.formatDayMask(TodayUiPolicy.WEEKEND_MASK))
        assertEquals("每天", TodayUiPolicy.formatDayMask(TodayUiPolicy.ALL_DAYS_MASK))
        assertEquals("未选择", TodayUiPolicy.formatDayMask(0))
        val monWed = TodayUiPolicy.toggleDay(TodayUiPolicy.toggleDay(0, 0), 2)
        assertEquals("周一、周三", TodayUiPolicy.formatDayMask(monWed))
    }

    @Test
    fun busyRangeAndRoutineTemplateValidationEnforcesMinimumSpanAndDayMask() {
        val valid = TodayUiPolicy.validateBusyRangeText("14:00", "16:00", "临时会议")
        assertTrue(valid is BusyRangeValidation.Valid)
        val ok = valid as BusyRangeValidation.Valid
        assertEquals(14 * 60, ok.startMin)
        assertEquals(16 * 60, ok.endMin)
        assertEquals("临时会议", ok.label)

        assertTrue(TodayUiPolicy.validateBusyRangeText("16:00", "15:00", "反了") is BusyRangeValidation.Invalid)
        assertTrue(TodayUiPolicy.validateBusyRangeText("14:00", "14:10", "太短") is BusyRangeValidation.Invalid)
        assertTrue(TodayUiPolicy.validateRoutineTemplate(0, 9 * 60, 12 * 60, "上班") is BusyRangeValidation.Invalid)
    }

    @Test
    fun undoBannerExpiresAfterFiveSecondsAndLatestWins() {
        val first = UndoBannerState(operationId = "op-1", message = "已完成 A", createdAtMs = 10_000L)
        assertTrue(TodayUiPolicy.isUndoAvailable(first, nowMs = 14_999L))
        assertEquals("op-1", TodayUiPolicy.undoTargetOnTap(first, nowMs = 14_999L))
        assertFalse(TodayUiPolicy.isUndoAvailable(first, nowMs = 15_000L))
        assertNull(TodayUiPolicy.undoTargetOnTap(first, nowMs = 15_000L))

        val second = UndoBannerState(operationId = "op-2", message = "已完成 B", createdAtMs = 11_000L)
        assertEquals("op-2", TodayUiPolicy.replaceUndoBanner(first, second).operationId)
    }

    @Test
    fun deferralAttributionChipsAutoDismissAfterThreeSecondsAndStayNullIfUntapped() {
        val banner = DeferralBannerState(ledgerOperationId = "postpone-1", itemTitle = "阅读", createdAtMs = 20_000L)
        assertTrue(TodayUiPolicy.isDeferralBannerVisible(banner, nowMs = 22_999L))
        assertEquals(
            DeferralReason.INTERRUPTED,
            TodayUiPolicy.resolveDeferralReason(banner, DeferralReason.INTERRUPTED, tappedAtMs = 21_000L),
        )
        assertNull(TodayUiPolicy.resolveDeferralReason(banner, tappedReasonKey = null, tappedAtMs = 21_000L))
        assertFalse(TodayUiPolicy.isDeferralBannerVisible(banner, nowMs = 23_000L))
        assertNull(
            TodayUiPolicy.resolveDeferralReason(banner, DeferralReason.LOW_ENERGY, tappedAtMs = 23_500L),
        )
    }

    @Test
    fun commitmentProgressTextShowsOnTimeAndRetroactiveDualMetrics() {
        val commitment = CommitmentEntity(
            id = "cmt-1",
            kind = CommitmentKind.WEEKLY_QUOTA,
            unit = CommitmentUnit.MINUTES,
            targetAmount = 180,
            periodKey = "2026-W50",
            timezone = "Asia/Shanghai",
            domain = "learning",
            title = "深度学习",
            createdAt = 1L,
            updatedAt = 1L,
        )
        val progress = CommitmentProgress(
            commitmentId = "cmt-1",
            kind = CommitmentKind.WEEKLY_QUOTA,
            unit = CommitmentUnit.MINUTES,
            periodKey = "2026-W50",
            targetAmount = 180,
            onTimeAmount = 120,
            retroactiveAmount = 150,
            carryoverFromPriorWeeksAmount = 0,
            remainingOnTimeAmount = 60,
            remainingRetroactiveAmount = 30,
            onTimeRatio = 120.0 / 180.0,
            retroactiveRatio = 150.0 / 180.0,
            completedMinutesOnTime = 120,
            completedMinutesRetroactive = 150,
            completedSessionsOnTime = 2,
            completedSessionsRetroactive = 3,
            carryoverMinutesFromPriorWeeks = 0,
            carryoverSessionsFromPriorWeeks = 0,
            activeEntryCount = 3,
        )
        val text = TodayUiPolicy.commitmentProgressText(commitment, progress)
        assertEquals("本周准时 120 / 180 分钟", text.primary)
        assertEquals("含跨周补完 150 分钟", text.retroactive)
        assertTrue(text.ratio in 0.65f..0.68f)
    }

    @Test
    fun todayScreenRemovedLegacyForcedDifficultyEnergySliderDialog() {
        val todayScreenFile = locateTodayScreenSource()
        val source = todayScreenFile.readText()
        assertFalse(
            "TodayScreen must not retain the legacy CheckInDialog modal",
            source.contains("CheckInDialog"),
        )
        assertFalse(
            "TodayScreen must not retain forced difficulty/energy Slider inputs",
            source.contains("Slider("),
        )
    }

    private fun locateTodayScreenSource(): File {
        val candidates = listOf(
            File("src/main/java/com/project011/lifehealthplanner/ui/screens/TodayScreen.kt"),
            File("app/src/main/java/com/project011/lifehealthplanner/ui/screens/TodayScreen.kt"),
            File("代码/android/app/src/main/java/com/project011/lifehealthplanner/ui/screens/TodayScreen.kt"),
        )
        candidates.firstOrNull { it.isFile }?.let { return it }
        var dir: File? = File(".").absoluteFile.normalize()
        while (dir != null) {
            val f = File(dir, "app/src/main/java/com/project011/lifehealthplanner/ui/screens/TodayScreen.kt")
            if (f.isFile) return f
            val f2 = File(dir, "代码/android/app/src/main/java/com/project011/lifehealthplanner/ui/screens/TodayScreen.kt")
            if (f2.isFile) return f2
            dir = dir.parentFile
        }
        error("Unable to locate TodayScreen.kt")
    }
}
