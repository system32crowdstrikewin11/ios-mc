// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.world.World;

/**
 * Handheld 3D iPhone item. Right-clicking opens the interactive fullscreen iOS screen on the client.
 */
public final class IosPhoneItem extends Item {
    public static volatile Runnable clientOpenScreenHook;

    public IosPhoneItem(Settings settings) {
        super(settings);
    }

    @Override
    public TypedActionResult<ItemStack> use(World world, PlayerEntity user, Hand hand) {
        ItemStack stack = user.getStackInHand(hand);
        if (world.isClient && clientOpenScreenHook != null) {
            clientOpenScreenHook.run();
        }
        return TypedActionResult.success(stack, world.isClient);
    }
}
