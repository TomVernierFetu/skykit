package com.tom.skykit.mixin;

import com.tom.skykit.SkyKitConfig;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.component.SwingAnimation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {

    @Inject(method = "getModifiedSwingDuration", at = @At("HEAD"), cancellable = true)
    private void modifySwingDuration(SwingAnimation animation, CallbackInfoReturnable<Integer> cir) {
        if (SkyKitConfig.isAnimActive() && SkyKitConfig.getAnimIgnoreHaste() && ((LivingEntity) (Object) this).level().isClientSide()) {
            cir.setReturnValue(SkyKitConfig.getAnimSpeed());
        }
    }

    @Inject(method = "swing(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z", at = @At("HEAD"), cancellable = true)
    private void preventReSwing(InteractionHand hand, SwingAnimation animation, boolean sendToSwingingEntity, CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (SkyKitConfig.getShouldNotSwing() && self.isSwinging() && self.level().isClientSide()) {
            cir.setReturnValue(false);
        }
    }
}
