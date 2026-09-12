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
}
