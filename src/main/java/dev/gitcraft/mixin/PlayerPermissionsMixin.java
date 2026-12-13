package dev.gitcraft.mixin;

import com.mojang.authlib.GameProfile;
import dev.gitcraft.client.GitCraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerManager.class)
abstract class PlayerPermissionsMixin {
    @Shadow public abstract MinecraftServer getServer();

    @ModifyVariable(method = "setCheatsAllowed", at = @At("HEAD"), argsOnly = true)
    private boolean gitcraft$restrictLanCheats(boolean requested) {
        return requested && !GitCraft.manages(getServer());
    }

    @Inject(method = "isOperator", at = @At("HEAD"), cancellable = true)
    private void gitcraft$restrictOperatorRights(GameProfile profile, CallbackInfoReturnable<Boolean> result) {
        if (GitCraft.manages(getServer())) result.setReturnValue(false);
    }
}
