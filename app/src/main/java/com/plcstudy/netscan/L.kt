package com.plcstudy.netscan

import android.content.Context

/** 다국어 문자열 도우미: 기기(또는 앱별) 언어에 맞는 strings.xml 값을 돌려줌 */
object L {
    private lateinit var ctx: Context
    fun init(c: Context) { ctx = c.applicationContext }
    fun s(id: Int): String = ctx.getString(id)
    fun f(id: Int, vararg a: Any?): String = ctx.getString(id, *a)
}
