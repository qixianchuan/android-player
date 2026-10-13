package com.atomcode.androidplayer.ui

import android.app.Activity
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.media3.ui.PlayerView
import com.atomcode.androidplayer.kernel.PlayerViewAttachable

/**
 * 浮动小窗控制器（R38 自 MainActivity 抽出，V1.3 架构健康续）：
 * - WindowManager 悬浮窗创建/移除（TYPE_APPLICATION_OVERLAY）
 * - 拖动移动窗口 + 单击回到应用
 * - 渲染转移：内核挂到悬浮窗内新 PlayerView（经 PlayerViewAttachable）
 *
 * 状态（floatMode/floatRoot/拖动坐标）全部收口本类；
 * Activity 只保留入口判定（权限/滤镜互斥）与生命周期转发。
 */
class FloatWindowController(private val activity: Activity) {

    var floatMode = false
        private set

    private var floatRoot: FrameLayout? = null
    private val gestureDetector =
        android.view.GestureDetector(activity, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                bringActivityToFront()
                return true
            }
        })

    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0

    private val touchListener = View.OnTouchListener { root, event ->
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                val params = root.layoutParams as WindowManager.LayoutParams
                startX = params.x
                startY = params.y
            }
            MotionEvent.ACTION_MOVE -> {
                val params = root.layoutParams as WindowManager.LayoutParams
                // 2026-10-13 走查 U-5：边界钳制。原实现无 clamp，持续单侧拖动可把
                // 320x180dp 小窗完全移出可视区，之后无法触达（只能回应用走 exitFloat）。
                // END 锚点下 x 从右缘起算（左拖 x 增大），钳到 [0, 屏宽-窗宽]。
                val dm = activity.resources.displayMetrics
                val winW = if (root.width > 0) root.width else params.width
                val winH = if (root.height > 0) root.height else params.height
                params.x = (startX + (downRawX - event.rawX).toInt())
                    .coerceIn(0, (dm.widthPixels - winW).coerceAtLeast(0))
                params.y = (startY + (event.rawY - downRawY).toInt())
                    .coerceIn(0, (dm.heightPixels - winH).coerceAtLeast(0))
                (root.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                    .updateViewLayout(root, params)
            }
        }
        true
    }

    /** 单击小窗：把 Activity 提到前台（onResume 里统一回归主渲染） */
    private fun bringActivityToFront() {
        activity.startActivity(
            android.content.Intent(activity, activity.javaClass)
                .addFlags(
                    android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
        )
    }

    /** 渲染转移：主界面播放器区让位，内核挂到悬浮窗内的新 PlayerView */
    fun enter(kernel: PlayerViewAttachable, onAttached: (View) -> Unit) {
        floatMode = true
        val dm = activity.resources.displayMetrics
        val sizePx = { dp: Int -> (dp * dm.density).toInt() }
        val root = FrameLayout(activity).apply {
            setBackgroundColor(0xFF000000.toInt())
            val pv = PlayerView(activity).apply {
                setUseController(false)
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            }
            addView(pv)
        }
        floatRoot = root

        val params = WindowManager.LayoutParams(
            sizePx(320),
            sizePx(180),
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = sizePx(16)
            y = sizePx(96)
        }
        (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(root, params)
        root.setOnTouchListener(touchListener)

        kernel.attachPlayerView(root.getChildAt(0) as PlayerView)
        onAttached(root)
    }

    /** 返回主界面：移除悬浮窗，内核渲染转回主界面 PlayerView */
    fun exit(kernel: PlayerViewAttachable?) {
        if (!floatMode) return
        floatMode = false
        kernel?.attachPlayerView(null)
        removeWindow()
    }

    /** 仅移除窗口视图（不转移渲染）：onDestroy 兜底用，播放所有权随 Activity 销毁 */
    fun destroy() {
        if (!floatMode) return
        floatMode = false
        removeWindow()
    }

    private fun removeWindow() {
        floatRoot?.let { root ->
            runCatching {
                (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeViewImmediate(root)
            }
            (root.getChildAt(0) as? PlayerView)?.player = null
        }
        floatRoot = null
    }
}
