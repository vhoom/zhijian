package github.vhoom.zhijian.runtime.interception;

import github.vhoom.zhijian.data.model.runtime.PendingInterception;
import github.vhoom.zhijian.data.source.ReminderUsageReader;
import github.vhoom.zhijian.data.store.PolicySnapshot;
import github.vhoom.zhijian.domain.interception.InterceptionDecision;
import github.vhoom.zhijian.domain.interception.RuleEngine;
import github.vhoom.zhijian.domain.usage.ContinuousUsageCycle;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 从同一次用量快照识别首次到期的提醒。前台判定和禁用页继续使用相同的周期与时段边界。
 *
 * 维护日期：2026年12月09日
 */
final class ReminderOccurrences {
    private final ReminderUsageReader.Snapshot usage;
    private final String bootId;
    private final long wallMs;
    private final long elapsedMs;

    /** @param usage 当前用量快照 @param bootId 启动身份 @param wallMs 墙钟毫秒 @param elapsedMs 单调时钟毫秒 */
    ReminderOccurrences(ReminderUsageReader.Snapshot usage, String bootId, long wallMs, long elapsedMs) {
        this.usage = usage;
        this.bootId = bootId;
        this.wallMs = wallMs;
        this.elapsedMs = elapsedMs;
    }

    /** @param due 本次命中的连续提醒 @param rests 已持久化的休息事实 @return 首次触发的事实，已有同次记录时为空 */
    PendingInterception newActive(InterceptionDecision due, List<PendingInterception> rests) {
        for (PendingInterception rest : rests) {
            if (rest.decision.trigger == due.trigger && rest.decision.windowId.equals(due.windowId)
                    && usage.sameOccurrence(rest, due)) return null;
        }
        return occurrence(due, usage.cycle(due), wallMs, usage.keyFor(due), usage.floorFor(due), usage.ceilingFor(due));
    }

    /** @param policies 已提交策略 @param target 目标包名 @param passMs 缺省放行毫秒
     * @param rests 已知事实 @return 最近已结束窗口中尚未登记的到期提醒 */
    List<PendingInterception> newCompleted(PolicySnapshot policies, String target, long passMs,
            List<PendingInterception> rests) {
        List<PendingInterception> result = new ArrayList<>();
        String policyId = policies.effectivePolicyId(target);
        for (ReminderUsageReader.CompletedWindow window : usage.completedWindows()) {
            ContinuousUsageCycle cycle = usage.cycle(window);
            if (cycle == null || rests.stream().anyMatch(rest -> rest.decision.trigger == InterceptionDecision.Trigger.WINDOW_CONTINUOUS
                    && window.cycleKey.equals(rest.continuousKey))) continue;
            InterceptionDecision due = RuleEngine.completedWindowReminder(target, policyId, policies.revisionOf(policyId),
                    policies.level(), window.window, window.interval, cycle.usedMs, wallMs, passMs);
            if (due != null) result.add(occurrence(due, cycle, window.interval.endMs - 1L, window.cycleKey,
                    window.interval.startMs, window.interval.endMs));
        }
        return result;
    }

    /** @param due 提醒决定 @param cycle 统计周期 @param occurred 触发墙钟毫秒 @param key 统计键
     * @param floor 起始边界（含） @param ceiling 结束边界（不含） @return 尚未确认的休息事实 */
    private PendingInterception occurrence(InterceptionDecision due, ContinuousUsageCycle cycle, long occurred,
            String key, long floor, long ceiling) {
        return new PendingInterception(due, UUID.randomUUID().toString(), bootId, wallMs, elapsedMs,
                cycle == null ? -1L : cycle.generation, occurred, key, floor, -1L, ceiling);
    }
}
