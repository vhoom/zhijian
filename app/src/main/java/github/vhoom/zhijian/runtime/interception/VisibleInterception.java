package github.vhoom.zhijian.runtime.interception;

import github.vhoom.zhijian.domain.interception.InterceptionDecision;

/**
 * 记录主线程上实际获得焦点的正式拦截窗口。每个页面实例持有自己的登记对象。
 *
 * 维护日期：2026年12月09日
 */
public final class VisibleInterception {
    private static VisibleInterception focused;
    private String sessionId;
    private InterceptionDecision decision;

    /** @param session 当前展示会话 @param shown 已装配并获得焦点的规则决定 */
    public void show(String session, InterceptionDecision shown) {
        sessionId = session;
        decision = shown;
        focused = this;
    }

    /** 窗口失焦或离开时撤销自己的登记，保留后来获得焦点的窗口。 */
    public void hide() {
        if (focused == this) focused = null;
    }

    /** @param session 拟展示会话 @param request 本次判定 @return 当前焦点窗口是否已承担同一请求 */
    public static boolean isShowing(String session, InterceptionDecision request) {
        return focused != null && focused.sessionId.equals(session) && focused.decision.samePresentation(request);
    }

    /** @param packageName 上报窗口事件的应用 @return 已获焦的拦截页是否覆盖该目标 */
    public static boolean covers(String packageName) {
        return focused != null && focused.decision.packageName.equals(packageName);
    }
}
