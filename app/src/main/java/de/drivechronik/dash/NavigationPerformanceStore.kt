package de.drivechronik.dash

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object NavigationPerformanceStore {

    private const val MAX_BYTES = 2L * 1024L * 1024L

    private const val HEADER =
        "timestampMs,source,simulation,centered,mapReady," +
        "windowMs,uiFrames,uiMaxMs,renderFrames,renderMaxMs," +
        "gpsUpdates,gpsMaxMs,positionUpdates,positionAgeMs," +
        "cameraMoves,cameraMaxMs"

    private val lock = Any()

    private val worker = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(128),
        ThreadPoolExecutor.DiscardOldestPolicy()
    )

    private fun current(context: Context): File =
        File(context.filesDir, "navigation-performance.csv")

    private fun previous(context: Context): File =
        File(context.filesDir, "navigation-performance.previous.csv")

    fun record(context: Context, row: String) {

        val app = context.applicationContext

        worker.execute {

            try {

                synchronized(lock) {

                    val file = current(app)

                    if (file.length() >= MAX_BYTES) {

                        val archive = previous(app)

                        if (archive.exists()) {
                            check(archive.delete())
                        }

                        check(file.renameTo(archive))
                    }

                    file.appendText(
                        row + "\n",
                        Charsets.UTF_8
                    )
                }

            } catch (e: Exception) {

                Log.e(
                    "DashNavPerf",
                    "Performance-Datei konnte nicht geschrieben werden",
                    e
                )
            }
        }
    }

    fun export(context: Context, uri: Uri): Boolean {

        synchronized(lock) {

            val files = listOf(
                previous(context),
                current(context)
            ).filter {
                it.isFile && it.length() > 0L
            }

            val output =
                context.contentResolver.openOutputStream(
                    uri,
                    "wt"
                ) ?: error("Exportdatei nicht verfügbar")

            output.use { out ->

                out.write(
                    (HEADER + "\n").toByteArray(
                        Charsets.UTF_8
                    )
                )

                files.forEach { file ->

                    file.inputStream().use { input ->

                        input.copyTo(out)
                    }
                }
            }

            return files.isNotEmpty()
        }
    }
}
