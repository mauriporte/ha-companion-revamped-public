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
 * An assistant tile: accent-coloured buttons on near-black that open the assistant's screen in [mode]. Nothing is fetched,
 * so it draws instantly. Wear OS shows one tile per service, hence one subclass per mode. The first assistant's tiles
 * also carry the second one when it is set up: [verb] on top and two smaller buttons side by side, each with its name.
 */
abstract class AssistantTile(
    private val mode: String, private val icon: ImageVector, private val verb: String,
    private val who: Assistant = Assistant.FIRST,
    private val screen: Class<out AssistantActivity> = AssistantActivity::class.java,
) : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        Config.load(this)
        // a pair's first slot shows both once the second one is set up
        val targets = when {
            who == Assistant.FIRST && Assistant.SECOND.pipeline.isNotBlank() ->
                listOf(Assistant.FIRST to AssistantActivity::class.java, Assistant.SECOND to Assistant2Activity::class.java)
            who == Assistant.THIRD && Assistant.FOURTH.pipeline.isNotBlank() ->
                listOf(Assistant.THIRD to Assistant3Activity::class.java, Assistant.FOURTH to Assistant4Activity::class.java)
            else -> listOf(who to screen)
        }
        val column = LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        if (targets.size == 1) {
            column.setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open(screen)).build())
                .addContent(button(BUTTON_DP))
                .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(10f)).build())
                .addContent(text("$verb ${who.label}", 16f)) // the name comes from config.json
        } else {
            val row = LayoutElementBuilders.Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            targets.forEachIndexed { i, (one, target) ->
                if (i > 0) row.addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(14f)).build())
                row.addContent(
                    LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                        .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open(target)).build())
                        .addContent(button(SMALL_DP))
                        .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(6f)).build())
                        .addContent(text(one.label, 15f))
                        .build()
                )
            }
            column.addContent(text(if (mode == AssistantActivity.VOICE) "Hablar" else "Escribir", 16f))
                .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(10f)).build())
                .addContent(row.build())
        }
        val root = LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand()).addContent(column.build()).build()
        return now(TileBuilders.Tile.Builder().setResourcesVersion(resVersion()).setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root)).build())
    }

    private fun open(target: Class<out AssistantActivity>) = ModifiersBuilders.Clickable.Builder().setId(mode + ":" + target.simpleName).setOnClick(
        ActionBuilders.LaunchAction.Builder().setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(target.name)
                .addKeyToExtraMapping(AssistantActivity.MODE, ActionBuilders.AndroidStringExtra.Builder().setValue(mode).build())
                .build()
        ).build()
    ).build()

    private fun button(size: Float) = LayoutElementBuilders.Image.Builder().setResourceId("button").setWidth(dp(size)).setHeight(dp(size)).build()

    private fun text(t: String, size: Float) = LayoutElementBuilders.Text.Builder().setText(t).setFontStyle(
        LayoutElementBuilders.FontStyle.Builder().setSize(sp(size)).setColor(argb(SOFT.toArgb())).build()
    ).build()

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        now(ResourceBuilders.Resources.Builder().setVersion(resVersion()).addIdToImageMapping("button", RingTile.png(RingTile.button(icon, DISC, Accent.color(this), BUTTON_PX))).build())

    /** The accent is in the version, so a new colour redraws the button instead of reusing the cached one. */
    private fun resVersion() = "assistant-2-" + Integer.toHexString(Accent.color(this).toArgb())

    private fun <T> now(v: T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { it.set(v); "assistant-tile" }

    companion object {
        private const val BUTTON_DP = 110f
        private const val SMALL_DP = 76f
        private const val BUTTON_PX = 240
        private val DISC = Color(0xFF1C1C1E)
        private val SOFT = Color(0xFFC9CBD3)
    }
}

class AssistantVoiceTile : AssistantTile(AssistantActivity.VOICE, Icons.Filled.Mic, "Hablar con")

class AssistantTextTile : AssistantTile(AssistantActivity.TEXT, Icons.Filled.Keyboard, "Escribir a")

class Assistant2VoiceTile : AssistantTile(AssistantActivity.VOICE, Icons.Filled.Mic, "Hablar con", Assistant.SECOND, Assistant2Activity::class.java)

class Assistant2TextTile : AssistantTile(AssistantActivity.TEXT, Icons.Filled.Keyboard, "Escribir a", Assistant.SECOND, Assistant2Activity::class.java)

// The second pair (slots 3 and 4, e.g. external AIs): its own tiles, apart from the first pair's
class Assistant3VoiceTile : AssistantTile(AssistantActivity.VOICE, Icons.Filled.Mic, "Hablar con", Assistant.THIRD, Assistant3Activity::class.java)

class Assistant3TextTile : AssistantTile(AssistantActivity.TEXT, Icons.Filled.Keyboard, "Escribir a", Assistant.THIRD, Assistant3Activity::class.java)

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
