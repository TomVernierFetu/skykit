package com.tom.skykit.mixin;

import com.tom.skykit.SkyKitConfig;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {

    @Shadow
    public boolean swinging;

    @Inject(method = "getCurrentSwingDuration", at = @At("HEAD"), cancellable = true)
    private void modifySwingDuration(CallbackInfoReturnable<Integer> cir) {
        if (SkyKitConfig.isAnimActive() && SkyKitConfig.getAnimIgnoreHaste() && ((LivingEntity) (Object) this).level().isClientSide()) {
            cir.setReturnValue(SkyKitConfig.getAnimSpeed());
        }
    }

    @Inject(method = "swing(Lnet/minecraft/world/InteractionHand;)V", at = @At("HEAD"), cancellable = true)
    private void preventReSwing(InteractionHand hand, CallbackInfo ci) {
        if (SkyKitConfig.getShouldNotSwing() && this.swinging && ((LivingEntity) (Object) this).level().isClientSide()) {
            ci.cancel();
        }
    }
}
