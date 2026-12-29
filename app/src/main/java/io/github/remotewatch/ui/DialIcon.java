package io.github.remotewatch.ui;

import android.graphics.Path;
import io.github.remotewatch.core.RemoteKey;

/** Stroked vectors in a 24-unit square centered on the origin. */
final class DialIcon {
    private DialIcon() {}

    static Path forKey(RemoteKey key) {
        Path p = new Path();
        switch (key) {
            case RIGHT, DOWN, LEFT, UP -> {
                p.moveTo(-3, -6);
                p.lineTo(3, 0);
                p.lineTo(-3, 6);
                android.graphics.Matrix rotation = new android.graphics.Matrix();
                rotation.setRotate(switch (key) {
                    case DOWN -> 90;
                    case LEFT -> 180;
                    case UP -> 270;
                    default -> 0;
                });
                p.transform(rotation);
            }
            case BACK -> {
                p.moveTo(-3, -8); p.lineTo(-8, -3); p.lineTo(-3, 2);
                p.moveTo(-8, -3); p.lineTo(2, -3);
                p.cubicTo(10, -3, 10, 7, 2, 7); p.lineTo(-2, 7);
            }
            case HOME -> {
                p.moveTo(-8, -1); p.lineTo(0, -8); p.lineTo(8, -1);
                p.lineTo(8, 7); p.lineTo(2, 7); p.lineTo(2, 2);
                p.lineTo(-2, 2); p.lineTo(-2, 7); p.lineTo(-8, 7); p.close();
            }
            case MENU -> {
                for (int x = -8; x <= 2; x += 10)
                    for (int y = -8; y <= 2; y += 10)
                        p.addRoundRect(x, y, x + 6, y + 6, 1.5f, 1.5f, Path.Direction.CW);
            }
            case PLAY_PAUSE -> {
                p.moveTo(-8, -7); p.lineTo(0, 0); p.lineTo(-8, 7); p.close();
                p.moveTo(4, -6); p.lineTo(4, 6); p.moveTo(9, -6); p.lineTo(9, 6);
            }
            default -> throw new IllegalArgumentException("Unsupported dial sector");
        }
        return p;
    }
}
