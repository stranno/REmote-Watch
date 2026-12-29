package io.github.remotewatch.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import io.github.remotewatch.core.AppShortcut;
import java.util.Locale;

/** Local typographic badges. Never fetch artwork or follow a pinned link. */
public final class AppBadge extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String mark;
    private final int fill;

    public AppBadge(AppShortcut app, int size, int accent) {
        setBounds(0, 0, size, size);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        String target = app.target().toLowerCase(Locale.ROOT);
        switch (target) {
            case "netflix://", "com.netflix.ninja", "com.netflix.mediaclient" -> { mark = "N"; fill = 0xffff6977; }
            case "vnd.youtube://", "com.google.android.youtube.tv", "com.amazon.firetv.youtube" -> { mark = "▶"; fill = 0xffff8172; }
            case "https://app.primevideo.com", "com.amazon.amazonvideo.livingroom", "com.amazon.avod.thirdpartyclient" -> { mark = "PV"; fill = 0xff75ceff; }
            case "plex://", "com.plexapp.android" -> { mark = "P"; fill = 0xffffc761; }
            case "https://www.disneyplus.com", "com.disney.disneyplus" -> { mark = "D+"; fill = 0xff9caeff; }
            case "spotify://", "com.spotify.tv.android" -> { mark = "S"; fill = 0xff6cdf96; }
            case "relay.app", "relay://open" -> { mark = "R"; fill = accent; }
            case "org.xbmc.kodi" -> { mark = "K"; fill = 0xff83dbff; }
            case "com.stremio.one" -> { mark = "S"; fill = 0xffb5a2ff; }
            case "twitch://home", "tv.twitch.android.app" -> { mark = "T"; fill = 0xffcd9bff; }
            case "embyatv://tv.emby.embyatv/startapp", "tv.emby.embyatv" -> { mark = "E"; fill = 0xffa4dc71; }
            default -> {
                String name = app.label();
                mark = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT);
                fill = 0xffb5c8d1;
            }
        }
    }

    @Override public void draw(Canvas canvas) {
        float half = getBounds().width() / 2f;
        paint.setColor(fill);
        canvas.drawRoundRect(0, 0, half * 2, half * 2, half * .65f, half * .65f, paint);
        paint.setTextSize(half * (mark.length() > 1 ? .86f : 1.15f));
        paint.setColor(Color.BLACK);
        canvas.drawText(mark, half, half - (paint.ascent() + paint.descent()) / 2, paint);
    }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
