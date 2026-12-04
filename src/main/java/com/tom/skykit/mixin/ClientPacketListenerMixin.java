package com.tom.skykit.mixin;

import com.tom.skykit.ch.CrystalHollowsManager;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {

    // Capture les particules HAPPY_VILLAGER envoyees par la Wishing Compass pour trianguler la cible
    @Inject(method = "handleParticleEvent", at = @At("HEAD"))
    private void skykit$onParticleEvent(ClientboundLevelParticlesPacket packet, CallbackInfo ci) {
        CrystalHollowsManager.INSTANCE.onParticlePacket(packet);
    }
}
