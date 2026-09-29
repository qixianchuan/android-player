package com.atomcode.androidplayer.ui

import android.app.Activity

/**
 * Cast 投屏会话控制器（R38 自 MainActivity 抽出，V1.3 架构健康续）：
 * - CastContext 能力探测（无 GMS 时为 null）
 * - SessionManagerListener 的活跃回调（started/resumed → 进入，ended/suspended → 退出）
 * - onStart/onStop 的监听注册/注销（官方生命周期模式）
 *
 * 进入/退出 Cast 的实际内核切换经 [Host] 回 Activity（需 session/渲染/UI 资源，
 * 留在 UI 层）；本类只管理"会话事件 → 时机"这一段。
 */
class CastSessionController(
    activity: Activity,
    private val host: Host,
) {

    /** 会话时机回调（Activity 实现） */
    interface Host {
        /** 会话建立/恢复：Activity 执行 enterCast（本地暂停 + 切 CastKernel + 重投流） */
        fun onCastSessionEstablished()
        /** 会话结束/挂起：Activity 执行 exitCast（切回本地内核 + 断点续播） */
        fun onCastSessionEnded()
    }

    /** CastContext：无 GMS 时为 null（能力探测） */
    val castContext: com.google.android.gms.cast.framework.CastContext? by lazy {
        try {
            com.google.android.gms.cast.framework.CastContext.getSharedInstance(activity)
        } catch (_: Exception) {
            null
        }
    }

    private val sessionManagerListener =
        object : com.google.android.gms.cast.framework.SessionManagerListener<com.google.android.gms.cast.framework.CastSession> {
            override fun onSessionStarted(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {
                host.onCastSessionEstablished()
            }

            override fun onSessionResumed(session: com.google.android.gms.cast.framework.CastSession, wasSuspended: Boolean) {
                host.onCastSessionEstablished()
            }

            override fun onSessionEnded(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                host.onCastSessionEnded()
            }

            override fun onSessionSuspended(session: com.google.android.gms.cast.framework.CastSession, reason: Int) {
                host.onCastSessionEnded()
            }

            override fun onSessionStarting(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionStartFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
            override fun onSessionEnding(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionResumeFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
            override fun onSessionResuming(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {}
        }

    /** 官方模式：onStart 注册 */
    fun attachListener() {
        castContext?.sessionManager?.addSessionManagerListener(
            sessionManagerListener,
            com.google.android.gms.cast.framework.CastSession::class.java,
        )
    }

    /** 官方模式：onStop 注销 */
    fun detachListener() {
        castContext?.sessionManager?.removeSessionManagerListener(
            sessionManagerListener,
            com.google.android.gms.cast.framework.CastSession::class.java,
        )
    }

    /**
     * R63 E-02：当前是否有活跃 Cast 会话（供 Activity 主动对账）。
     *
     * 官方 [com.google.android.gms.cast.framework.SessionManager] **不会为已结束的会话补发回调**，
     * 而 MainActivity.onStop 已经 [detachListener] —— 投屏期间按 Home、随后在电视端结束会话，
     * 回到前台时既收不到 `onSessionEnded`、重新 attach 也不会有任何事件，
     * `castMode` 就永久停在 true（黑屏 + 内核对着死会话）。
     * 官方模式要求注册/注销严格配对，所以补事件不是正确解法；正确解法是
     * **回前台时主动对账一次**。
     */
    fun hasActiveSession(): Boolean = castContext?.sessionManager?.currentCastSession != null
}
