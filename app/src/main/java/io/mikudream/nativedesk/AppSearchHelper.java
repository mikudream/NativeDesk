package io.mikudream.nativedesk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.icu.text.Transliterator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** Shared launcher app catalog & Chinese/pinyin/package search indexer. */
final class AppSearchHelper {
    static final class AppEntry {
        final ComponentName component;
        final String pkg;
        final String cls;
        final String label;
        final String searchBlob;
        final Drawable icon;

        AppEntry(ComponentName component, String label, String searchBlob, Drawable icon) {
            this.component = component;
            this.pkg = component.getPackageName();
            this.cls = component.getClassName();
            this.label = label;
            this.searchBlob = searchBlob;
            this.icon = icon;
        }
    }

    private AppSearchHelper() {}

    static List<AppEntry> loadLauncherApps(Context context) {
        Context app = context.getApplicationContext();
        PackageManager pm = app.getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ArrayList<ResolveInfo> ris = new ArrayList<>(pm.queryIntentActivities(q, 0));
        ris.sort(new ResolveInfo.DisplayNameComparator(pm));

        Transliterator hanLatin = null;
        try { hanLatin = Transliterator.getInstance("Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC"); }
        catch (Throwable ignored) { /* Label and package matching still work. */ }

        ArrayList<AppEntry> loaded = new ArrayList<>(ris.size());
        HashSet<ComponentName> seen = new HashSet<>();
        String selfPkg = app.getPackageName();
        for (ResolveInfo ri : ris) {
            if (Thread.currentThread().isInterrupted()) break;
            if (ri.activityInfo == null || !ri.activityInfo.exported) continue;
            String pkg = ri.activityInfo.packageName;
            if (selfPkg.equals(pkg)) continue;
            ComponentName cn = new ComponentName(pkg, ri.activityInfo.name);
            if (!seen.add(cn)) continue;
            String label;
            Drawable icon = null;
            try {
                label = String.valueOf(ri.loadLabel(pm));
                icon = ri.loadIcon(pm);
            } catch (RuntimeException changed) { continue; }
            loaded.add(new AppEntry(cn, label, buildSearchBlob(label, pkg, hanLatin), icon));
        }
        return loaded;
    }

    static String buildSearchBlob(String label, String pkg, Transliterator hanLatin) {
        StringBuilder sb = new StringBuilder();
        String lbl = label == null ? "" : label.toLowerCase(Locale.ROOT);
        sb.append(lbl).append(' ').append(pkg == null ? "" : pkg.toLowerCase(Locale.ROOT));
        if (hanLatin != null && !lbl.isEmpty()) {
            try {
                String py = hanLatin.transliterate(lbl).toLowerCase(Locale.ROOT);
                sb.append(' ').append(py).append(' ').append(py.replace(" ", ""));
                StringBuilder initials = new StringBuilder();
                for (String tok : py.split("[\\s\\p{Punct}]+")) {
                    if (!tok.isEmpty()) initials.append(tok.charAt(0));
                }
                sb.append(' ').append(initials);
            } catch (Throwable ignored) {}
        }
        return sb.toString();
    }
}
