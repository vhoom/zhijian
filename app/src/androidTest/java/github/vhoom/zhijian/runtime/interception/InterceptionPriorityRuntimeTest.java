package github.vhoom.zhijian.runtime.interception;

import android.content.Context;
import android.os.SystemClock;

import androidx.test.platform.app.InstrumentationRegistry;

import github.vhoom.zhijian.data.model.policy.RuleGroup;
import github.vhoom.zhijian.data.model.policy.RuleType;
import github.vhoom.zhijian.data.model.policy.RuleWindow;
import github.vhoom.zhijian.data.model.policy.ControlLevel;
import github.vhoom.zhijian.data.model.interception.InterceptionEffect;
import github.vhoom.zhijian.data.model.interception.InterceptionMode;
import github.vhoom.zhijian.data.model.settings.InterceptionOptions;
import github.vhoom.zhijian.data.model.settings.InteractionSettings;
import github.vhoom.zhijian.data.store.settings.InteractionSettingsStore;
import github.vhoom.zhijian.data.store.settings.GlobalSettings;
import github.vhoom.zhijian.domain.interception.ReminderSchedule;
import github.vhoom.zhijian.fixture.IsolatedVisitContext;
import github.vhoom.zhijian.ui.interception.session.InterceptionOutcomeWriter;
import github.vhoom.zhijian.util.config.AppConfig;
import github.vhoom.zhijian.util.permission.PermissionStatusReader;
import github.vhoom.zhijian.data.model.runtime.PendingInterception;
import github.vhoom.zhijian.data.store.ZhijianStorage;
import github.vhoom.zhijian.data.store.PolicySnapshot;
import github.vhoom.zhijian.data.store.RuleGroupStore;
import github.vhoom.zhijian.data.store.interception.PendingInterceptionStore;
import github.vhoom.zhijian.data.store.usage.ContinuousUsageStore;
import github.vhoom.zhijian.domain.interception.InterceptionDecision;
import github.vhoom.zhijian.domain.interception.InterceptionEvaluation;
import github.vhoom.zhijian.domain.usage.ContinuousUsageCycle;
import github.vhoom.zhijian.util.time.BootIdentity;

import org.junit.Test;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assume.assumeTrue;
import static org.junit.Assert.assertTrue;

/**
 * 用正式运行入口验证新禁用优先展示，同时保留独立持久化的未完成休息。
 *
 * 维护日期：2026年12月09日
 */
public final class InterceptionPriorityRuntimeTest {
    /** 当前应用已有提醒时，新禁用替换展示，但不能删除未完成休息。 */
    @Test public void newBanPreservesRestForSameApp() {
        assertReminderReplacement(false);
    }

    /** 同组另一应用已有提醒时，当前应用优先展示禁用，原组级休息仍保留。 */
    @Test public void newBanPreservesSharedRestFromAnotherApp() {
        assertReminderReplacement(true);
    }

    /** 禁用页继续同时处理已有的全天提醒，保留休息和下一轮阈值。 */
    @Test public void continuingBanAcknowledgesOutstandingReminder() {
        assertContinuation(RuleType.CONTINUOUS, true, -1L);
    }

    /** 时段提醒尚未展示时，到期也只确认一次。 */
    @Test public void continuingBanIncludesDueWindowWithoutPriorPresentation() {
        assertContinuation(RuleType.WINDOW_CONTINUOUS, false, -1L);
    }

    /** 新一轮尚未用满时，禁用页继续保留上次提醒的确认起点。 */
    @Test public void continuingBanDoesNotPostponeAnUpcomingReminder() {
        assertContinuation(RuleType.CONTINUOUS, true, 60_000L);
    }

