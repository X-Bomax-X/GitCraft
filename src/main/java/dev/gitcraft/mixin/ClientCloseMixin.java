package dev.gitcraft.mixin;
import dev.gitcraft.client.GitCraft;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
abstract class ClientCloseMixin {
    @Inject(method = "close", at = @At("HEAD"))
    private void gitcraft$finishTransfer(CallbackInfo ci) { GitCraft.drain(); }
}

