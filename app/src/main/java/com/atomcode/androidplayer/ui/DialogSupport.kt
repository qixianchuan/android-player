package com.atomcode.androidplayer.ui

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** R74：PlayerDialogs 拆出各对话框共用的短 Toast 扩展 */
internal fun AppCompatActivity.toast(resId: Int) {
    Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
}