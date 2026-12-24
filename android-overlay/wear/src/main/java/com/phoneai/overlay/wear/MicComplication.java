package com.phoneai.overlay.wear;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;

import androidx.wear.watchface.complications.data.ComplicationData;
import androidx.wear.watchface.complications.data.ComplicationType;
import androidx.wear.watchface.complications.data.MonochromaticImage;
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData;
import androidx.wear.watchface.complications.data.PlainComplicationText;
import androidx.wear.watchface.complications.data.ShortTextComplicationData;
import androidx.wear.watchface.complications.data.SmallImage;
import androidx.wear.watchface.complications.data.SmallImageComplicationData;
import androidx.wear.watchface.complications.data.SmallImageType;
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService;
import androidx.wear.watchface.complications.datasource.ComplicationRequest;

/** 錶面快捷鍵：顯示一個麥克風，一按就開腕語開始聽。內容不會變，所以不用定時更新。 */
public class MicComplication extends ComplicationDataSourceService {

    @Override
    public void onComplicationRequest(ComplicationRequest request, ComplicationRequestListener listener) {
        try {
            listener.onComplicationData(build(request.getComplicationType(), tap()));
        } catch (android.os.RemoteException ignored) {
        }
    }

    @Override
    public ComplicationData getPreviewData(ComplicationType type) {
        return build(type, null);
    }

    private PendingIntent tap() {
        Intent i = new Intent(this, AskActivity.class)
                .setAction(AskActivity.ACTION_LISTEN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private ComplicationData build(ComplicationType type, PendingIntent tap) {
        PlainComplicationText desc = new PlainComplicationText.Builder("問 Claude").build();
        MonochromaticImage mic = new MonochromaticImage.Builder(Icon.createWithResource(this, R.drawable.ic_mic)).build();
        if (type == ComplicationType.SMALL_IMAGE) {
            SmallImage img = new SmallImage.Builder(Icon.createWithResource(this, R.drawable.ic_vertex), SmallImageType.ICON).build();
            return new SmallImageComplicationData.Builder(img, desc).setTapAction(tap).build();
        }
        if (type == ComplicationType.MONOCHROMATIC_IMAGE) {
            return new MonochromaticImageComplicationData.Builder(mic, desc).setTapAction(tap).build();
        }
        return new ShortTextComplicationData.Builder(new PlainComplicationText.Builder("問").build(), desc)
                .setMonochromaticImage(mic)
                .setTapAction(tap)
                .build();
    }
}