    /** @param type 全天或时段提醒 @param existing 是否已有休息事实
     * @param priorAcknowledgement 上次确认用量毫秒，-1 表示未确认 */
    private static void assertContinuation(RuleType type, boolean existing, long priorAcknowledgement) {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ZhijianStorage storage = ZhijianStorage.get(base);
        storage.ready().join();
        assumeTrue(GlobalSettings.readProtectionEnabled(base) && PermissionStatusReader.hasUsageAccess(base)
                && storage.snapshot().level() != ControlLevel.SEAL);
        String suffix = UUID.randomUUID().toString();
        IsolatedVisitContext context = new IsolatedVisitContext(base);
        RuleGroupStore groups = new RuleGroupStore(base);
        RuleGroup group = groups.create();
        String target = "test.overlap." + suffix;
        group.apps.add(target);
        group.apps.add(target + ".other");
        group.types.add(type);
        group.types.add(RuleType.WINDOW_BAN);
        group.continuousLimitMillis = 60_000L;
        group.interruptionPauseMillis = 60_000L;
        group.passDurationMillis = 180_000L;
        int minute = LocalTime.now().toSecondOfDay() / 60;
        int start = Math.floorMod(minute - 60, 1440);
        int end = (minute + 60) % 1440;
        group.windows.add(new RuleWindow("night", RuleType.WINDOW_BAN, start, end, 0L));
        RuleWindow window = new RuleWindow("remind", RuleType.WINDOW_CONTINUOUS, start, end, 60_000L);
        window.interruptionPauseMillis = 60_000L;
        if (type == RuleType.WINDOW_CONTINUOUS) group.windows.add(window);
        String policyId = "group:" + group.id;
        String key = type == RuleType.CONTINUOUS ? policyId
                : ReminderSchedule.cycleKey(policyId, window, System.currentTimeMillis(), ZoneId.systemDefault().getId());
        PendingInterceptionStore pending = new PendingInterceptionStore(context);
        try {
            groups.save(group).join();
            PolicySnapshot policies = storage.snapshot();
            String tracking = policies.usageStart(policyId).id;
            String boot = BootIdentity.read(context);
            long wall = System.currentTimeMillis();
            long elapsed = SystemClock.elapsedRealtime();
            ContinuousUsageStore cycles = new ContinuousUsageStore(context);
            cycles.save(key, new ContinuousUsageCycle(boot, wall, elapsed, 90_000L, 0L, target, "", 2L), tracking);
            if (existing) {
                InterceptionDecision reminder = new InterceptionDecision(target, policyId, policies.revisionOf(policyId),
                        InterceptionDecision.Kind.INTERRUPT, InterceptionDecision.Trigger.CONTINUOUS, policies.level(),
                        "", 60_000L, 60_000L, 0L, 180_000L, 60_000L);
                pending.saveRest(new PendingInterception(reminder, suffix, boot, wall, elapsed, 2L, wall,
                        key, 0L, priorAcknowledgement));
            }
            InterceptionRuntime runtime = new InterceptionRuntime(context);
            runtime.observeForeground(target);
            PendingInterception ban = runtime.evaluate(target).pending;
            assertNotNull(ban);
            assertEquals(InterceptionDecision.Trigger.WINDOW_BAN, ban.decision.trigger);
            if (!existing) assertTrue(pending.rests(policyId).isEmpty());
            InteractionSettings defaults = new InteractionSettingsStore(context, new AppConfig(context))
                    .read(InterceptionMode.WUWEI);
            InteractionSettings direct = new InteractionSettings(defaults.enabledChallenges, defaults.holdRange,
                    defaults.word, new InterceptionOptions(false, false));
            PendingInterception rechecked = runtime.evaluate(target).pending;
            assertNotNull(rechecked);
            assertEquals("A page recheck must preserve the visit where continue was pressed",
                    ban.startedAtMs, rechecked.startedAtMs);
            long clickedWall = System.currentTimeMillis();
            long clickedElapsed = SystemClock.elapsedRealtime();
            if (priorAcknowledgement >= 0L) {
                // 模拟较晚的前台检查先写入周期。点击时只用了 90 秒，后来才达到 120 秒阈值。
                cycles.save(key, new ContinuousUsageCycle(boot, clickedWall + 30_000L, clickedElapsed + 30_000L,
                        120_000L, 0L, target, "", 2L), tracking);
            }
            new InterceptionOutcomeWriter(context).save(ban.decision, ban.sessionId, ban.occurredAtMs, null,
                    direct, InterceptionEffect.RETURN_TO_TARGET, UUID.randomUUID().toString(), clickedWall,
                    clickedElapsed, boot).join();
            if (priorAcknowledgement >= 0L) {
                assertEquals(priorAcknowledgement, pending.rests(policyId).get(0).acknowledgedUsageMs);
                cycles.save(key, new ContinuousUsageCycle(boot, System.currentTimeMillis(), SystemClock.elapsedRealtime(),
                        90_000L, 0L, target, "", 2L), tracking);
            }
            assertNull("Returning from the ban must not open another page", runtime.evaluate(target).decision);
            assertEquals(1, pending.rests(policyId).size());
            PendingInterception rest = pending.rests(policyId).get(0);
            if (existing) assertEquals(suffix, rest.sessionId);
            assertTrue("An earlier evaluation cannot relaunch the acknowledged reminder", runtime.isLaunchSuppressed(rest));
            if (priorAcknowledgement >= 0L) assertEquals(priorAcknowledgement, rest.acknowledgedUsageMs);
            else assertTrue(rest.acknowledgedUsageMs >= 90_000L);
            cycles.save(key, new ContinuousUsageCycle(boot, System.currentTimeMillis(), SystemClock.elapsedRealtime(),
                    rest.acknowledgedUsageMs + 60_000L, 0L, target, "", 2L), tracking);
            PendingInterception next = runtime.evaluate(target).pending;
            assertNotNull("New usage must trigger the next reminder", next);
            assertFalse("A later threshold must still be displayable", runtime.isLaunchSuppressed(next));
            assertEquals(type == RuleType.CONTINUOUS ? InterceptionDecision.Trigger.CONTINUOUS
                    : InterceptionDecision.Trigger.WINDOW_CONTINUOUS, next.decision.trigger);
        } finally {
            for (PendingInterception fact : pending.restrictions()) {
                if (!policyId.equals(fact.decision.policyId)) continue;
                if (fact.decision.kind == InterceptionDecision.Kind.BLOCK) pending.clearBlock(fact);
                pending.clear(fact.decision.packageName, fact.sessionId);
            }
            PendingInterception shown = pending.read(target);
            if (shown != null) pending.clearPresentation(shown.sessionId);
            groups.remove(group.id).join();
            context.getSharedPreferences("continuous_usage_cycles", Context.MODE_PRIVATE).edit().remove(key).commit();
            context.close();
        }
    }

