package com.stradaos.launcher;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RemoteViews;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MediaListener extends NotificationListenerService {
    static boolean connected;

    public interface BlitzerListener {
        void onBlitzerState(boolean serviceActive, boolean alertActive, String title, String text, String speedLimit, Bitmap largeIcon, Bitmap serviceIcon, int progress, int max);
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
            Object raw = ex != null ? ex.get(Notification.EXTRA_LARGE_ICON) : null;
            if (raw instanceof Bitmap) return (Bitmap) raw;
        } catch (Throwable ignored) { }
        return null;
    }

    private Bitmap extractSmallIcon(Notification notif) {
        try {
            if (Build.VERSION.SDK_INT >= 23 && notif.getSmallIcon() != null) {
                Drawable d = notif.getSmallIcon().loadDrawable(this);
                if (d instanceof BitmapDrawable) return ((BitmapDrawable) d).getBitmap();
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** Entpackt Custom-Layouts (RemoteViews) von Blitzer.de PRO und zieht Texte, Icons & ProgressBar heraus */
    private static class ParsedCustomView {
        final List<String> texts = new ArrayList<String>();
        final List<Bitmap> bitmaps = new ArrayList<Bitmap>();
        int progress = -1;
        int max = -1;
    }

    private ParsedCustomView parseRemoteViews(Notification notif) {
        ParsedCustomView res = new ParsedCustomView();
        try {
            RemoteViews rv = notif.bigContentView != null ? notif.bigContentView : notif.contentView;
            if (rv == null) return res;
            Context remoteCtx = createPackageContext(rv.getPackage(), Context.CONTEXT_IGNORE_SECURITY);
            ViewGroup parent = new FrameLayout(remoteCtx);
            View inflated = rv.apply(remoteCtx, parent);
            collectViews(inflated, res);
        } catch (Throwable ignored) { }
        return res;
    }

    private static void collectViews(View v, ParsedCustomView res) {
        if (v == null || v.getVisibility() == View.GONE) return;
        if (v instanceof ProgressBar) {
            ProgressBar pb = (ProgressBar) v;
            if (pb.getMax() > 0) {
                res.progress = pb.getProgress();
                res.max = pb.getMax();
            }
        } else if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            if (cs != null) {
                String t = cs.toString().trim();
                if (!t.isEmpty() && !res.texts.contains(t)) res.texts.add(t);
            }
        } else if (v instanceof ImageView) {
            Drawable d = ((ImageView) v).getDrawable();
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b != null) res.bitmaps.add(b);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectViews(vg.getChildAt(i), res);
            }
        }
    }

    private void evaluateAllBlitzerNotifications() {
        boolean svcActive = false;
        boolean alertActive = false;
        String alertTitle = "";
        String alertText = "";
        String alertLimit = "";
        Bitmap alertIcon = null;
        Bitmap svcIcon = null;
        int alertProg = -1;
        int alertMax = -1;

        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                StringBuilder dbg = new StringBuilder();
                for (StatusBarNotification sbn : active) {
                    if (!isBlitzer(sbn.getPackageName())) continue;
                    svcActive = true;

                    Notification notif = sbn.getNotification();
                    Bundle ex = notif.extras;
                    String ch = Build.VERSION.SDK_INT >= 26 && notif.getChannelId() != null ? notif.getChannelId() : "";
                    boolean isFgService = (notif.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;

                    // Eindeutige Erkennung des Hintergrunddienstes über ID=16, Channel oder FOREGROUND_SERVICE-Flag
                    boolean isServiceNotif = (sbn.getId() == 16)
                            || "blitzerde-notification-channel".equals(ch)
                            || isFgService;

                    ParsedCustomView cv = parseRemoteViews(notif);

                    if (isServiceNotif) {
                        if (svcIcon == null) {
                            svcIcon = extractLargeIcon(notif, ex);
                            if (svcIcon == null && !cv.bitmaps.isEmpty()) svcIcon = cv.bitmaps.get(0);
                            if (svcIcon == null) svcIcon = extractSmallIcon(notif);
                        }
                        if (dbg.length() > 0) dbg.append(" || ");
                        dbg.append("SVC id=").append(sbn.getId()).append(" ch=").append(ch)
                           .append(" texts=").append(cv.texts);
                    } else {
                        String title = ex != null && ex.getCharSequence(Notification.EXTRA_TITLE) != null
                                ? ex.getCharSequence(Notification.EXTRA_TITLE).toString().trim() : "";
                        String text = ex != null && ex.getCharSequence(Notification.EXTRA_TEXT) != null
                                ? ex.getCharSequence(Notification.EXTRA_TEXT).toString().trim() : "";
                        int progress = ex != null ? ex.getInt(Notification.EXTRA_PROGRESS, -1) : -1;
                        int max = ex != null ? ex.getInt(Notification.EXTRA_PROGRESS_MAX, -1) : -1;

                        // Falls Standard-Extras leer sind, Werte aus der Custom-View übernehmen
                        if (title.isEmpty() && !cv.texts.isEmpty()) title = cv.texts.get(0);
                        if (text.isEmpty() && cv.texts.size() > 1) text = cv.texts.get(1);
                        if (max <= 0 && cv.max > 0) {
                            progress = cv.progress;
                            max = cv.max;
                        }

                        String combined = (title + " " + text + " " + cv.texts).trim();
                        String limit = extractLimit(combined);
                        Bitmap icon = extractLargeIcon(notif, ex);
                        if (icon == null && !cv.bitmaps.isEmpty()) icon = cv.bitmaps.get(0);

                        alertActive = true;
                        alertTitle = title;
                        alertText = text;
                        alertLimit = limit;
                        alertIcon = icon;
                        alertProg = progress;
                        alertMax = max;

                        if (dbg.length() > 0) dbg.append(" || ");
                        dbg.append("ALERT id=").append(sbn.getId()).append(" ch=").append(ch)
                           .append(" title=").append(title).append(" text=").append(text)
                           .append(" cvTexts=").append(cv.texts)
                           .append(" prog=").append(progress).append("/").append(max);
                    }
                }
                if (dbg.length() > 0) lastBlitzerDebug = dbg.toString();
            }
        } catch (Throwable ignored) { }

        if (blitzerListener != null) {
            blitzerListener.onBlitzerState(svcActive, alertActive, alertTitle, alertText, alertLimit, alertIcon, svcIcon, alertProg, alertMax);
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
            if (a != null) for (StatusBarNotification n : a) note(n);
            evaluateAllBlitzerNotifications();
        } catch (Throwable ignored) { }
    }
    
    @Override public void onListenerDisconnected() {
        connected = false;
        Projection.clear();
        if (blitzerListener != null) {
            blitzerListener.onBlitzerState(false, false, "", "", "", null, null, -1, -1);
        }
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            note(sbn);
            if (isBlitzer(sbn.getPackageName())) {
                evaluateAllBlitzerNotifications();
            }
        } catch (Throwable ignored) { }
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        try {
            if (isBlitzer(sbn.getPackageName())) {
                evaluateAllBlitzerNotifications();
            }
            String p = sbn.getPackageName();
            if (!Projection.isProjection(p)) return;
            StatusBarNotification a[] = getActiveNotifications();
            boolean still = false, media = false;
            if (a != null) {
                for (StatusBarNotification n : a) {
                    if (p.equals(n.getPackageName())) {
                        still = true;
                        if (isMedia(n)) media = true;
                    }
                }
            }
            if (!still) Projection.any.remove(p);
            if (!media) Projection.media.remove(p);
        } catch (Throwable e) {
            Projection.any.remove(sbn.getPackageName());
            Projection.media.remove(sbn.getPackageName());
        }
    }
}
