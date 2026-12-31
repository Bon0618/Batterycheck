package com.batterycheck.app.collect

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/** Shizuku(셸 권한) 연결 상태와 명령 실행 */
object ShizukuShell {

    enum class State {
        /** Shizuku 가 설치되지 않았거나 실행 중이 아님 */
        UNAVAILABLE,
        /** 실행 중이지만 이 앱에 사용 허용을 하지 않음 */
        NEEDS_PERMISSION,
        READY,
    }

    fun state(): State = try {
        when {
            !Shizuku.pingBinder() || Shizuku.isPreV11() -> State.UNAVAILABLE
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> State.READY
            else -> State.NEEDS_PERMISSION
        }
    } catch (e: Throwable) {
        State.UNAVAILABLE
    }

    /**
     * 셸 권한으로 명령을 실행한다. API 13 에서 비공개가 된 newProcess 를 리플렉션으로 부른다
     * (proguard-rules.pro 에서 rikka.shizuku 를 남겨 둔다).
     */
    fun start(vararg cmd: String): Process {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
        )
        method.isAccessible = true
        return method.invoke(null, arrayOf(*cmd), null, null) as Process
    }
}
