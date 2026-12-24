package com.phoneai.overlay.wear;

import static androidx.wear.protolayout.ColorBuilders.argb;
import static androidx.wear.protolayout.DimensionBuilders.dp;
import static androidx.wear.protolayout.DimensionBuilders.expand;
import static androidx.wear.protolayout.DimensionBuilders.sp;

import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

/** 磚塊：中間一顆橘色麥克風，一按就開腕語開始聽。 */
public class MicTile extends TileService {
    private static final String RES_VERSION = "1";
    private static final String MIC = "mic";

    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest req) {
        ModifiersBuilders.Clickable click = new ModifiersBuilders.Clickable.Builder()
                .setId("listen")
                .setOnClick(new ActionBuilders.LaunchAction.Builder()
                        .setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                                .setPackageName(getPackageName())
                                .setClassName(AskActivity.class.getName())
                                .addKeyToExtraMapping(AskActivity.EXTRA_LISTEN,
                                        new ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build())
                                .build())
                        .build())
                .build();

        LayoutElementBuilders.Box button = new LayoutElementBuilders.Box.Builder()
                .setWidth(dp(80))
                .setHeight(dp(80))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setClickable(click)
                        .setBackground(new ModifiersBuilders.Background.Builder()
                                .setColor(argb(0xFFD97757))
                                .setCorner(new ModifiersBuilders.Corner.Builder().setRadius(dp(40)).build())
                                .build())
                        .build())
                .addContent(new LayoutElementBuilders.Image.Builder()
                        .setResourceId(MIC)
                        .setWidth(dp(40))
                        .setHeight(dp(40))
                        .build())
                .build();

        LayoutElementBuilders.Column col = new LayoutElementBuilders.Column.Builder()
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .addContent(button)
                .addContent(new LayoutElementBuilders.Spacer.Builder().setHeight(dp(10)).build())
                .addContent(new LayoutElementBuilders.Text.Builder()
                        .setText("問 Claude")
                        .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                .setColor(argb(0xFFFFFFFF))
                                .setSize(sp(16))
                                .build())
                        .build())
                .build();

        LayoutElementBuilders.Box root = new LayoutElementBuilders.Box.Builder()
                .setWidth(expand())
                .setHeight(expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(col)
                .build();

        return Futures.immediateFuture(new TileBuilders.Tile.Builder()
                .setResourcesVersion(RES_VERSION)
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
                .build());
    }

    @Override
    protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(RequestBuilders.ResourcesRequest req) {
        return Futures.immediateFuture(new ResourceBuilders.Resources.Builder()
                .setVersion(RES_VERSION)
                .addIdToImageMapping(MIC, new ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(new ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_mic)
                                .build())
                        .build())
                .build());
    }
}