    /** @param switchedApp 是否从同组另一应用恢复提醒 */
    private static void assertReminderReplacement(boolean switchedApp) {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ZhijianStorage.get(context).ready().join();
        RuleGroupStore groups = new RuleGroupStore(context);
        PendingInterceptionStore pendingStore = new PendingInterceptionStore(context);
        String suffix = UUID.randomUUID().toString();
        String source = "priority.source." + suffix;
        String target = switchedApp ? "priority.target." + suffix : source;
        RuleGroup group = groups.create();
        group.apps.add(source);
        group.apps.add("priority.target." + suffix);
        group.types.add(RuleType.CONTINUOUS);
        group.continuousLimitMillis = 60_000L;
        group.interruptionPauseMillis = 60_000L;
        group.passDurationMillis = 180_000L;
        group.types.add(RuleType.WINDOW_BAN);
        LocalTime now = LocalTime.now();
        int minute = now.getHour() * 60 + now.getMinute();
        group.windows.add(new RuleWindow("active-ban", RuleType.WINDOW_BAN,
                Math.floorMod(minute - 60, 1440), (minute + 60) % 1440, 0L));
        String oldSession = "old-reminder-" + suffix;
        String policyId = "group:" + group.id;
        try {
            groups.save(group).join();
            PolicySnapshot snapshot = ZhijianStorage.get(context).snapshot();
            assertEquals(policyId, snapshot.effectivePolicyId(source));
            InterceptionDecision reminder = new InterceptionDecision(source, policyId,
                    snapshot.revisionOf(policyId), InterceptionDecision.Kind.INTERRUPT,
                    InterceptionDecision.Trigger.CONTINUOUS, snapshot.level(), "",
                    60_000L, 60_000L, 0L, 180_000L, 60_000L);
            String bootId = BootIdentity.read(context);
            long wall = System.currentTimeMillis();
            long elapsed = SystemClock.elapsedRealtime();
            PendingInterception rest = new PendingInterception(reminder, oldSession, bootId,
                    wall, elapsed, 0L, wall, policyId, 0L);
            new ContinuousUsageStore(context).save(policyId, new ContinuousUsageCycle(
                    bootId, wall, elapsed, 60_000L, 0L, source, "", 0L), snapshot.usageStart(policyId).id);
            pendingStore.saveRest(rest);
            pendingStore.save(rest);

            InterceptionEvaluation result = new InterceptionRuntime(context).evaluate(target);
            PendingInterception replacement = result.pending;
            assertNotNull(replacement);
            assertEquals(InterceptionDecision.Kind.BLOCK, replacement.decision.kind);
            assertEquals(InterceptionDecision.Trigger.WINDOW_BAN, replacement.decision.trigger);
            assertEquals(target, replacement.decision.packageName);
            assertNotEquals(oldSession, replacement.sessionId);
            assertEquals(replacement.sessionId, pendingStore.read(target).sessionId);
            PendingInterception retainedRest = pendingStore.restFor(rest);
            assertNotNull("Replacing the page must not erase the rest obligation", retainedRest);
            assertEquals(oldSession, retainedRest.sessionId);
            assertEquals(wall, retainedRest.occurredAtMs);
            assertEquals(policyId, retainedRest.continuousKey);
            assertEquals(1, pendingStore.rests(policyId).size());
            PendingInterception persistedBlock = pendingStore.restrictions().stream()
                    .filter(value -> value.sessionId.equals(replacement.sessionId)
                            && value.decision.kind == InterceptionDecision.Kind.BLOCK)
                    .findFirst().orElse(null);
            assertNotNull("The new ban must have its own persistent restriction", persistedBlock);
        } finally {
            for (PendingInterception fact : pendingStore.restrictions()) {
                if (!policyId.equals(fact.decision.policyId)) continue;
                if (fact.decision.kind == InterceptionDecision.Kind.BLOCK) pendingStore.clearBlock(fact);
                pendingStore.clear(fact.decision.packageName, fact.sessionId);
            }
            pendingStore.clear(source, oldSession);
            groups.remove(group.id).join();
            assertTrue("The test cycle must be removed", context
                    .getSharedPreferences("continuous_usage_cycles", Context.MODE_PRIVATE)
                    .edit().remove(policyId).commit());
        }
    }
}
