package com.stradaos.launcher;

import android.app.Notification;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MediaListener extends NotificationListenerService {
    static boolean connected;

    public interface BlitzerListener {
        void onBlitzerState(boolean serviceActive, boolean alertActive, String title, String text, String speedLimit, Bitmap largeIcon, int progress, int max);
    }
    public static volatile BlitzerListener blitzerListener;
    public static String lastBlitzerDebug = "Noch keine Notification";

    private static final Pattern LIMIT_PATTERN = Pattern.compile("\\b(10|20|30|40|50|60|70|80|90|100|110|120|130)\\b");

    static boolean isMedia(StatusBarNotification n) {
        try { return n.getNotification().extras.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION); }
        catch (Throwable e) { return false; }
    }

    private static boolean isBlitzer(String pkg) {
        return pkg != null && (pkg.equals("de.blitzer.plus") || pkg.equals("de.blitzer") || pkg.contains("blitzer"));
    }

    private static String extractLimit(String s) {
        if (s == null) return "";
        Matcher m = LIMIT_PATTERN.matcher(s);
        return m.find() ? m.group(1) : "";
    }

    private Bitmap extractLargeIcon(Notification notif, Bundle ex) {
        try {
            if (Build.VERSION.SDK_INT >= 23 && notif.getLargeIcon() != null) {
                Drawable d = notif.getLargeIcon().loadDrawable(this);
                if (d instanceof BitmapDrawable) return ((BitmapDrawable) d).getBitmap();
            }
            Object raw = ex.get(Notification.EXTRA_LARGE_ICON);
            if (raw instanceof Bitmap) return (Bitmap) raw;
        } catch (Throwable ignored) { }
        return null;
    }

    private void handleBlitzer(StatusBarNotification sbn, boolean removed) {
        String p = sbn.getPackageName();
        if (!isBlitzer(p)) return;

        if (removed) {
            if (blitzerListener != null) blitzerListener.onBlitzerState(false, false, "", "", "", null, 0, 0);
            return;
        }

        Notification notif = sbn.getNotification();
        Bundle ex = notif.extras;
        if (ex == null) return;

        String title = ex.getCharSequence(Notification.EXTRA_TITLE) != null
                ? ex.getCharSequence(Notification.EXTRA_TITLE).toString().trim() : "";
        String text = ex.getCharSequence(Notification.EXTRA_TEXT) != null
                ? ex.getCharSequence(Notification.EXTRA_TEXT).toString().trim() : "";
        String subText = ex.getCharSequence(Notification.EXTRA_SUB_TEXT) != null
                ? ex.getCharSequence(Notification.EXTRA_SUB_TEXT).toString().trim() : "";

        int progress = ex.getInt(Notification.EXTRA_PROGRESS, -1);
        int max = ex.getInt(Notification.EXTRA_PROGRESS_MAX, -1);

        String combined = (title + " " + text + " " + subText).trim();
        String limit = extractLimit(combined);
        Bitmap largeIcon = extractLargeIcon(notif, ex);

        lastBlitzerDebug = "pkg=" + p + " | title=" + title + " | text=" + text + " | sub=" + subText
                + " | limit=" + limit + " | prog=" + progress + "/" + max + " | icon=" + (largeIcon != null);

        String lower = combined.toLowerCase();
        boolean isIdle = lower.contains("aktiv") || lower.contains("bereit")
                || lower.contains("hintergrund") || lower.contains("wird ausgeführt")
                || (combined.isEmpty() && progress < 0);

        if (blitzerListener != null) {
            blitzerListener.onBlitzerState(true, !isIdle, title, text, limit, largeIcon, progress, max);
        }
    }

    private static void note(StatusBarNotification n) {
        String p = n.getPackageName();
        if (!Projection.isProjection(p)) return;
        Projection.any.add(p);
        if (isMedia(n)) Projection.media.add(p);
    }

    @Override public void onListenerConnected() {
        connected = true;
        MediaWatcher.kick(this);
        try {
            Projection.clear();
            StatusBarNotification[] a = getActiveNotifications();
            if (a != null) {
                for (StatusBarNotification n : a) {
                    note(n);
                    handleBlitzer(n, false);
                }
            }
        } catch (Throwable ignored) { }
    }

    @Override public void onListenerDisconnected() {
        connected = false;
        Projection.clear();
        if (blitzerListener != null) blitzerListener.onBlitzerState(false, false, "", "", "", null, 0, 0);
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        try { note(sbn); } catch (Throwable ignored) { }
        try { handleBlitzer(sbn, false); } catch (Throwable ignored) { }
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        try {
            String p = sbn.getPackageName();
            if (isBlitzer(p)) {
                StatusBarNotification[] active = getActiveNotifications();
                boolean stillRunning = false;
                if (active != null) {
                    for (StatusBarNotification n : active) {
                        if (isBlitzer(n.getPackageName()) && n.getId() != sbn.getId()) {
                            handleBlitzer(n, false);
                            stillRunning = true;
                        }
                    }
                }
                if (!stillRunning && blitzerListener != null) {
                    blitzerListener.onBlitzerState(false, false, "", "", "", null, 0, 0);
                }
            }
        } catch (Throwable ignored) { }

        try {
            String p = sbn.getPackageName();
            if (!Projection.isProjection(p)) return;
            StatusBarNotification[] a = getActiveNotifications();
            boolean still = false, media = false;
            if (a != null) for (StatusBarNotification n : a) if (p.equals(n.getPackageName())) { still = true; if (isMedia(n)) media = true; }
            if (!still) Projection.any.remove(p);
            if (!media) Projection.media.remove(p);
        } catch (Throwable e) {
            Projection.any.remove(sbn.getPackageName());
            Projection.media.remove(sbn.getPackageName());
        }
    }
}
