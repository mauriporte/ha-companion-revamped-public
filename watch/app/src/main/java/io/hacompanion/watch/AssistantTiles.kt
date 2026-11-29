package io.hacompanion.watch

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.google.common.util.concurrent.ListenableFuture

/**
 * An assistant tile: one big accent-coloured button on near-black that opens AssistantActivity in [mode]. Nothing is fetched, so it
 * draws instantly. Two subclasses, because Wear OS shows one tile per service: Hablar (voice) and Escribir (text).
 */
abstract class AssistantTile(
    private val mode: String, private val icon: ImageVector, private val verb: String,
    private val who: Assistant = Assistant.FIRST,
    private val screen: Class<out AssistantActivity> = AssistantActivity::class.java,
) : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        Config.load(this)
        val label = "$verb ${who.label}" // the name comes from config.json
        val open = ModifiersBuilders.Clickable.Builder().setId(mode).setOnClick(
            ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(screen.name)
                    .addKeyToExtraMapping(AssistantActivity.MODE, ActionBuilders.AndroidStringExtra.Builder().setValue(mode).build())
                    .build()
            ).build()
        ).build()
        val column = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open).build())
            .addContent(LayoutElementBuilders.Image.Builder().setResourceId("button").setWidth(dp(BUTTON_DP)).setHeight(dp(BUTTON_DP)).build())
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(10f)).build())
            .addContent(
                LayoutElementBuilders.Text.Builder().setText(label).setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder().setSize(sp(16f)).setColor(argb(SOFT.toArgb())).build()
                ).build()
            )
            .build()
        val root = LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand()).addContent(column).build()
        return now(TileBuilders.Tile.Builder().setResourcesVersion(resVersion()).setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root)).build())
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        now(ResourceBuilders.Resources.Builder().setVersion(resVersion()).addIdToImageMapping("button", RingTile.png(RingTile.button(icon, DISC, Accent.color(this), BUTTON_PX))).build())

    /** The accent is in the version, so a new colour redraws the button instead of reusing the cached one. */
    private fun resVersion() = "assistant-1-" + Integer.toHexString(Accent.color(this).toArgb())

    private fun <T> now(v: T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { it.set(v); "assistant-tile" }

    companion object {
        private const val BUTTON_DP = 110f
        private const val BUTTON_PX = 240
        private val DISC = Color(0xFF1C1C1E)
        private val SOFT = Color(0xFFC9CBD3)
    }
}

class AssistantVoiceTile : AssistantTile(AssistantActivity.VOICE, Icons.Filled.Mic, "Hablar con")

class AssistantTextTile : AssistantTile(AssistantActivity.TEXT, Icons.Filled.Keyboard, "Escribir a")

class Assistant2VoiceTile : AssistantTile(AssistantActivity.VOICE, Icons.Filled.Mic, "Hablar con", Assistant.SECOND, Assistant2Activity::class.java)

class Assistant2TextTile : AssistantTile(AssistantActivity.TEXT, Icons.Filled.Keyboard, "Escribir a", Assistant.SECOND, Assistant2Activity::class.java)

/** The first assistant for any watch face slot: a mic that opens the voice screen. */
class AssistantComplication : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest) = build(request.complicationType)

    override fun getPreviewData(type: ComplicationType) = build(type)

    private fun build(type: ComplicationType): ComplicationData? {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, AssistantActivity::class.java).putExtra(AssistantActivity.MODE, AssistantActivity.VOICE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val mic = MonochromaticImage.Builder(Icon.createWithResource(this, R.drawable.ic_mic)).build()
        Config.load(this)
        val name = PlainComplicationText.Builder(Assistant.FIRST.label).build()
        return when (type) {
            ComplicationType.MONOCHROMATIC_IMAGE -> MonochromaticImageComplicationData.Builder(mic, name).setTapAction(open).build()
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(name, name).setMonochromaticImage(mic).setTapAction(open).build()
            else -> null
        }
    }
}
