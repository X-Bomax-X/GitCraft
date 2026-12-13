package dev.gitcraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.gitcraft.client.GitCraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginNetworkHandler;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerLoginNetworkHandler.class)
abstract class LanLoginMixin {
    @Shadow @Final MinecraftServer server;

    @ModifyExpressionValue(method = "onHello", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;isOnlineMode()Z"))
    private boolean gitcraft$verifyLanAccounts(boolean online) {
        return online || GitCraft.manages(server);
    }
}
