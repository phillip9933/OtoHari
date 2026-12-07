package app.droppedneedle.mobile;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;

final class YearShareImage {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_FILES = 8;

    private YearShareImage() {}

    private static File directory(Context context) {
        return new File(context.getCacheDir(), "capacitorassets/year-recap");
    }

    static void prune(Context context) {
        File[] files = directory(context).listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        long oldest = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1);
        for (int i = 0; i < files.length; i++) {
            if (i >= MAX_FILES - 1 || files[i].lastModified() < oldest) files[i].delete();
        }
    }

    static Intent prepare(Context context, int year, String png) throws IOException {
        if (year < 1 || year > 9999) throw new IOException("Invalid recap year.");
        return prepare(context, "OtoHari-" + year, 1920, png);
    }

    static Intent layout(Context context, String png) throws IOException {
        return prepare(context, "OtoHari-layout", 1080, png);
    }

    private static Intent prepare(Context context, String name, int height, String png) throws IOException {
        if (png == null || png.length() > 4 * ((MAX_BYTES + 2) / 3)) {
            throw new IOException("Invalid recap image.");
        }
        byte[] bytes = Base64.decode(png, Base64.NO_WRAP);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        if (bytes.length > MAX_BYTES) throw new IOException("Recap image is too large.");
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (!"image/png".equals(options.outMimeType) || options.outWidth != 1080 || options.outHeight != height) {
            throw new IOException("Invalid recap image.");
        }

        File dir = directory(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("No recap cache.");
        prune(context);
        String[] entries = dir.list();
        if (entries == null || entries.length >= MAX_FILES) throw new IOException("Recap cache is full.");
        File file = File.createTempFile(name + "-", ".png", dir);
        try {
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(bytes);
            }
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file, name + ".png");
            Intent send = new Intent(Intent.ACTION_SEND).setType("image/png");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.setClipData(ClipData.newRawUri(name, uri));
            return send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (IOException | RuntimeException failure) {
            file.delete();
            throw failure;
        }
    }
}
