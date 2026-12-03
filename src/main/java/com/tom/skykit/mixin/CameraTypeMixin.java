package com.tom.skykit.mixin;

import com.tom.skykit.SkyKitConfig;
import net.minecraft.client.CameraType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CameraType.class)
public class CameraTypeMixin {

    // Alterne uniquement entre 1ere personne et 3eme personne dos (saute la vue de face)
    @Inject(method = "cycle", at = @At("HEAD"), cancellable = true)
    private void skykit$skipFrontView(CallbackInfoReturnable<CameraType> cir) {
        if (!SkyKitConfig.isSkipFrontPerspectiveActive()) return;
        CameraType current = (CameraType) (Object) this;
        if (current == CameraType.THIRD_PERSON_BACK) {
            cir.setReturnValue(CameraType.FIRST_PERSON);
        }
    }
}
