package github.vhoom.zhijian.runtime.interception;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.SystemClock;

import androidx.test.platform.app.InstrumentationRegistry;

import github.vhoom.zhijian.data.model.policy.ControlLevel;
import github.vhoom.zhijian.data.model.runtime.PendingInterception;
import github.vhoom.zhijian.data.store.ZhijianStorage;
import github.vhoom.zhijian.data.store.interception.PendingInterceptionStore;
import github.vhoom.zhijian.data.store.settings.GlobalSettings;
import github.vhoom.zhijian.domain.interception.InterceptionDecision;
import github.vhoom.zhijian.domain.interception.InterceptionEvaluation;
import github.vhoom.zhijian.util.config.AppConfig;
import github.vhoom.zhijian.util.time.BootIdentity;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 总开关的默认读取、关闭期间停止评估及保留原提醒的回归。
 *
 * 维护日期：2026年12月06日
 */
public final class ProtectionSwitchTest {
    /** 未设置及类型损坏均默认开启，正常关闭值可由独立读取入口取得。 */
    @Test public void missingOrInvalidPreferenceDefaultsToEnabled() {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String file = "protection-switch-test-" + UUID.randomUUID();
        Context isolated = new ContextWrapper(base) {
            /** @param name 原偏好文件名 @param mode Android 访问模式 @return 用例独立偏好文件 */
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return super.getSharedPreferences(file, mode);
            }
        };
        SharedPreferences preferences = isolated.getSharedPreferences("global_settings", Context.MODE_PRIVATE);
        try {
            assertTrue(GlobalSettings.readProtectionEnabled(isolated));
            preferences.edit().putBoolean("protection_enabled", false).apply();
            assertFalse(GlobalSettings.readProtectionEnabled(isolated));
            preferences.edit().putString("protection_enabled", "invalid").apply();
            assertTrue(GlobalSettings.readProtectionEnabled(isolated));
        } finally {
            base.deleteSharedPreferences(file);
        }
    }

    /** 关闭覆盖所有强度和两类拦截，禁止旧决定展示，重开仍保留原会话与休息要求。 */
    @Test public void disabledProtectionSuppressesEveryLevelWithoutClearingPendingFacts() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ZhijianStorage.get(context).ready().join();
        GlobalSettings settings = new GlobalSettings(context, new AppConfig(context));
        SharedPreferences preferences = context.getSharedPreferences("global_settings", Context.MODE_PRIVATE);
        boolean wasPresent = preferences.contains("protection_enabled");
        boolean original = settings.protectionEnabled();
        PendingInterceptionStore pending = new PendingInterceptionStore(context);
        InterceptionRuntime runtime = new InterceptionRuntime(context);
        try {
            for (ControlLevel level : ControlLevel.values()) {
                for (InterceptionDecision.Kind kind : InterceptionDecision.Kind.values()) {
                    String target = "protection.test." + UUID.randomUUID();
                    boolean reminder = kind == InterceptionDecision.Kind.INTERRUPT;
                    InterceptionDecision decision = new InterceptionDecision(target, "app:" + target, 1L,
                            kind, reminder ? InterceptionDecision.Trigger.CONTINUOUS
                                    : InterceptionDecision.Trigger.DAILY_LIMIT,
                            level, "", 60_000L, 60_000L, 0L, 60_000L, reminder ? 60_000L : 0L);
                    PendingInterception fact = new PendingInterception(decision, UUID.randomUUID().toString(),
                            BootIdentity.read(context), System.currentTimeMillis(), SystemClock.elapsedRealtime());
                    try {
                        pending.save(fact);
                        if (reminder) pending.saveRest(fact);
                        settings.setProtectionEnabled(false);
                        InterceptionEvaluation evaluation = runtime.evaluate(target);
                        assertNull(evaluation.decision);
                        assertNull(evaluation.pending);
                        assertTrue(runtime.isPresentationSuppressed(decision));
                        assertEquals(fact.sessionId, pending.read(target).sessionId);
                        settings.setProtectionEnabled(true);
                        assertFalse(runtime.isPresentationSuppressed(decision));
                        assertEquals(fact.sessionId, pending.read(target).sessionId);
                        if (reminder) {
                            assertEquals(fact.sessionId, pending.rests(decision.policyId).get(0).sessionId);
                            assertEquals(60_000L, pending.rests(decision.policyId).get(0)
                                    .decision.minimumInterruptionPauseDurationMs);
                        }
                    } finally {
                        pending.clear(target, fact.sessionId);
                    }
                }
            }
        } finally {
            if (wasPresent) settings.setProtectionEnabled(original);
            else preferences.edit().remove("protection_enabled").apply();
        }
    }
}
