package dev.gitcraft.server.mixin;

import dev.gitcraft.server.GitCraftServer;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayerEntity.class)
abstract class PlayerOrderMixin {
    @Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
    private void gitcraft$stamp(NbtCompound data, CallbackInfo ci) {
        GitCraftServer.PLAYERS.stamp(dev.gitcraft.core.AccountLinks.storage((ServerPlayerEntity)(Object)this), data);
    }
}
