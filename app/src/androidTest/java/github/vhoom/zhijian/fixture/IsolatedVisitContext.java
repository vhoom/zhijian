package github.vhoom.zhijian.fixture;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import java.util.UUID;

/**
 * 给前台切换及禁用继续用例提供独立的访问确认文件，其他依赖仍使用正式应用上下文。
 *
 * 维护日期：2026年12月09日
 */
public final class IsolatedVisitContext extends ContextWrapper implements AutoCloseable {
    private final String preferencesName = "test.block-continuation." + UUID.randomUUID();

    /** @param context 提供系统服务和已提交策略的目标应用上下文 */
    public IsolatedVisitContext(Context context) { super(context.getApplicationContext()); }

    /** @return 供后台提交使用的同一隔离上下文 */
    @Override public Context getApplicationContext() { return this; }

    /** @param name 偏好名 @param mode 访问模式 @return 访问确认使用用例专属文件 */
    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
        return super.getSharedPreferences("block_continuations".equals(name) ? preferencesName : name, mode);
    }

    /** 清理本用例的前台记录和访问确认。 */
    @Override public void close() { getBaseContext().deleteSharedPreferences(preferencesName); }
}
