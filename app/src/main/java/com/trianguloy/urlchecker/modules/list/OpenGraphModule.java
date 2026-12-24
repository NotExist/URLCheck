package com.trianguloy.urlchecker.modules.list;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.trianguloy.urlchecker.R;
import com.trianguloy.urlchecker.activities.ModulesActivity;
import com.trianguloy.urlchecker.dialogs.MainDialog;
import com.trianguloy.urlchecker.modules.AModuleConfig;
import com.trianguloy.urlchecker.modules.AModuleData;
import com.trianguloy.urlchecker.modules.AModuleDialog;
import com.trianguloy.urlchecker.modules.AutomationRules;
import com.trianguloy.urlchecker.modules.companions.OpenGraphUtility;
import com.trianguloy.urlchecker.url.UrlData;
import com.trianguloy.urlchecker.utilities.generics.GenericPref.BoolPref;
import com.trianguloy.urlchecker.utilities.methods.AndroidUtils;
import com.trianguloy.urlchecker.utilities.methods.Inflater;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * This module shows the metadata that a page provides when shared (title, description, image...)
 * All of it can be copied, and the links can replace the current url.
 */
public class OpenGraphModule extends AModuleData {

    public static BoolPref IMAGE_PREF(Context cntx) {
        return new BoolPref("openGraph_image", true, cntx);
    }

    @Override
    public String getId() {
        return "openGraph";
    }

    @Override
    public int getName() {
        return R.string.mOg_name;
    }

    @Override
    public AModuleDialog getDialog(MainDialog cntx) {
        return new OpenGraphDialog(cntx);
    }

    @Override
    public AModuleConfig getConfig(ModulesActivity cntx) {
        return new OpenGraphConfig(cntx);
    }

    @Override
    public List<AutomationRules.Automation<AModuleDialog>> getAutomations() {
        return (List<AutomationRules.Automation<AModuleDialog>>) (List<?>) OpenGraphDialog.AUTOMATIONS;
    }
}

class OpenGraphConfig extends AModuleConfig {

    public OpenGraphConfig(ModulesActivity cntx) {
        super(cntx);
    }

    @Override
    public int getLayoutId() {
        return R.layout.config_opengraph;
    }

    @Override
    public void onInitialize(View views) {
        OpenGraphModule.IMAGE_PREF(getActivity()).attachToSwitch(views.findViewById(R.id.image));
    }
}

class OpenGraphDialog extends AModuleDialog {
    /** Set on urls that were replaced automatically, to avoid infinite loops */
    private static final String REPLACED = "openGraph.replaced";

    private static final int MAX_IMAGE_SIZE = 1024;

    static final List<AutomationRules.Automation<OpenGraphDialog>> AUTOMATIONS = List.of(
            new AutomationRules.Automation<>("preview", R.string.auto_preview, dialog ->
                    dialog.preview(false)),
            new AutomationRules.Automation<>("previewReplace", R.string.auto_previewReplace, dialog -> {
                // if already replaced the preview is still valid, don't load it again
                if (dialog.getUrlData().getData(REPLACED) == null) dialog.preview(true);
            })
    );

    private Button button;
    private TextView info;
    private View content;
    private ImageView image;
    private TextView site;
    private TextView title;
    private TextView description;
    private LinearLayout links;
    private TextView tagsTitle;
    private LinearLayout tags;

    private final BoolPref imagePref;

    private Thread thread = null;

    public OpenGraphDialog(MainDialog dialog) {
        super(dialog);
        imagePref = OpenGraphModule.IMAGE_PREF(dialog);
    }

    @Override
    public int getLayoutId() {
        return R.layout.dialog_opengraph;
    }

    @Override
    public void onInitialize(View views) {
        button = views.findViewById(R.id.button);
        button.setText(R.string.mOg_preview);
        button.setOnClickListener(v -> preview(false));
        info = views.findViewById(R.id.text);

        content = views.findViewById(R.id.content);
        image = views.findViewById(R.id.image);
        site = views.findViewById(R.id.site);
        title = views.findViewById(R.id.title);
        description = views.findViewById(R.id.description);
        for (var view : List.of(site, title, description)) view.setOnLongClickListener(longTapToCopy);

        links = views.findViewById(R.id.links);
        tags = views.findViewById(R.id.tags);

        // Collapsible title that opens the tags, like the uri parts groups
        tagsTitle = views.findViewById(R.id.tagsTitle);
        AndroidUtils.toggleableListener(
                tagsTitle,
                v -> tags.setVisibility(tags.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE),
                v -> tagsTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(tags.getVisibility() == View.VISIBLE ? R.drawable.arrow_down : R.drawable.arrow_right, 0, 0, 0)
        );
    }

