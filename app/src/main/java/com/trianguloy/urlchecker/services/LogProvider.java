package com.trianguloy.urlchecker.services;

import static java.nio.charset.StandardCharsets.UTF_8;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import com.trianguloy.urlchecker.modules.list.LogModule;
import com.trianguloy.urlchecker.utilities.methods.AndroidUtils;
import com.trianguloy.urlchecker.utilities.methods.StreamUtils;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * Allows to edit the log with an external text editor, using a temporary file.
 * The editor only gets access to that file, and when it saves it the log is updated.
 */
public class LogProvider extends ContentProvider {

    private static final String MIME = "text/plain";
    private static final String NAME = "URLCheck log.txt";

    /** The file that the external app edits */
    private static File getFile(Context cntx) {
        return new File(cntx.getCacheDir(), "log.txt");
    }

    /** The content of the file before the edition, to detect changes */
    private static File getOriginal(Context cntx) {
        return new File(cntx.getCacheDir(), "log.original.txt");
    }

    // ------------------- public -------------------

    /** Opens the log in an external editor. Returns false if not possible. */
    public static boolean edit(Context cntx) {
        try {
            var log = LogModule.LOG_DATA(cntx).get();
            write(getFile(cntx), log);
            write(getOriginal(cntx), log);
        } catch (IOException e) {
            AndroidUtils.assertError("Unable to create the temporary log", e);
            return false;
        }

        // some editors only declare the view action
        for (var action : List.of(Intent.ACTION_EDIT, Intent.ACTION_VIEW)) {
            try {
                cntx.startActivity(new Intent(action)
                        .setDataAndType(Uri.parse("content://" + cntx.getPackageName() + ".log/log.txt"), MIME)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
                return true;
            } catch (Exception ignored) {
                // no app, or it can't be opened
            }
        }
        discard(cntx);
        return false;
    }

    /** Updates the log with the changes from the external editor, if any */
    public static void sync(Context cntx) {
        if (!getFile(cntx).exists() || !getOriginal(cntx).exists()) return;
        try {
            var original = read(getOriginal(cntx));
            var edited = read(getFile(cntx));
            if (edited.equals(original)) return;

            var log = LogModule.LOG_DATA(cntx);
            log.set(merge(original, edited, log.get()));
            // the editor may still be open, and save again
            write(getOriginal(cntx), edited);
        } catch (IOException e) {
            AndroidUtils.assertError("Unable to read the temporary log", e);
        }
    }

    /** Deletes the temporary files. Further changes from the external editor will fail. */
    public static void discard(Context cntx) {
        getFile(cntx).delete();
        getOriginal(cntx).delete();
    }

    // ------------------- content -------------------

    /** Returns [edited] plus the lines that were added to [current] since it was [original] */
    static String merge(String original, String edited, String current) {
        // with a line break at the end, to compare full lines
        original += "\n";
        current = normalize(current) + "\n";

        // the first lines may have been removed (due to the limit), so find which part of the original is still there
        var start = 0;
        while (start < original.length() && !current.regionMatches(0, original, start, original.length() - start)) {
            start = original.indexOf('\n', start) + 1;
        }

        // the rest is new (everything if there is nothing in common)
        var added = trim(current.substring(original.length() - start));
        return edited.isEmpty() || added.isEmpty() ? edited + added : edited + "\n" + added;
    }

    private static String read(File file) throws IOException {
        // the stream is closed by the function
        return trim(StreamUtils.inputStream2String(new FileInputStream(file)));
    }

    private static void write(File file, String content) throws IOException {
        try (var out = new FileOutputStream(file)) {
            out.write(content.getBytes(UTF_8));
        }
    }

    /** Converts to the same format as [read] */
    private static String normalize(String text) {
        try {
            return trim(StreamUtils.inputStream2String(new ByteArrayInputStream(text.getBytes(UTF_8))));
        } catch (IOException e) {
            return text;
        }
    }

    /** Removes things that editors usually add: a BOM mark and empty lines at the end */
    private static String trim(String text) {
        var start = text.startsWith("\uFEFF") ? 1 : 0;
        var end = text.length();
        while (end > start && text.charAt(end - 1) == '\n') end--;
        return text.substring(start, end);
    }

    // ------------------- provider -------------------

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        // the uri is ignored, there is only one file
        var cntx = getContext();
        if (!getFile(cntx).exists() || !getOriginal(cntx).exists()) throw new FileNotFoundException("The log is no longer being edited");

        if (mode.equals("r")) return ParcelFileDescriptor.open(getFile(cntx), ParcelFileDescriptor.MODE_READ_ONLY);

        // ParcelFileDescriptor.parseMode doesn't truncate with 'w' on newer Androids, which leaves old content at the end
        var flags = switch (mode) {
            case "w", "wt" -> ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_TRUNCATE;
            case "wa" -> ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_APPEND;
            case "rw" -> ParcelFileDescriptor.MODE_READ_WRITE;
            case "rwt" -> ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_TRUNCATE;
            default -> throw new FileNotFoundException("Invalid mode: " + mode);
        };
        try {
            return ParcelFileDescriptor.open(getFile(cntx), flags, new Handler(Looper.getMainLooper()), e -> {
                // on error the content may be incomplete. If it was correct it will be updated later, when the log is opened
                if (e == null) sync(cntx);
            });
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        // name and size, for the editor
        var columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        var cursor = new MatrixCursor(columns, 1);
        var row = cursor.newRow();
        for (var column : columns) {
            row.add(OpenableColumns.DISPLAY_NAME.equals(column) ? NAME
                    : OpenableColumns.SIZE.equals(column) ? getFile(getContext()).length()
                    : null);
        }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return MIME;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
