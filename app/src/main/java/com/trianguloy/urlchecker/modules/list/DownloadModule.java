package com.trianguloy.urlchecker.modules.list;

import static com.trianguloy.urlchecker.utilities.methods.AndroidUtils.MARKER;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.text.format.Formatter;
import android.text.method.LinkMovementMethod;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.trianguloy.urlchecker.R;
import com.trianguloy.urlchecker.activities.ModulesActivity;
import com.trianguloy.urlchecker.dialogs.MainDialog;
import com.trianguloy.urlchecker.modules.AModuleConfig;
import com.trianguloy.urlchecker.modules.AModuleData;
import com.trianguloy.urlchecker.modules.AModuleDialog;
import com.trianguloy.urlchecker.modules.AutomationRules;
import com.trianguloy.urlchecker.modules.DescriptionConfig;
import com.trianguloy.urlchecker.modules.companions.DownloadUtility;
import com.trianguloy.urlchecker.url.UrlData;
import com.trianguloy.urlchecker.utilities.methods.AndroidUtils;

import java.util.List;

/**
 * This module downloads the file the url points to, after checking its details (name, type, size).
 * The download itself is performed by the system.
 */
public class DownloadModule extends AModuleData {

    /** Older versions require the storage permission to save files in the downloads folder. */
    static final boolean SUPPORTED = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;

    @Override
    public String getId() {
        return "download";
    }

    @Override
    public int getName() {
        return R.string.mDownload_name;
    }

    @Override
    public boolean isEnabledByDefault() {
        return SUPPORTED;
    }

    @Override
    public AModuleDialog getDialog(MainDialog cntx) {
        return new DownloadDialog(cntx);
    }

    @Override
    public AModuleConfig getConfig(ModulesActivity cntx) {
        return new DescriptionConfig(R.string.mDownload_desc) {
            @Override
            public int cannotEnableErrorId() {
                return SUPPORTED ? -1 : R.string.mDownload_unsupported;
            }
        };
    }

    @Override
    public List<AutomationRules.Automation<AModuleDialog>> getAutomations() {
        return (List<AutomationRules.Automation<AModuleDialog>>) (List<?>) DownloadDialog.AUTOMATIONS;
    }
}

class DownloadDialog extends AModuleDialog {

    static final List<AutomationRules.Automation<DownloadDialog>> AUTOMATIONS = List.of(
            new AutomationRules.Automation<>("checkFile", R.string.auto_checkFile, dialog ->
                    dialog.check(false)),
            new AutomationRules.Automation<>("download", R.string.auto_download, dialog ->
                    dialog.check(true))
    );

    private Button check;
    private TextView info;
    private TextView redirect;
    private View save;
    private EditText name;

    private Thread thread = null;

    public DownloadDialog(MainDialog dialog) {
        super(dialog);
    }

    @Override
    public int getLayoutId() {
        return R.layout.dialog_download;
    }

    @Override
    public void onInitialize(View views) {
        check = views.findViewById(R.id.button);
        check.setText(R.string.mDownload_check);
        check.setOnClickListener(v -> check(false));
        info = views.findViewById(R.id.text);

        redirect = views.findViewById(R.id.redirect);
        redirect.setMovementMethod(LinkMovementMethod.getInstance());

        save = views.findViewById(R.id.save);
        name = views.findViewById(R.id.name);
        views.findViewById(R.id.download).setOnClickListener(v -> download());
    }

