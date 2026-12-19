package pet.zaizai.noveltavern

import android.app.Application

/** Keeps a small, content-free trace so a crash can be diagnosed without USB debugging. */
class TavernApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val causes = generateSequence(error) { it.cause }.take(3).joinToString(" | ") { cause ->
                    val frames = cause.stackTrace.take(18).joinToString(";") {
                        "${it.className}.${it.methodName}:${it.lineNumber}"
                    }
                    "${cause.javaClass.name} [$frames]"
                }
                OverlayDiagnostics.record(this, "fatal thread=${thread.name} $causes")
            } finally {
                previous?.uncaughtException(thread, error)
            }
        }
    }
}
