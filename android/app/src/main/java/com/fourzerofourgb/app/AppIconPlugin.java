package com.fourzerofourgb.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Switches the launcher icon by enabling one of the manifest's activity-aliases (.Icon*). */
@CapacitorPlugin(name = "AppIcon")
public class AppIconPlugin extends Plugin {

    static final String[] ICONS = { "portal", "frames", "glitch", "orb" };
    private static final String[] ALIASES = { "IconPortal", "IconFrames", "IconGlitch", "IconOrb" };
    /** The alias the manifest enables. */
    private static final int DEFAULT_INDEX = 0;

    @PluginMethod
    public void get(PluginCall call) {
        call.resolve(result(ICONS[currentIndex(getContext())]));
    }

    @PluginMethod
    public void set(PluginCall call) {
        String icon = call.getString("icon", "");
        int index = indexOf(icon);
        if (index < 0) {
            call.reject("Unknown icon: " + icon);
            return;
        }
        Context context = getContext();
        if (index != currentIndex(context)) {
            PackageManager pm = context.getPackageManager();
            // The new entry first, so the launcher never has none.
            pm.setComponentEnabledSetting(component(context, index), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
            for (int i = 0; i < ALIASES.length; i++) {
                if (i != index) {
                    pm.setComponentEnabledSetting(component(context, i), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
                }
            }
        }
        call.resolve(result(ICONS[index]));
    }

    private static JSObject result(String icon) {
        JSObject ret = new JSObject();
        ret.put("icon", icon);
        return ret;
    }

    private static int indexOf(String icon) {
        for (int i = 0; i < ICONS.length; i++) {
            if (ICONS[i].equals(icon)) {
                return i;
            }
        }
        return -1;
    }

    private static ComponentName component(Context context, int index) {
        return new ComponentName(context.getPackageName(), MainActivity.class.getPackage().getName() + "." + ALIASES[index]);
    }

    /** The enabled alias; one left at its manifest default counts as the manifest says. */
    private static int currentIndex(Context context) {
        PackageManager pm = context.getPackageManager();
        for (int i = 0; i < ALIASES.length; i++) {
            int state = pm.getComponentEnabledSetting(component(context, i));
            boolean enabled = state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                || (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && i == DEFAULT_INDEX);
            if (enabled) {
                return i;
            }
        }
        return DEFAULT_INDEX;
    }
}
