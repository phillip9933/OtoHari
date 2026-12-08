package app.droppedneedle.mobile;

import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.content.res.Resources;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;
import com.getcapacitor.JSObject;
import android.os.Build;
import android.os.LocaleList;
import android.view.Window;
import android.webkit.WebView;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "DNAppearance")
public class DNAppearancePlugin extends Plugin {
    private Integer background;

    private static boolean supportedLanguage(String language) {
        return switch (language) {
            case "en", "ja", "fr", "es", "de", "it" -> true;
            default -> false;
        };
    }

    private static String preferredLanguage(LocaleList locales) {
        for (int i = 0; i < locales.size(); i++) {
            String language = locales.get(i).getLanguage();
            if (supportedLanguage(language)) return language;
        }
        return "en";
    }

    private JSObject language() {
        LocaleListCompat configured = AppCompatDelegate.getApplicationLocales();
        String requested = configured.isEmpty() ? "system" : configured.get(0).getLanguage();
        boolean supported = supportedLanguage(requested);
        JSObject result = new JSObject();
        result.put("choice", supported ? requested : "system");
        result.put("effective", supported ? requested
                : preferredLanguage(Resources.getSystem().getConfiguration().getLocales()));
        return result;
    }

    @PluginMethod
    public void getWebViewInfo(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            JSObject result = new JSObject();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PackageInfo provider = WebView.getCurrentWebViewPackage();
                if (provider != null) {
                    result.put("packageName", provider.packageName);
                    result.put("versionName", provider.versionName);
                }
            }
            call.resolve(result);
        });
    }

    @PluginMethod
    public void getLanguage(PluginCall call) {
        getActivity().runOnUiThread(() -> call.resolve(language()));
    }

    @PluginMethod
    public void setLanguage(PluginCall call) {
        String choice = call.getString("choice", "");
        if (!"system".equals(choice) && !supportedLanguage(choice)) {
            call.reject("Unknown app language.");
            return;
        }
        getActivity().runOnUiThread(() -> {
            LocaleListCompat locales = "system".equals(choice)
                    ? LocaleListCompat.getEmptyLocaleList() : LocaleListCompat.forLanguageTags(choice);
            AppCompatDelegate.setApplicationLocales(locales);
            call.resolve(language());
        });
    }

    @PluginMethod
    public void setBackground(PluginCall call) {
        String hex = call.getString("color");
        if (hex == null || !hex.matches("#[a-fA-F0-9]{6}")) {
            call.reject("Expected a six-digit background color.");
            return;
        }
        int color = Color.parseColor(hex);
        getActivity().runOnUiThread(() -> {
            background = color;
            applyBackground();
            call.resolve();
        });
    }
    @Override
    protected void handleOnConfigurationChanged(Configuration config) {
        super.handleOnConfigurationChanged(config);
        getBridge().triggerWindowJSEvent("dn-language-change");
        // Core SystemBars reapplies its colors synchronously on rotation and UI-mode changes.
        getActivity().getWindow().getDecorView().post(this::applyBackground);
    }

    private void applyBackground() {
        if (background == null) return;
        Window window = getActivity().getWindow();
        // On older WebViews, Capacitor applies system insets to decor outside the HTML.
        window.getDecorView().setBackgroundColor(background);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.setStatusBarColor(background);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) window.setNavigationBarColor(background);
        }
    }

}
