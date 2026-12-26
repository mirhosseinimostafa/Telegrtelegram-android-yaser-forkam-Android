package org.telegram.messenger;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/**
 * Publishes completed Telegram downloads through MediaStore.
 *
 * Downloads are still staged as ordinary files while in progress. Once the
 * download is complete, callers can publish the staged file and persist the
 * returned content URI. The caller owns staging-file cleanup after every
 * File-based consumer has finished with it.
 */
public final class TelegramMediaStore {

    public static final int TYPE_IMAGE = 0;
    public static final int TYPE_VIDEO = 1;
    public static final int TYPE_AUDIO = 2;
    public static final int TYPE_DOCUMENT = 3;

    private TelegramMediaStore() {
    }

    /**
     * Copies a completed staging file into shared storage using MediaStore.
     * Returns null on unsupported Android versions or on any publication
     * failure. The source file is deliberately not deleted here.
     */
    public static Uri publish(File source, int type, String displayName, String mimeType) {
        if (source == null || !source.isFile() || !source.canRead()
                || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return null;
        }

        final ContentResolver resolver = ApplicationLoader.applicationContext.getContentResolver();
        final Uri collection;
        final String relativePath;
        switch (type) {
            case TYPE_IMAGE:
                collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relativePath = Environment.DIRECTORY_PICTURES + "/Telegram";
                break;
            case TYPE_VIDEO:
                collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relativePath = Environment.DIRECTORY_MOVIES + "/Telegram";
                break;
            case TYPE_AUDIO:
                collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relativePath = Environment.DIRECTORY_MUSIC + "/Telegram";
                break;
            case TYPE_DOCUMENT:
                collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relativePath = Environment.DIRECTORY_DOCUMENTS + "/Telegram";
                break;
            default:
                return null;
        }

        String name = displayName;
        if (name == null || name.trim().isEmpty()) {
            name = source.getName();
        }

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE,
                mimeType == null || mimeType.isEmpty() ? "application/octet-stream" : mimeType);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri item = null;
        try {
            item = resolver.insert(collection, values);
            if (item == null) {
                return null;
            }

            try (FileInputStream input = new FileInputStream(source);
                 OutputStream output = resolver.openOutputStream(item, "w")) {
                if (output == null) {
                    throw new IllegalStateException("MediaStore returned no output stream");
                }
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                }
                output.flush();
            }

            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(item, ready, null, null) != 1) {
                throw new IllegalStateException("Could not finalize MediaStore item");
            }
            return item;
        } catch (Throwable error) {
            FileLog.e(error);
            if (item != null) {
                try {
                    resolver.delete(item, null, null);
                } catch (Throwable cleanupError) {
                    FileLog.e(cleanupError);
                }
            }
            return null;
        }
    }
}
