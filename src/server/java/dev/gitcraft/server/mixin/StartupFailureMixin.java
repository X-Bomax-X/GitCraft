package dev.gitcraft.server.mixin;

import dev.gitcraft.server.GitCraftServer;
import net.minecraft.server.dedicated.MinecraftDedicatedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftDedicatedServer.class)
abstract class StartupFailureMixin {
    // Vanilla shutdown can itself throw before SERVER_STOPPED, e.g. after a failed port bind.
    @Inject(method = "exit", at = @At("HEAD"))
    private void gitcraft$onExit(CallbackInfo ci) {
        GitCraftServer.finishAbortedStartup();
    }
}
