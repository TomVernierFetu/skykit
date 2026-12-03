package com.tom.skykit.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractContainerScreen.class)
public interface ContainerScreenAccessor {
    @Accessor("leftPos")
    int skykit$getLeftPos();

    @Accessor("topPos")
    int skykit$getTopPos();

    @Accessor("hoveredSlot")
    Slot skykit$getHoveredSlot();
}
