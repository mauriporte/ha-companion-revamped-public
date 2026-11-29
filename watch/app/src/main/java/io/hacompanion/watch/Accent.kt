package io.hacompanion.watch

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.wear.tiles.TileService
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The assistant screen and tiles' accent: files/accent ("#RRGGBB", pushed over adb) overrides it on this watch only;
 * otherwise "accent" from the JSON at Config.accentUrl (read with the HA token, so several devices can share one),
 * cached in files/accent_shared; otherwise orange.
 */
object Accent {
    val ORANGE = Color(0xFFE8650A)

    fun color(ctx: Context): Color = read(ctx, "accent") ?: read(ctx, "accent_shared") ?: ORANGE

    private fun read(ctx: Context, name: String) =
        File(ctx.filesDir, name).takeIf { it.exists() }?.readText()?.trim()?.let(RingTile::hexColor)

    /** Re-reads the accent JSON (blocking; call off the main thread). Unreachable keeps the cache; a JSON without "accent" clears it. */
    fun refresh(ctx: Context) {
        val token = File(ctx.filesDir, "token").takeIf { it.exists() }?.readText()?.trim().orEmpty()
        if (Config.accentUrl.isBlank() || token.isEmpty()) return
        // shortcut: one URL only, so where it is unreachable the cached accent stays
        val accent = runCatching {
            OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url(Config.accentUrl).header("Authorization", "Bearer $token").build()).execute().use {
                    when {
                        it.code == 404 -> ""
                        it.isSuccessful -> JSONObject(it.body!!.string()).optString("accent").takeIf { a -> RingTile.hexColor(a) != null }.orEmpty()
                        else -> null
                    }
                }
        }.getOrNull() ?: return
        val f = File(ctx.filesDir, "accent_shared")
        if ((f.takeIf { it.exists() }?.readText() ?: "") == accent) return
        if (accent.isEmpty()) f.delete() else f.writeText(accent)
        listOf(AssistantVoiceTile::class.java, AssistantTextTile::class.java, Assistant2VoiceTile::class.java, Assistant2TextTile::class.java).forEach { TileService.getUpdater(ctx).requestUpdate(it) }
    }
}