    @Override
    public void onPrepareUrl(UrlData urlData) {
        // cancel previous preview if pending
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    @Override
    public void onDisplayUrl(UrlData urlData) {
        // reset all
        button.setEnabled(true);
        setInfo(null, null);
        clearContent();
    }

    // ------------------- load -------------------

    /** Starts loading the preview. If [replace], the url will be replaced with the one from the page, when safe. */
    private void preview(boolean replace) {
        // cancel previous, it may still be loading the image
        onPrepareUrl(null);

        button.setEnabled(false);
        setInfo(getActivity().getString(R.string.mOg_loading), null);
        clearContent();

        // load in background
        var url = getUrl();
        thread = new Thread(() -> _preview(url, replace));
        thread.start();
    }

    /** Loads the preview, in background */
    private void _preview(String url, boolean replace) {
        OpenGraphUtility.Page page;
        try {
            page = OpenGraphUtility.getPage(url);
        } catch (Exception e) {
            // the exception depends on the url and the server, don't consider it an app error
            runIfNotCancelled(() -> {
                setInfo(getActivity().getString(R.string.mOg_error, e.getMessage()), R.color.bad);
                button.setEnabled(true);
            });
            return;
        }

        runIfNotCancelled(() -> {
            button.setEnabled(true);
            showPage(url, page);
            if (replace) replaceUrl(url, page);
        });

        // the image is loaded later, to show the rest as soon as possible
        var imageUrl = page.getUrl("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src");
        if (imageUrl == null || !imagePref.get() || Thread.currentThread().isInterrupted()) return;
        try {
            var bitmap = decodeImage(OpenGraphUtility.getImage(imageUrl));
            if (bitmap == null) return;
            runIfNotCancelled(() -> {
                image.setImageBitmap(bitmap);
                image.setVisibility(View.VISIBLE);
            });
        } catch (IOException e) {
            AndroidUtils.assertError("Unable to load the preview image", e);
        }
    }

    /** Runs something from the background thread in the ui one, unless a different preview was requested */
    private void runIfNotCancelled(Runnable runnable) {
        var current = Thread.currentThread();
        getActivity().runOnUiThread(() -> {
            if (thread == current) runnable.run();
        });
    }

    /** Decodes an image, reducing it if too big. Returns null if invalid. */
    private static Bitmap decodeImage(byte[] bytes) {
        var options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > MAX_IMAGE_SIZE) options.inSampleSize *= 2;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    /** Replaces the url with the one from the page, but only if it seems to be the same page */
    private void replaceUrl(String url, OpenGraphUtility.Page page) {
        var pageUrl = page.getUrl("og:url", "canonical");
        if (pageUrl == null || pageUrl.equals(url)
                || getUrlData().disableUpdates
                // error page
                || page.code() / 100 != 2
                // redirected, probably to a login page
                || !page.url().equals(url)
                // the page can set anything
                || !OpenGraphUtility.isSameHost(pageUrl, url)
        ) return;

        setUrl(new UrlData(pageUrl).dontTriggerOwn().putData(REPLACED, url));
    }

    // ------------------- display -------------------

    /** Sets the text next to the button, with an optional background color */
    private void setInfo(String text, Integer color) {
        info.setText(text);
        if (color == null) AndroidUtils.clearRoundedColor(info);
        else AndroidUtils.setRoundedColor(color, info);
    }

    /** Hides and removes everything from the page */
    private void clearContent() {
        content.setVisibility(View.GONE);
        image.setImageBitmap(null);
        image.setVisibility(View.GONE);
        links.removeAllViews();
        tags.removeAllViews();
    }

    /** Shows the loaded page */
    private void showPage(String url, OpenGraphUtility.Page page) {
        if (page.code() / 100 != 2) {
            setInfo(getActivity().getString(R.string.mOg_code, page.code()), R.color.warning);
        } else if (page.tags().isEmpty()) {
            setInfo(getActivity().getString(R.string.mOg_empty, page.contentType()), null);
        } else {
            setInfo(null, null);
        }

        // main content
        AndroidUtils.setHideableText(site, page.get("og:site_name"));
        AndroidUtils.setHideableText(title, page.get("og:title", "twitter:title", "title"));
        AndroidUtils.setHideableText(description, page.get("og:description", "twitter:description", "description"));

        // links of the page itself, if different
        var pageUrl = page.getUrl("og:url");
        var canonical = page.getUrl("canonical");
        if (!page.url().equals(url)) addLink(R.string.mOg_redirected, page.url(), url);
        if (pageUrl != null && !pageUrl.equals(url)) addLink(R.string.mOg_url, pageUrl, url);
        if (canonical != null && !canonical.equals(url) && !canonical.equals(pageUrl)) addLink(R.string.mOg_canonical, canonical, url);

        // everything
        for (var tag : page.tags()) {
            var isUrl = tag.value().matches("[a-zA-Z][a-zA-Z0-9+.-]*://\\S+");
            addRow(tags, tag.key(), tag.value(), isUrl ? () -> setUrl(tag.value()) : null);
        }
        tagsTitle.setText(getActivity().getString(R.string.mOg_tags, page.tags().size()));
        AndroidUtils.setAsClickable(tagsTitle);
        tagsTitle.setVisibility(page.tags().isEmpty() ? View.GONE : View.VISIBLE);

        content.setVisibility(View.VISIBLE);
    }

    /** Adds a link of the page itself. The preview is kept when clicked. Marked if the host is not the expected. */
    private void addLink(int name, String link, String url) {
        var view = addRow(links, getActivity().getString(name), link, () -> setUrl(new UrlData(link).dontTriggerOwn()));
        if (!OpenGraphUtility.isSameHost(link, url)) AndroidUtils.setRoundedColor(R.color.warning, view);
    }

    /** Adds a row. Long tap to copy, tap to run [onClick] (if not null). Returns the view with the value. */
    private TextView addRow(LinearLayout container, String key, String value, Runnable onClick) {
        var row = Inflater.inflate(R.layout.uri_part, container);
        row.findViewById(R.id.delete).setVisibility(View.GONE);
        row.<TextView>findViewById(R.id.key).setText(key);

        var valueView = row.<TextView>findViewById(R.id.value);
        valueView.setText(value);
        valueView.setOnLongClickListener(longTapToCopy);
        if (onClick != null) {
            AndroidUtils.setAsClickable(valueView);
            valueView.setOnClickListener(v -> onClick.run());
        }
        return valueView;
    }

    /** OnLongClickListener to copy a textview text to the clipboard */
    private final View.OnLongClickListener longTapToCopy = v -> {
        AndroidUtils.copyToClipboard(getActivity(), R.string.mOg_copy, Objects.toString(((TextView) v).getText(), ""));
        return true;
    };
}
