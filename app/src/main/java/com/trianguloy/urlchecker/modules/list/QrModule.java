package com.trianguloy.urlchecker.modules.list;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.trianguloy.urlchecker.R;
import com.trianguloy.urlchecker.activities.ModulesActivity;
import com.trianguloy.urlchecker.dialogs.MainDialog;
import com.trianguloy.urlchecker.modules.AModuleConfig;
import com.trianguloy.urlchecker.modules.AModuleData;
import com.trianguloy.urlchecker.modules.AModuleDialog;
import com.trianguloy.urlchecker.modules.DescriptionConfig;
import com.trianguloy.urlchecker.url.UrlData;
import com.trianguloy.urlchecker.utilities.methods.AndroidUtils;

import java.util.Arrays;

import io.nayuki.qrcodegen.DataTooLongException;
import io.nayuki.qrcodegen.QrCode;

/** This module shows the current url as a QR code. It is generated locally, without network requests. */
public class QrModule extends AModuleData {

    @Override
    public String getId() {
        return "qr";
    }

    @Override
    public int getName() {
        return R.string.mQr_name;
    }

    @Override
    public AModuleDialog getDialog(MainDialog cntx) {
        return new QrDialog(cntx);
    }

    @Override
    public AModuleConfig getConfig(ModulesActivity cntx) {
        return new DescriptionConfig(R.string.mQr_desc);
    }
}

class QrDialog extends AModuleDialog {

    /** Empty space around the code, in modules. The QR standard requires 4. */
    private static final int BORDER = 4;

    private View content;
    private ImageView image;
    private TextView error;

    public QrDialog(MainDialog dialog) {
        super(dialog);
    }

    @Override
    public int getLayoutId() {
        return R.layout.dialog_qr;
    }

    @Override
    public void onInitialize(View views) {
        content = views.findViewById(R.id.content);
        image = views.findViewById(R.id.image);
        error = views.findViewById(R.id.error);

        // Collapsible title that opens the code, like the uri parts groups
        var title = views.<TextView>findViewById(R.id.title);
        AndroidUtils.setAsClickable(title);
        AndroidUtils.toggleableListener(
                title,
                v -> {
                    content.setVisibility(content.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                    updateCode();
                },
                v -> title.setCompoundDrawablesRelativeWithIntrinsicBounds(content.getVisibility() == View.VISIBLE ? R.drawable.arrow_down : R.drawable.arrow_right, 0, 0, 0)
        );
    }

    @Override
    public void onDisplayUrl(UrlData urlData) {
        // nothing to encode
        setVisibility(!urlData.url.isEmpty());
        updateCode();
    }

    /** Generates the code of the current url, only if it is being shown */
    private void updateCode() {
        if (content.getVisibility() != View.VISIBLE || getUrl().isEmpty()) return;

        try {
            // low is just the minimum, a better correction level is used if it doesn't increase the size
            var qr = QrCode.encodeText(getUrl(), QrCode.Ecc.LOW);
            image.setImageBitmap(toBitmap(qr, image.getLayoutParams().width));
            image.setVisibility(View.VISIBLE);
            error.setVisibility(View.GONE);
        } catch (DataTooLongException e) {
            // too long for even the biggest QR code
            image.setImageBitmap(null);
            image.setVisibility(View.GONE);
            error.setVisibility(View.VISIBLE);
        }
    }

    /** Draws a QR code as big as possible inside [maxSize] pixels, but keeping all its modules with the same size */
    private static Bitmap toBitmap(QrCode qr, int maxSize) {
        // draw with 1 pixel = 1 module
        // colors are fixed (ignoring the theme), some scanners don't support inverted codes
        var size = qr.size + BORDER * 2;
        var pixels = new int[size * size];
        Arrays.fill(pixels, Color.WHITE);
        for (var y = 0; y < qr.size; y++) {
            for (var x = 0; x < qr.size; x++) {
                if (qr.getModule(x, y)) pixels[(y + BORDER) * size + x + BORDER] = Color.BLACK;
            }
        }
        var bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);

        // scale by an integer factor, without smoothing
        var scaled = size * Math.max(1, maxSize / size);
        return Bitmap.createScaledBitmap(bitmap, scaled, scaled, false);
    }
}
