package app.droppedneedle.mobile;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Base64;
import androidx.core.content.IntentCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class YearShareImageTest {
    @Test public void sharesOnlyTheSelectedPngWithAReadOnlyGrant() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Bitmap image = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        try {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, png));
        } finally {
            image.recycle();
        }
        Intent send = YearShareImage.prepare(app, 2026, Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP));
        Uri uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri.class);
        assertNotNull(uri);
        assertEquals(Intent.ACTION_SEND, send.getAction());
        assertEquals("image/png", send.getType());
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.getFlags());
        assertEquals(app.getPackageName() + ".fileprovider", uri.getAuthority());
        assertEquals(uri, send.getClipData().getItemAt(0).getUri());
        try (InputStream input = app.getContentResolver().openInputStream(uri)) {
            assertNotNull(input);
            byte[] buffer = new byte[4096];
            int count;
            ByteArrayOutputStream read = new ByteArrayOutputStream();
            while ((count = input.read(buffer)) != -1) read.write(buffer, 0, count);
            assertArrayEquals(png.toByteArray(), read.toByteArray());
        } finally {
            app.getContentResolver().delete(uri, null, null);
        }
        assertThrows(IOException.class, () -> YearShareImage.prepare(app, 2026, "AAAA"));
        assertThrows(IOException.class, () -> YearShareImage.prepare(app, 0, "AAAA"));
    }
}
