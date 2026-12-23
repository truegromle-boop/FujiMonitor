package com.fujimonitor.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.MediaStore.Images.Media;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Worker-only. A receipt is issued only after reading the finished copy back. */
final class GalleryCopy {
    private static final Pattern JPEG = Pattern.compile("[A-Za-z0-9_-]{1,64}\\.[Jj][Pp][Ee]?[Gg]");
    private static final String DIR = Environment.DIRECTORY_PICTURES + "/FujiMonitor/";
    private final Uri uri;
    private final String name;
    private final long size;
    private final byte[] digest;

    private GalleryCopy(Uri uri, String name, long size, byte[] digest) {
        this.uri = uri;
        this.name = name;
        this.size = size;
        this.digest = digest;
    }

    static long jpegBytes(String[] info) {
        if (info == null || info.length != 6 || info[0] == null || !JPEG.matcher(info[0]).matches()
                || !Integer.toString(0x3801).equals(info[2])) return 0;
        try {
            long bytes = Long.parseLong(info[1]);
            return bytes > 4 && bytes <= 64L * 1024 * 1024 ? bytes : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static final class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    static void checkObject(int handle, String[] expected) throws Failure {
        if (jpegBytes(expected) == 0 || !Arrays.equals(expected, Native.galleryInfo(handle))) {
            throw new Failure("Файл на камере изменился или недоступен. Обновите список.");
        }
    }

    static GalleryCopy save(Context context, int handle, String[] info, BooleanSupplier cancelled)
            throws IOException {
        checkObject(handle, info);
        long size = jpegBytes(info);
        ContentResolver resolver = context.getContentResolver();
        File local = null;
        Uri uri = null;
        boolean complete = false;
        // Avoid overwrites, provider-generated suffixes and collisions with past imports.
        String name = info[0].substring(0, info[0].lastIndexOf('.')) + "_"
                + UUID.randomUUID().toString().substring(0, 8) + ".jpg";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(Media.DISPLAY_NAME, name);
                values.put(Media.MIME_TYPE, "image/jpeg");
                values.put(Media.RELATIVE_PATH, DIR);
                values.put(Media.IS_PENDING, 1);
                uri = resolver.insert(Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
                if (uri == null) throw new IOException("insert");
            } else {
                File pictures = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
                if (pictures == null) throw new IOException("storage");
                File dir = new File(pictures, "FujiMonitor");
                if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("directory");
                File target = new File(dir, name);
                if (!target.createNewFile()) throw new IOException("collision");
                local = target;
                uri = Uri.fromFile(local);
            }
            try (ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, "rw")) {
                if (fd == null || cancelled.getAsBoolean()) throw new IOException("closed");
                int rc = Native.galleryDownload(handle, fd.getFd(), size, info);
                if (rc != 0) throw new Failure("Ошибка загрузки JPEG (код " + rc + ").");
                fd.getFileDescriptor().sync();
            }
            if (cancelled.getAsBoolean()) throw new IOException("closed");
            GalleryCopy copy = new GalleryCopy(uri, name, size, hash(resolver, uri, size));
            copy.decodeSample(resolver);
            if (cancelled.getAsBoolean()) throw new IOException("closed");
            checkObject(handle, info);
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues ready = new ContentValues();
                ready.put(Media.IS_PENDING, 0);
                if (cancelled.getAsBoolean()) throw new IOException("closed");
                if (resolver.update(uri, ready, null, null) != 1) throw new IOException("publish");
                // Publication transfers ownership to the user. Verification failure
                // must revoke the receipt, never remove the published picture.
                complete = true;
                try {
                    copy.verify(resolver);
                } catch (IOException | RuntimeException failure) {
                    throw new Failure("JPEG опубликован, но проверить копию не удалось. Удаление недоступно.");
                }
            }
            complete = true;
            return copy;
        } finally {
            if (!complete && uri != null) {
                try {
                    // An update can commit and still throw (e.g. lost provider reply).
                    // Delete conditionally at the provider, not after a racy query.
                    boolean removed = local != null ? local.delete() : Build.VERSION.SDK_INT >= 29
                            && resolver.delete(uri, Media.IS_PENDING + " = 1", null) == 1;
                    if (!removed) Native.nativeLog("gallery: incomplete copy cleanup not confirmed");
                } catch (RuntimeException e) {
                    Native.nativeLog("gallery: incomplete copy cleanup failed");
                }
            }
        }
    }

    String location() {
        return (Build.VERSION.SDK_INT >= 29 ? DIR : "Папка приложения: " + DIR) + name;
    }

    // Never authorize camera deletion based on an app-specific (uninstallable) copy.
    void verify(ContentResolver resolver) throws IOException {
        if (Build.VERSION.SDK_INT < 29 || !"content".equals(uri.getScheme())) throw new IOException("private");
        checkPublished(resolver);
        if (!MessageDigest.isEqual(digest, hash(resolver, uri, size))) {
            throw new Failure("Содержимое копии изменилось.");
        }
        // The descriptor may still be readable after a move to trash or unlink.
        checkPublished(resolver);
    }

    @android.annotation.TargetApi(29)
    private void checkPublished(ContentResolver resolver) throws IOException {
        String[] columns = {Media.DISPLAY_NAME, Media.SIZE, Media.MIME_TYPE, Media.IS_PENDING, Media.RELATIVE_PATH};
        if (Build.VERSION.SDK_INT >= 30) {
            columns = Arrays.copyOf(columns, 6);
            columns[5] = Media.IS_TRASHED;
        }
        try (Cursor row = resolver.query(uri, columns, null, null, null)) {
            if (row == null || !row.moveToFirst() || !name.equals(row.getString(0))
                    || row.getLong(1) != size || !"image/jpeg".equals(row.getString(2))
                    || row.isNull(3) || row.getInt(3) != 0 || !DIR.equals(row.getString(4))
                    || (Build.VERSION.SDK_INT >= 30 && (row.isNull(5) || row.getInt(5) != 0))) {
                throw new Failure("Копия не найдена в Pictures/FujiMonitor или изменена.");
            }
        }
    }

    private static byte[] hash(ContentResolver resolver, Uri uri, long size) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        long count = 0;
        int tail = 0;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("open");
            byte[] data = new byte[65536];
            for (int n; (n = in.read(data)) != -1;) {
                count += n;
                if (n == 0 || count > size) throw new Failure("Неверный размер копии.");
                sha.update(data, 0, n);
                for (int i = Math.max(0, n - 2); i < n; i++) tail = (tail << 8 | (data[i] & 255)) & 65535;
            }
        }
        if (count != size || tail != 0xffd9) throw new Failure("JPEG неполный или повреждён.");
        return sha.digest();
    }

    private void decodeSample(ContentResolver resolver) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("bounds");
            BitmapFactory.decodeStream(in, null, bounds);
        }
        int edge = Math.max(bounds.outWidth, bounds.outHeight);
        if (!"image/jpeg".equals(bounds.outMimeType) || bounds.outWidth <= 0 || bounds.outHeight <= 0
                || edge > 12000 || (long) bounds.outWidth * bounds.outHeight > 64000000L) {
            throw new Failure("Файл не распознан как JPEG камеры.");
        }
        Bitmap bitmap;
        if (Build.VERSION.SDK_INT >= 29) {
            bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, src) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetSampleSize(Math.max(1, (edge + 511) / 512));
                decoder.setOnPartialImageListener(error -> false);
            });
        } else {
            bounds.inJustDecodeBounds = false;
            bounds.inSampleSize = 1;
            while (edge / bounds.inSampleSize > 512) bounds.inSampleSize *= 2;
            try (InputStream in = resolver.openInputStream(uri)) {
                bitmap = BitmapFactory.decodeStream(in, null, bounds);
            }
        }
        if (bitmap == null) throw new Failure("Не удалось прочитать JPEG.");
        bitmap.recycle();
    }
}