    @Override
    public void onPrepareUrl(UrlData urlData) {
        // cancel previous check if pending
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    @Override
    public void onDisplayUrl(UrlData urlData) {
        // reset all
        clear();
        check.setEnabled(DownloadModule.SUPPORTED);
        // the module can't be enabled in this case, but its setting may come from a backup of a different device
        if (!DownloadModule.SUPPORTED) setInfo(getActivity().getString(R.string.mDownload_unsupported), null);
    }

    // ------------------- check -------------------

    /** Starts checking the file. If [download], it will be downloaded afterwards */
    private void check(boolean download) {
        if (!DownloadModule.SUPPORTED) return;

        // cancel previous
        onPrepareUrl(null);

        clear();
        check.setEnabled(false);
        setInfo(getActivity().getString(R.string.mDownload_checking), null);

        // check in background
        var url = getUrl();
        thread = new Thread(() -> _check(url, download));
        thread.start();
    }

    /** Checks the file, in background */
    private void _check(String url, boolean download) {
        try {
            var details = DownloadUtility.getDetails(url);
            runIfNotCancelled(() -> {
                showDetails(url, details);
                if (download && details.isOk()) download();
            });
        } catch (Exception e) {
            // the exception depends on the url and the server, don't consider it an app error
            runIfNotCancelled(() -> setInfo(getActivity().getString(R.string.mDownload_error, e.getMessage()), R.color.bad));
        }
    }

    /** Runs something from the background thread in the ui one, unless the check was cancelled */
    private void runIfNotCancelled(Runnable runnable) {
        var current = Thread.currentThread();
        getActivity().runOnUiThread(() -> {
            if (thread != current) return;
            check.setEnabled(true);
            runnable.run();
        });
    }

    // ------------------- display -------------------

    /** Hides everything from the previous check */
    private void clear() {
        setInfo(null, null);
        AndroidUtils.setHideableText(redirect, null);
        save.setVisibility(View.GONE);
    }

    /** Sets the text next to the button, with an optional background color */
    private void setInfo(String text, Integer color) {
        info.setText(text);
        if (color == null) AndroidUtils.clearRoundedColor(info);
        else AndroidUtils.setRoundedColor(color, info);
    }

    /** Shows the details of the file, and allows to download it */
    private void showDetails(String url, DownloadUtility.Details details) {
        // redirection
        if (!details.url().equals(url)) {
            AndroidUtils.setHideableText(redirect, AndroidUtils.underlineUrl(
                    getActivity().getString(R.string.mDownload_redirected, MARKER), details.url(), this::setUrl
            ));
        }

        // error page, there is no file
        if (!details.isOk()) {
            setInfo(getActivity().getString(R.string.mDownload_code, details.code()), R.color.bad);
            return;
        }

        // details
        var type = details.type().isEmpty() ? getActivity().getString(R.string.mDownload_unknownType) : details.type();
        var size = details.size() < 0 ? getActivity().getString(R.string.mDownload_unknownSize) : Formatter.formatFileSize(getActivity(), details.size());
        if (details.isWebPage()) setInfo(getActivity().getString(R.string.mDownload_webPage, type, size), R.color.warning);
        else setInfo(getActivity().getString(R.string.mDownload_details, type, size), null);

        // name
        name.setText(getDefaultName(details));
        save.setVisibility(View.VISIBLE);
    }

    /** Returns the initial name of the file: the one from the server as is, or from the url (adding the extension if missing) */
    private static String getDefaultName(DownloadUtility.Details details) {
        if (!details.headerName().isEmpty()) return details.headerName();

        var name = details.urlName().isEmpty() ? "download" : details.urlName();
        // this type means 'unknown'
        if (DownloadUtility.hasExtension(name) || details.type().equals("application/octet-stream")) return name;

        var extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(details.type());
        return extension == null ? name : name + "." + extension;
    }

    // ------------------- download -------------------

    /** Asks the system to download the current url, with the name the user set */
    private void download() {
        var fileName = DownloadUtility.cleanName(name.getText().toString());
        if (fileName.isEmpty()) {
            Toast.makeText(getActivity(), R.string.mDownload_noName, Toast.LENGTH_SHORT).show();
            return;
        }
        // show the real one, in case it had something invalid
        name.setText(fileName);

        try {
            // only lowercase schemes are supported
            var request = new DownloadManager.Request(Uri.parse(getUrl()).normalizeScheme())
                    .setTitle(fileName)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    // the path must be encoded, otherwise it is decoded and can point to a different folder.
                    // If the file exists the system adds a suffix
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, Uri.encode(fileName));
            // the same as the check, some servers return a different file otherwise
            var userAgent = System.getProperty("http.agent");
            if (userAgent != null) request.addRequestHeader("User-Agent", userAgent);

            ((DownloadManager) getActivity().getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(request);
            Toast.makeText(getActivity(), getActivity().getString(R.string.mDownload_started, fileName), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            // for example if the user disabled the system download manager
            AndroidUtils.assertError("Unable to start the download", e);
            Toast.makeText(getActivity(), R.string.mDownload_cantStart, Toast.LENGTH_LONG).show();
        }
    }
}
