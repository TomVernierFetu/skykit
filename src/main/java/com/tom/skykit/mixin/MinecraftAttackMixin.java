package com.tom.skykit.mixin;

import com.tom.skykit.qol.EtherwarpHelper;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public class MinecraftAttackMixin {

    // Remplace le clic gauche par un usage d'item (clic droit) pour Etherwarp sans casser de bloc
    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void skykit$onStartAttack(CallbackInfoReturnable<Boolean> cir) {
        if (EtherwarpHelper.onLeftClick()) {
            cir.setReturnValue(false);
            cir.cancel();
        }
    }
}
