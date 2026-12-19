// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;

public final class IosMcMod implements ModInitializer {
    public static final String MOD_ID = "iosmc";
    public static final Identifier IPHONE_ID = Identifier.of(MOD_ID, "iphone");
    public static final IosPhoneItem IPHONE_ITEM = new IosPhoneItem(new Item.Settings().maxCount(1));

    @Override
    public void onInitialize() {
        Registry.register(Registries.ITEM, IPHONE_ID, IPHONE_ITEM);
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries -> entries.add(IPHONE_ITEM));
    }
}
