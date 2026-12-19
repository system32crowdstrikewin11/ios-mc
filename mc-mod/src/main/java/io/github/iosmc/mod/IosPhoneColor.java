// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod;

import java.util.Locale;

/**
 * Authentic iPhone 14 finish presets (back glass, frosted camera plateau, anodized aluminum rail,
 * tactile side buttons, and tonal rear center mark). Default: Purple.
 */
public enum IosPhoneColor {
    PURPLE("purple", "Purple",
            0xD6CCE2, 0xC4B8D4, 0xB8ACC9, 0xA496B8, 0x938E9E, 0x7A7088),
    MIDNIGHT("midnight", "Midnight",
            0x232832, 0x2F3542, 0x363D4C, 0x454D5E, 0x485060, 0x5B6476),
    STARLIGHT("starlight", "Starlight",
            0xF2EEE6, 0xE4DFD5, 0xDDD6C8, 0xCBC2B2, 0xB5AFA4, 0x9C9488),
    BLUE("blue", "Blue",
            0x9CB4C9, 0x8BA5BC, 0x7F9AB2, 0x6F8BA4, 0x677B8D, 0x5A7084),
    RED("red", "(PRODUCT)RED",
            0xCC222A, 0xB51C24, 0xAE1820, 0x96141B, 0x8E181E, 0x781016),
    YELLOW("yellow", "Yellow",
            0xF6E680, 0xE8D66C, 0xDFCC60, 0xCBB84E, 0xB4A452, 0x9E8E40);

    public final String id;
    public final String displayName;
    public final int backRgb;
    public final int islandRgb;
    public final int railRgb;
    public final int buttonRgb;
    public final int emblemRgb;
    public final int ringRgb;

    IosPhoneColor(String id, String displayName,
                  int backRgb, int islandRgb, int railRgb,
                  int buttonRgb, int emblemRgb, int ringRgb) {
        this.id = id;
        this.displayName = displayName;
        this.backRgb = backRgb;
        this.islandRgb = islandRgb;
        this.railRgb = railRgb;
        this.buttonRgb = buttonRgb;
        this.emblemRgb = emblemRgb;
        this.ringRgb = ringRgb;
    }

    public int backR() { return (backRgb >> 16) & 0xFF; }
    public int backG() { return (backRgb >> 8) & 0xFF; }
    public int backB() { return backRgb & 0xFF; }

    public int islandR() { return (islandRgb >> 16) & 0xFF; }
    public int islandG() { return (islandRgb >> 8) & 0xFF; }
    public int islandB() { return islandRgb & 0xFF; }

    public int railR() { return (railRgb >> 16) & 0xFF; }
    public int railG() { return (railRgb >> 8) & 0xFF; }
    public int railB() { return railRgb & 0xFF; }

    public int buttonR() { return (buttonRgb >> 16) & 0xFF; }
    public int buttonG() { return (buttonRgb >> 8) & 0xFF; }
    public int buttonB() { return buttonRgb & 0xFF; }

    public int emblemR() { return (emblemRgb >> 16) & 0xFF; }
    public int emblemG() { return (emblemRgb >> 8) & 0xFF; }
    public int emblemB() { return emblemRgb & 0xFF; }

    public int ringR() { return (ringRgb >> 16) & 0xFF; }
    public int ringG() { return (ringRgb >> 8) & 0xFF; }
    public int ringB() { return ringRgb & 0xFF; }

    public int railArgb() { return 0xFF000000 | railRgb; }
    public int buttonArgb() { return 0xFF000000 | buttonRgb; }

    public IosPhoneColor next() {
        IosPhoneColor[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }

    public static IosPhoneColor byId(String name) {
        if (name == null || name.isBlank()) return PURPLE;
        String key = name.trim().toLowerCase(Locale.ROOT);
        for (IosPhoneColor c : values()) {
            if (c.id.equals(key)) return c;
        }
        return PURPLE;
    }

    public static String allIds() {
        StringBuilder sb = new StringBuilder();
        IosPhoneColor[] vals = values();
        for (int i = 0; i < vals.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(vals[i].id);
        }
        return sb.toString();
    }
}
